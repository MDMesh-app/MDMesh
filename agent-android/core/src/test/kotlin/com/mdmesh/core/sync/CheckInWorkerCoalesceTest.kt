package com.mdmesh.core.sync

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.BackoffPolicy
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.core.command.CommandDispatcher
import com.mdmesh.core.install.InstallIntegrityPolicy
import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.core.schedule.SafetyContactTracker
import com.mdmesh.core.schedule.ScheduleGate
import com.mdmesh.core.state.DeviceStateSource
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.core.telemetry.TelemetrySource
import com.mdmesh.proto.AgentDeviceStateDto
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.DailyTimeWindow
import com.mdmesh.proto.TelemetryEventDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** [CheckInWorker] unique-work rules against real WorkManager. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CheckInWorkerCoalesceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context, Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
    }

    @Test fun `lock task flipping again and again queues one check-in`() {
        repeat(5) { CheckInWorker.scheduleAfterCurrentOnce(context) } // waiting for a network: none has started

        val now = WorkManager.getInstance(context).getWorkInfosForUniqueWork("mdm-checkin-now").get()
        assertEquals(1, now.size)
    }

    @Test fun `scheduleAfterStartupReconcile runs promptly despite 2-hour retry backoff on now and prior start`() {
        val runs = AtomicInteger(0)
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = object : CoroutineWorker(appContext, workerParameters) {
                override suspend fun doWork(): Result =
                    if (runs.getAndIncrement() < 2) Result.retry() else Result.success()
            }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(factory)
                .build(),
        )
        val wm = WorkManager.getInstance(context)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
        val nowRetryReq = OneTimeWorkRequestBuilder<CheckInWorker>()
            .setBackoffCriteria(BackoffPolicy.LINEAR, 2, TimeUnit.HOURS)
            .build()
        wm.enqueueUniqueWork(CheckInWorker.NOW_NAME, ExistingWorkPolicy.REPLACE, nowRetryReq).result.get()
        val priorStartRetryReq = OneTimeWorkRequestBuilder<CheckInWorker>()
            .addTag(CheckInWorker.START_NAME)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 2, TimeUnit.HOURS)
            .build()
        wm.enqueue(priorStartRetryReq).result.get()

        // Both mdm-checkin-now and prior mdm-checkin-start are ENQUEUED with ~2-hour retry backoff.
        val beforeNow = wm.getWorkInfoById(nowRetryReq.id).get()!!
        val beforeStart = wm.getWorkInfoById(priorStartRetryReq.id).get()!!
        assertEquals(WorkInfo.State.ENQUEUED, beforeNow.state)
        assertEquals(WorkInfo.State.ENQUEUED, beforeStart.state)
        assertTrue(beforeNow.nextScheduleTimeMillis - System.currentTimeMillis() > TimeUnit.HOURS.toMillis(1))
        assertTrue(beforeStart.nextScheduleTimeMillis - System.currentTimeMillis() > TimeUnit.HOURS.toMillis(1))

        // Post-reconciliation startup enqueues a fresh non-replacing one-shot tagged mdm-checkin-start so
        // startup contact runs promptly without waiting on either 2-hour retry backoff.
        CheckInWorker.scheduleAfterStartupReconcile(context)

        val freshStart = wm.getWorkInfosByTag(CheckInWorker.START_NAME).get()
            .single { it.id != priorStartRetryReq.id }
        assertNotEquals(nowRetryReq.id, freshStart.id)
        assertEquals(WorkInfo.State.ENQUEUED, freshStart.state)
        assertEquals(0, freshStart.runAttemptCount)
        assertTrue(
            "fresh startup one-shot must not carry 2-hour backoff",
            freshStart.nextScheduleTimeMillis - System.currentTimeMillis() <= TimeUnit.SECONDS.toMillis(5),
        )

        // Once network constraint is met, fresh startup one-shot executes immediately!
        driver.setAllConstraintsMet(freshStart.id)
        assertEquals(WorkInfo.State.SUCCEEDED, wm.getWorkInfoById(freshStart.id).get()?.state)
        assertEquals("startup check-in ran immediately", 3, runs.get())
    }

    @Test fun `scheduleAfterStartupReconcile never cancels enrollment transitioning ENQUEUED to RUNNING`() {
        val started = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val credentialsSaved = AtomicBoolean(false)
        val enrollmentId = AtomicBoolean(false)
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = object : CoroutineWorker(appContext, workerParameters) {
                override suspend fun doWork(): Result {
                    if (enrollmentId.compareAndSet(false, true)) {
                        started.countDown()
                        allowFinish.await(5, TimeUnit.SECONDS)
                        credentialsSaved.set(true)
                    }
                    return Result.success()
                }
            }
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(
                context,
                Configuration.Builder()
                    .setExecutor(pool)
                    .setTaskExecutor(pool)
                    .setWorkerFactory(factory)
                    .build(),
                WorkManagerTestInitHelper.ExecutorsMode.PRESERVE_EXECUTORS,
            )
            val wm = WorkManager.getInstance(context)
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            CheckInWorker.scheduleNow(context)
            val workId = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().single().id

            // Race scheduleAfterStartupReconcile right as mdm-checkin-now transitions ENQUEUED -> RUNNING:
            // because startup uses mdm-checkin-start, mdm-checkin-now can NEVER be cancelled mid-POST.
            driver.setAllConstraintsMet(workId)
            CheckInWorker.scheduleAfterStartupReconcile(context)

            val deadline = System.currentTimeMillis() + 5_000L
            while (
                (started.count > 0L || wm.getWorkInfoById(workId).get()?.state != WorkInfo.State.RUNNING) &&
                System.currentTimeMillis() < deadline
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals("enrollment worker must enter RUNNING", 0L, started.count)
            assertEquals(WorkInfo.State.RUNNING, wm.getWorkInfoById(workId).get()?.state)

            // Calling scheduleAfterStartupReconcile again while RUNNING also leaves enrollment untouched.
            CheckInWorker.scheduleAfterStartupReconcile(context)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                "RUNNING enrollment worker must not be cancelled",
                WorkInfo.State.RUNNING,
                wm.getWorkInfoById(workId).get()?.state,
            )

            allowFinish.countDown()
            val endDeadline = System.currentTimeMillis() + 5_000L
            while (
                wm.getWorkInfoById(workId).get()?.state != WorkInfo.State.SUCCEEDED &&
                System.currentTimeMillis() < endDeadline
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(WorkInfo.State.SUCCEEDED, wm.getWorkInfoById(workId).get()?.state)
            assertTrue("enrollment credentials saved cleanly", credentialsSaved.get())
        } finally {
            allowFinish.countDown()
            pool.shutdownNow()
        }
    }

    private fun buildEnrollmentCoordinator(
        api: FakeMdmApi,
        identity: FakeIdentity,
        scheduleStore: CheckInScheduleStore,
    ): CheckInCoordinator {
        val caps = FakeCapabilitySource()
        val events = object : EventSink {
            override fun record(type: String, detail: String?) = Unit
            override fun drain(max: Int): List<TelemetryEventDto> = emptyList()
            override fun restore(events: List<TelemetryEventDto>) = Unit
        }
        val gate = ScheduleGate(
            scheduleStore = scheduleStore,
            safetyContact = SafetyContactTracker.inMemory(),
            clock = { Instant.parse("2026-03-02T20:00:00Z") },
            zone = { ZoneId.of("UTC") },
        )
        return CheckInCoordinator(
            api = api,
            enrollment = EnrollmentManager(api, identity, FakeTokenProvider("one-time-tok"), caps, events),
            identity = identity,
            capabilitySource = caps,
            dispatcher = CommandDispatcher(emptyList()),
            pending = PendingResults(),
            stateSource = DeviceStateSource {
                AgentDeviceStateDto(
                    battery = 90,
                    charging = true,
                    locked = false,
                    kioskActive = false,
                    androidRelease = "15",
                    lastBootAt = 1_700_000_000_000L,
                )
            },
            telemetrySource = TelemetrySource { null },
            eventSink = events,
            installIntegrity = InstallIntegrityPolicy(),
            syncStatus = SyncStatus(InMemoryLastCheckIn()),
            ioDispatcher = Dispatchers.IO,
            scheduleGate = gate,
        )
    }

    private fun awaitMainUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test fun `scheduleAfterStartupReconcile never cancels a prior mdm-checkin-start mid-enrollment POST`() {
        val enrollGate = CompletableDeferred<Unit>()
        val api = FakeMdmApi().apply { this.enrollGate = enrollGate }
        val identity = FakeIdentity()
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false) // starts in Loading
        val coordinator = buildEnrollmentCoordinator(api, identity, scheduleStore)
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = CheckInWorker(appContext, workerParameters, coordinator)
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(
                context,
                Configuration.Builder()
                    .setExecutor(pool)
                    .setTaskExecutor(pool)
                    .setWorkerFactory(factory)
                    .build(),
                WorkManagerTestInitHelper.ExecutorsMode.PRESERVE_EXECUTORS,
            )
            val wm = WorkManager.getInstance(context)
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

            // Simulate an older mdm-checkin-start request (even unique-named from a prior process) running
            // enrollment while scheduleStore is Loading and suspended mid-POST after token consumption.
            val priorStart = OneTimeWorkRequestBuilder<CheckInWorker>()
                .addTag(CheckInWorker.START_NAME)
                .build()
            wm.enqueueUniqueWork(CheckInWorker.START_NAME, ExistingWorkPolicy.REPLACE, priorStart).result.get()
            driver.setAllConstraintsMet(priorStart.id)

            awaitMainUntil { api.enrollRequests.isNotEmpty() }
            assertEquals("prior mdm-checkin-start must reach enroll POST", 1, api.enrollRequests.size)
            assertEquals(WorkInfo.State.RUNNING, wm.getWorkInfoById(priorStart.id).get()?.state)

            // Startup reconciliation finishes and schedules startup check-in while enroll POST is in flight!
            scheduleStore.set(
                ConfigCheckInSchedule(
                    window = DailyTimeWindow(days = listOf(1, 2, 3, 4, 5), startMinute = 480, endMinute = 960),
                ),
            )
            CheckInWorker.scheduleAfterStartupReconcile(context)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Original mdm-checkin-start worker must NOT be cancelled!
            assertEquals(
                "in-flight mdm-checkin-start enrollment must not be cancelled",
                WorkInfo.State.RUNNING,
                wm.getWorkInfoById(priorStart.id).get()?.state,
            )

            // Server responds to the in-flight enroll POST: credentials save cleanly with zero re-enroll!
            enrollGate.complete(Unit)
            awaitMainUntil { wm.getWorkInfoById(priorStart.id).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals(WorkInfo.State.SUCCEEDED, wm.getWorkInfoById(priorStart.id).get()?.state)
            assertEquals("srv-1", runBlocking { identity.current() })
            assertEquals("sek-1", runBlocking { identity.secret() })
            assertEquals("token must only be posted once", 1, api.enrollRequests.size)
        } finally {
            enrollGate.complete(Unit)
            pool.shutdownNow()
        }
    }
}
