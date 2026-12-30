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
import androidx.work.workDataOf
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException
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
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
        CheckInWorker.startupLoadingWaitMs = CheckInWorker.STARTUP_LOADING_WAIT_MS
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context, Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
    }

    @After
    fun tearDown() {
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
        CheckInWorker.startupLoadingWaitMs = CheckInWorker.STARTUP_LOADING_WAIT_MS
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun `lock task flipping again and again queues one check-in`() {
        repeat(5) { CheckInWorker.scheduleAfterCurrentOnce(context) } // waiting for a network: none has started

        val now = WorkManager.getInstance(context).getWorkInfosForUniqueWork("mdm-checkin-now").get()
        assertEquals(1, now.size)
    }

    @Test fun `scheduleAfterStartupReconcile runs promptly despite 2-hour retry backoff on mdm-checkin-now`() {
        val runs = AtomicInteger(0)
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = object : CoroutineWorker(appContext, workerParameters) {
                override suspend fun doWork(): Result =
                    if (runs.getAndIncrement() == 0) Result.retry() else Result.success()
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

        // mdm-checkin-now is ENQUEUED with ~2-hour retry backoff remaining.
        val beforeNow = wm.getWorkInfoById(nowRetryReq.id).get()!!
        assertEquals(WorkInfo.State.ENQUEUED, beforeNow.state)
        assertTrue(beforeNow.nextScheduleTimeMillis - System.currentTimeMillis() > TimeUnit.HOURS.toMillis(1))

        // Post-reconciliation startup enqueues unique mdm-checkin-start (KEEP) with 0ms initial delay so
        // startup contact runs immediately without waiting on mdm-checkin-now's 2-hour backoff.
        CheckInWorker.scheduleAfterStartupReconcile(context)

        val startWork = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single()
        assertNotEquals(nowRetryReq.id, startWork.id)
        assertEquals(WorkInfo.State.ENQUEUED, startWork.state)
        assertEquals(0, startWork.runAttemptCount)
        assertTrue(
            "startup work must not carry 2-hour backoff",
            startWork.nextScheduleTimeMillis - System.currentTimeMillis() <= TimeUnit.SECONDS.toMillis(5),
        )

        // Once network constraint is met, mdm-checkin-start executes immediately!
        driver.setAllConstraintsMet(startWork.id)
        assertEquals(WorkInfo.State.SUCCEEDED, wm.getWorkInfoById(startWork.id).get()?.state)
        assertEquals("startup check-in ran immediately", 2, runs.get())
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
            shutdownPreserveWorkManager(pool)
        }
    }

    private fun buildEnrollmentCoordinator(
        api: FakeMdmApi,
        identity: FakeIdentity,
        scheduleStore: CheckInScheduleStore,
        lastOkAtMs: Long? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): CheckInCoordinator {
        val caps = FakeCapabilitySource()
        val events = object : EventSink {
            override fun record(type: String, detail: String?) = Unit
            override fun drain(max: Int): List<TelemetryEventDto> = emptyList()
            override fun restore(events: List<TelemetryEventDto>) = Unit
        }
        val gate = ScheduleGate(
            scheduleStore = scheduleStore,
            safetyContact = SafetyContactTracker.inMemory().apply {
                val id = runBlocking { identity.current() }
                if (id != null && lastOkAtMs != null) recordSuccess(id)
            },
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
            syncStatus = SyncStatus(InMemoryLastCheckIn().apply { okAtMs = lastOkAtMs }),
            ioDispatcher = ioDispatcher,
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
                .setInputData(workDataOf(CheckInWorker.KEY_IS_STARTUP to true))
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
            shutdownPreserveWorkManager(pool)
        }
    }

    private fun initRealCheckInWorkManager(coordinator: CheckInCoordinator): WorkManager {
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = CheckInWorker(appContext, workerParameters, coordinator)
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(factory)
                .build(),
        )
        return WorkManager.getInstance(context)
    }

    @Test fun `twelve offline startups coalesce to one pending worker and one POST on recovery`() {
        val api = FakeMdmApi()
        val identity = FakeIdentity("srv-1", "sek-1")
        val coordinator = buildEnrollmentCoordinator(
            api = api,
            identity = identity,
            scheduleStore = CheckInScheduleStore.inMemory(),
            lastOkAtMs = 1_000L,
        )
        val wm = initRealCheckInWorkManager(coordinator)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

        // 12 offline startups while network constraint is unmet: KEEP must coalesce to 1 pending worker!
        repeat(12) { CheckInWorker.scheduleAfterStartupReconcile(context) }

        val pendingStarts = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get()
            .filter { !it.state.isFinished }
        assertEquals("12 offline startups must coalesce to exactly 1 pending start worker", 1, pendingStarts.size)
        assertEquals(1, wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().size)

        // Network recovers: exactly 1 check-in POST fires!
        driver.setAllConstraintsMet(pendingStarts.single().id)
        awaitMainUntil { wm.getWorkInfoById(pendingStarts.single().id).get()?.state == WorkInfo.State.SUCCEEDED }
        assertEquals(WorkInfo.State.SUCCEEDED, wm.getWorkInfoById(pendingStarts.single().id).get()?.state)
        assertEquals("network recovery must produce exactly 1 check-in POST", 1, api.checkInRequests.size)
    }

    @Test fun `six outage startups do not accumulate backed-off start workers and seventh recovers immediately`() {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val identity = FakeIdentity("srv-1", "sek-1")
        val coordinator = buildEnrollmentCoordinator(
            api = api,
            identity = identity,
            scheduleStore = CheckInScheduleStore.inMemory(),
            lastOkAtMs = 1_000L,
        )
        val wm = initRealCheckInWorkManager(coordinator)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

        // 6 startup attempts during a server outage: START_NAME never enters Result.retry() backoff;
        // transient retries coalesce onto at most 1 NOW_NAME worker with a short hand-off delay.
        repeat(6) { attempt ->
            CheckInWorker.scheduleAfterStartupReconcile(context)
            val start = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single()
            assertEquals("attempt $attempt must enqueue cleanly with 0 attempts", 0, start.runAttemptCount)
            driver.setAllConstraintsMet(start.id)
            awaitMainUntil { wm.getWorkInfoById(start.id).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals(WorkInfo.State.SUCCEEDED, wm.getWorkInfoById(start.id).get()?.state)
        }
        assertEquals(6, api.checkInRequests.size)
        val unfinishedStartsAfterOutage = wm.getWorkInfosByTag(CheckInWorker.START_NAME).get()
            .filter { !it.state.isFinished }
        assertEquals("0 backed-off start workers may accumulate", 0, unfinishedStartsAfterOutage.size)
        val pendingNowAfterOutage = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get()
            .filter { !it.state.isFinished }
        assertEquals("retries must coalesce to at most 1 NOW_NAME worker", 1, pendingNowAfterOutage.size)

        // Server recovers: 7th startup runs immediately with 0ms initial delay and succeeds with 0 pending starts!
        api.checkInThrows = null
        CheckInWorker.scheduleAfterStartupReconcile(context)
        val seventh = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single()
        assertEquals(WorkInfo.State.ENQUEUED, seventh.state)
        assertEquals(0, seventh.runAttemptCount)
        assertTrue(
            "7th startup must have 0ms initial delay, got ${seventh.nextScheduleTimeMillis}",
            seventh.nextScheduleTimeMillis - System.currentTimeMillis() <= TimeUnit.SECONDS.toMillis(5),
        )
        driver.setAllConstraintsMet(seventh.id)
        awaitMainUntil { wm.getWorkInfoById(seventh.id).get()?.state == WorkInfo.State.SUCCEEDED }
        assertEquals(WorkInfo.State.SUCCEEDED, wm.getWorkInfoById(seventh.id).get()?.state)
        assertEquals(7, api.checkInRequests.size)
        assertEquals(
            "0 pending start workers remain after recovery",
            0,
            wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().count { !it.state.isFinished },
        )
    }

    @Test fun `enrolled startup worker waking during Loading waits for reconciliation and still checks in`() {
        val api = FakeMdmApi()
        val identity = FakeIdentity("srv-1", "sek-1")
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false) // starts in Loading
        val coordinator = buildEnrollmentCoordinator(
            api = api,
            identity = identity,
            scheduleStore = scheduleStore,
            lastOkAtMs = 1_000L,
        )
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

            // Prior process left an ENQUEUED START_NAME worker; it wakes up while scheduleStore is still Loading.
            CheckInWorker.scheduleAfterStartupReconcile(context)
            val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
            driver.setAllConstraintsMet(startId)

            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.RUNNING }
            assertEquals("no premature POST while Loading", 0, api.checkInRequests.size)

            // Reconciliation completes to Unscheduled (open) and calls scheduleAfterStartupReconcile (KEEP):
            // the running startup worker wakes from awaitLoaded and sends the post-reconciliation check-in!
            scheduleStore.clear()
            CheckInWorker.scheduleAfterStartupReconcile(context)

            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals(WorkInfo.State.SUCCEEDED, wm.getWorkInfoById(startId).get()?.state)
            assertEquals("post-reconciliation check-in must not be lost", 1, api.checkInRequests.size)
        } finally {
            scheduleStore.clear()
            shutdownPreserveWorkManager(pool)
        }
    }

    private fun shutdownPreserveWorkManager(vararg pools: java.util.concurrent.ExecutorService) {
        runCatching { WorkManager.getInstance(context).cancelAllWork().result.get(2, TimeUnit.SECONDS) }
        repeat(5) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        pools.forEach { it.shutdown() }
        pools.forEach { it.awaitTermination(2, TimeUnit.SECONDS) }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        pools.forEach { it.shutdownNow() }
    }

    private fun initPreserveWorkManager(
        executor: java.util.concurrent.Executor,
        taskExecutor: java.util.concurrent.Executor,
        factory: WorkerFactory,
    ): WorkManager {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(executor)
                .setTaskExecutor(taskExecutor)
                .setWorkerFactory(factory)
                .build(),
            WorkManagerTestInitHelper.ExecutorsMode.PRESERVE_EXECUTORS,
        )
        return WorkManager.getInstance(context)
    }

    @Test fun `startup check-in is not lost when reconciliation races awaitLoaded timeout continuation`() {
        CheckInWorker.startupLoadingWaitMs = 150L
        val api = FakeMdmApi()
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false) // starts in Loading
        val workerExec = Executors.newSingleThreadExecutor()
        val taskExec = Executors.newSingleThreadExecutor()
        val ioDisp = workerExec.asCoroutineDispatcher()
        val coordinator = buildEnrollmentCoordinator(
            api = api,
            identity = FakeIdentity("srv-1", "sek-1"),
            scheduleStore = scheduleStore,
            lastOkAtMs = 1_000L,
            ioDispatcher = ioDisp,
        )
        val factory = object : WorkerFactory() {
            override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                CheckInWorker(c, p, coordinator)
        }
        val holdWorker = CountDownLatch(1)
        val workerHeld = CountDownLatch(1)
        try {
            val wm = initPreserveWorkManager(workerExec, taskExec, factory)
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

            // 1. Wake enrolled START_NAME while Loading; let it suspend inside awaitLoaded(150ms).
            CheckInWorker.scheduleAfterStartupReconcile(context)
            val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.RUNNING }
            Thread.sleep(30)

            // 2. Occupy the single worker thread across the 150ms timeout so timeout continuation is queued.
            workerExec.execute {
                workerHeld.countDown()
                holdWorker.await(5, TimeUnit.SECONDS)
            }
            assertTrue(workerHeld.await(2, TimeUnit.SECONDS))
            Thread.sleep(220) // past 150ms timeout while continuation stays queued

            // 3. Reconcile (Loading -> Unscheduled) & call scheduleAfterStartupReconcile (KEEP sees RUNNING).
            scheduleStore.clear()
            CheckInWorker.scheduleAfterStartupReconcile(context)
            assertEquals(WorkInfo.State.RUNNING, wm.getWorkInfoById(startId).get()?.state)

            // 4. Release executor: queued timeout continuation resumes and MUST still perform 1 check-in POST!
            holdWorker.countDown()
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals(WorkInfo.State.SUCCEEDED, wm.getWorkInfoById(startId).get()?.state)
            assertEquals("timeout racing reconciliation must send 1 POST", 1, api.checkInRequests.size)
        } finally {
            holdWorker.countDown()
            scheduleStore.clear()
            shutdownPreserveWorkManager(workerExec, taskExec)
            ioDisp.close()
        }
    }

    @Test fun `post-timeout reconciliation appends START_NAME while START_NAME is still RUNNING`() {
        CheckInWorker.startupLoadingWaitMs = 50L
        val api = FakeMdmApi()
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false)
        val coordinator = buildEnrollmentCoordinator(api, FakeIdentity("srv-1", "sek-1"), scheduleStore, 1_000L)
        val holdStart = CountDownLatch(1)
        val startEntered = CountDownLatch(1)
        val holdNextStart = AtomicBoolean(false)
        val factory = object : WorkerFactory() {
            override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                if (holdNextStart.getAndSet(false)) {
                    object : CoroutineWorker(c, p) {
                        override suspend fun doWork(): Result {
                            startEntered.countDown()
                            holdStart.await(5, TimeUnit.SECONDS)
                            return Result.success()
                        }
                    }
                } else {
                    CheckInWorker(c, p, coordinator)
                }
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val wm = initPreserveWorkManager(pool, pool, factory)
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

            // 1. Real startup worker times out while Loading -> SUCCEEDED and arms Dekker handoff flag.
            CheckInWorker.scheduleAfterStartupReconcile(context)
            val timedOutId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
            driver.setAllConstraintsMet(timedOutId)
            awaitMainUntil { wm.getWorkInfoById(timedOutId).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals(0, api.checkInRequests.size)
            assertTrue(CheckInWorker.timedOutLoadingWithoutCheckIn.get())

            // 2. Simulate START_NAME still RUNNING in SQLite before commit while handoff flag is armed.
            holdNextStart.set(true)
            val committingStart = OneTimeWorkRequestBuilder<CheckInWorker>().build()
            wm.enqueueUniqueWork(CheckInWorker.START_NAME, ExistingWorkPolicy.REPLACE, committingStart).result.get()
            driver.setAllConstraintsMet(committingStart.id)
            awaitMainUntil { startEntered.count == 0L }
            awaitMainUntil { wm.getWorkInfoById(committingStart.id).get()?.state == WorkInfo.State.RUNNING }

            // 3. Reconcile + scheduleAfterStartupReconcile -> APPEND_OR_REPLACE on START_NAME (never cancels)!
            scheduleStore.clear()
            CheckInWorker.scheduleAfterStartupReconcile(context)
            assertFalse(CheckInWorker.timedOutLoadingWithoutCheckIn.get())
            assertEquals(WorkInfo.State.RUNNING, wm.getWorkInfoById(committingStart.id).get()?.state)

            val appended = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get()
                .single { it.id != committingStart.id }
            assertEquals(WorkInfo.State.BLOCKED, appended.state)

            // 4. Dying START_NAME commits SUCCEEDED -> appended START_NAME runs with 0ms delay -> 1 POST!
            holdStart.countDown()
            awaitMainUntil { wm.getWorkInfoById(appended.id).get()?.state == WorkInfo.State.ENQUEUED }
            driver.setAllConstraintsMet(appended.id)
            awaitMainUntil { wm.getWorkInfoById(appended.id).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals("appended START_NAME must deliver 1 POST", 1, api.checkInRequests.size)
            assertEquals(0, wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().count { !it.state.isFinished })
        } finally {
            holdStart.countDown()
            scheduleStore.clear()
            shutdownPreserveWorkManager(pool)
        }
    }

    @Test fun `appended startup work survives twelve offline restarts with one worker and one POST`() {
        CheckInWorker.startupLoadingWaitMs = 50L
        val api = FakeMdmApi()
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false)
        val coordinator = buildEnrollmentCoordinator(api, FakeIdentity("srv-1", "sek-1"), scheduleStore, 1_000L)
        val wm = initRealCheckInWorkManager(coordinator)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

        // 1. Trigger a real TimedOutLoading handoff, then reconcile while offline (APPEND_OR_REPLACE on START_NAME).
        CheckInWorker.scheduleAfterStartupReconcile(context)
        val timedOut = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single()
        driver.setAllConstraintsMet(timedOut.id)
        awaitMainUntil { wm.getWorkInfoById(timedOut.id).get()?.state == WorkInfo.State.SUCCEEDED }
        assertTrue(CheckInWorker.timedOutLoadingWithoutCheckIn.get())

        scheduleStore.clear()
        CheckInWorker.scheduleAfterStartupReconcile(context)
        assertFalse(CheckInWorker.timedOutLoadingWithoutCheckIn.get())

        // 2. Simulate process restart (process-local Dekker state reset) + 12 offline startup reconciliations.
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
        CheckInWorker.startupReconcileSeq.set(0L)
        repeat(12) { CheckInWorker.scheduleAfterStartupReconcile(context) }

        val pending = wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().filter { !it.state.isFinished }
        assertEquals("must coalesce to exactly 1 pending startup worker across restarts", 1, pending.size)

        // 3. Network recovers: exactly 1 POST!
        driver.setAllConstraintsMet(pending.single().id)
        awaitMainUntil { wm.getWorkInfoById(pending.single().id).get()?.state == WorkInfo.State.SUCCEEDED }
        assertEquals("offline recovery after handoff + 12 restarts must send 1 POST", 1, api.checkInRequests.size)
    }

    @Test fun `restarted appended startup work crossing timeout during reconciliation sends one POST`() {
        CheckInWorker.startupLoadingWaitMs = 150L
        val api = FakeMdmApi()
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false)
        val workerExec = Executors.newSingleThreadExecutor()
        val taskExec = Executors.newSingleThreadExecutor()
        val ioDisp = workerExec.asCoroutineDispatcher()
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), scheduleStore, 1_000L, ioDisp,
        )
        val factory = object : WorkerFactory() {
            override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                CheckInWorker(c, p, coordinator)
        }
        val holdWorker = CountDownLatch(1)
        val workerHeld = CountDownLatch(1)
        try {
            val wm = initPreserveWorkManager(workerExec, taskExec, factory)
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

            // 1. First startup times out while Loading; handoff appends START_NAME offline.
            CheckInWorker.scheduleAfterStartupReconcile(context)
            val firstId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
            driver.setAllConstraintsMet(firstId)
            awaitMainUntil { wm.getWorkInfoById(firstId).get()?.state == WorkInfo.State.SUCCEEDED }
            assertTrue(CheckInWorker.timedOutLoadingWithoutCheckIn.get())
            CheckInWorker.scheduleAfterStartupReconcile(context)

            // 2. Simulate process restart while appended START_NAME is ENQUEUED, then wake it during Loading.
            CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
            CheckInWorker.startupReconcileSeq.set(0L)
            val appended = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get()
                .single { !it.state.isFinished }
            driver.setAllConstraintsMet(appended.id)
            awaitMainUntil { wm.getWorkInfoById(appended.id).get()?.state == WorkInfo.State.RUNNING }
            Thread.sleep(30)

            // 3. Occupy worker thread across timeout while reconcile finishes + calls scheduleAfterStartupReconcile.
            workerExec.execute {
                workerHeld.countDown()
                holdWorker.await(5, TimeUnit.SECONDS)
            }
            assertTrue(workerHeld.await(2, TimeUnit.SECONDS))
            Thread.sleep(220)
            scheduleStore.clear()
            CheckInWorker.scheduleAfterStartupReconcile(context)

            // 4. Release executor: appended START_NAME finishes with 1 POST (not 2) and 0 leftover startup workers.
            holdWorker.countDown()
            awaitMainUntil { wm.getWorkInfoById(appended.id).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals("must send exactly 1 POST, never 2", 1, api.checkInRequests.size)
            assertEquals(0, wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().count { !it.state.isFinished })
        } finally {
            holdWorker.countDown()
            scheduleStore.clear()
            shutdownPreserveWorkManager(workerExec, taskExec)
            ioDisp.close()
        }
    }

    @Test fun `four consecutive loading timeouts still coalesce and deliver one POST upon reconciliation`() {
        CheckInWorker.startupLoadingWaitMs = 40L
        val api = FakeMdmApi()
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false)
        val coordinator = buildEnrollmentCoordinator(api, FakeIdentity("srv-1", "sek-1"), scheduleStore, 1_000L)
        val wm = initRealCheckInWorkManager(coordinator)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

        repeat(4) {
            CheckInWorker.scheduleAfterStartupReconcile(context)
            val current = wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().single { !it.state.isFinished }
            driver.setAllConstraintsMet(current.id)
            awaitMainUntil { wm.getWorkInfoById(current.id).get()?.state == WorkInfo.State.SUCCEEDED }
            assertTrue(CheckInWorker.timedOutLoadingWithoutCheckIn.get())
        }
        assertEquals(0, api.checkInRequests.size)

        scheduleStore.clear()
        CheckInWorker.scheduleAfterStartupReconcile(context)
        val finalWork = wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().single { !it.state.isFinished }
        driver.setAllConstraintsMet(finalWork.id)
        awaitMainUntil { wm.getWorkInfoById(finalWork.id).get()?.state == WorkInfo.State.SUCCEEDED }
        assertEquals(1, api.checkInRequests.size)
        assertEquals(0, wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().count { !it.state.isFinished })
    }
}
