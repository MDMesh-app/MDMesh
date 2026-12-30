package com.mdmesh.core.sync

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.core.telemetry.EventLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** [CheckInWorker] durable retry watermark, mutex-ordered eligibility, and context-free sequence tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CheckInWorkerStartupWatermarkTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
        CheckInWorker.startupLoadingWaitMs = CheckInWorker.STARTUP_LOADING_WAIT_MS
        HandledStartupWorkStore.clearForTest(context)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context, Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
    }

    @After
    fun tearDown() {
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
        CheckInWorker.startupLoadingWaitMs = CheckInWorker.STARTUP_LOADING_WAIT_MS
        HandledStartupWorkStore.clearForTest(context)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun runStartupToSucceeded(wm: WorkManager): WorkInfo {
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
        CheckInWorker.scheduleAfterStartupReconcile(context)
        val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get()
            .single { !it.state.isFinished }.id
        driver.setAllConstraintsMet(startId)
        awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
        return requireNotNull(wm.getWorkInfoById(startId).get())
    }

    private fun inMemoryEventLog(): EventLog {
        val map = HashMap<String, String>()
        return EventLog(
            object : EventLog.Store {
                override fun get(key: String): String? = map[key]
                override fun put(vararg changes: Pair<String, String?>) {
                    for ((k, v) in changes) {
                        if (v == null) map.remove(k) else map[k] = v
                    }
                }
                override fun flush() = Unit
            },
        )
    }

    @Test fun `stale queued retry reused by a third startup HTTP 503 still sends recovery POST`() {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val wm = initRealCheckInWorkManager(context, coordinator)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

        // Startup #1 hits 503 -> queues conditional NOW_NAME retry (30s delay not met).
        runStartupToSucceeded(wm)
        val retryId = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get()
            .single { !it.state.isFinished }.id
        assertEquals(WorkInfo.State.ENQUEUED, wm.getWorkInfoById(retryId).get()?.state)

        // Startup #2 succeeds with HTTP 200 while retryId is still ENQUEUED.
        api.checkInThrows = null
        runStartupToSucceeded(wm)
        assertEquals(1L, HandledStartupWorkStore.currentCheckInSuccessSeq(context))
        assertEquals(WorkInfo.State.ENQUEUED, wm.getWorkInfoById(retryId).get()?.state)

        // Startup #3 hits 503 -> advances retryRequiredAfterSeq=1 and reuses retryId.
        api.checkInThrows = IOException("HTTP 503")
        runStartupToSucceeded(wm)
        assertEquals(3, api.checkInRequests.size)
        assertEquals(
            listOf(retryId),
            wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().filter { !it.state.isFinished }.map { it.id },
        )

        // Server recovers -> reused retryId must send the 4th POST and leave 0 pending workers.
        api.checkInThrows = null
        driver.setInitialDelayMet(retryId)
        driver.setAllConstraintsMet(retryId)
        awaitMainUntil { wm.getWorkInfoById(retryId).get()?.state == WorkInfo.State.SUCCEEDED }

        assertEquals("503 + 200 + 503 + recovery 200", 4, api.checkInRequests.size)
        assertEquals(2L, HandledStartupWorkStore.currentCheckInSuccessSeq(context))
        assertEquals(0, wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished })
        assertEquals(0, wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().count { !it.state.isFinished })
    }

    private fun runUrgentKioskExitAfter503Then200(scheduleUrgent: () -> Unit) {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val eventLog = inMemoryEventLog()
        val coordinator = buildScheduledCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L, eventSink = eventLog,
        )
        val wm = initRealCheckInWorkManager(context, coordinator)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

        // Startup #1 hits 503 -> queues conditional NOW_NAME retry; Startup #2 succeeds with 200.
        runStartupToSucceeded(wm)
        api.checkInThrows = null
        runStartupToSucceeded(wm)
        assertEquals(1L, HandledStartupWorkStore.currentCheckInSuccessSeq(context))
        val pendingRetry = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get()
            .single { !it.state.isFinished }

        // Record real urgent kioskExit and trigger urgent scheduler while stale conditional retry is ENQUEUED.
        eventLog.record("kioskExit", "pin")
        assertEquals(1, eventLog.buffered().size)
        scheduleUrgent()

        val activeNow = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get()
            .single { !it.state.isFinished }
        assertEquals(pendingRetry.id, activeNow.id)
        driver.setInitialDelayMet(activeNow.id)
        driver.setAllConstraintsMet(activeNow.id)
        awaitMainUntil { wm.getWorkInfoById(activeNow.id).get()?.state == WorkInfo.State.SUCCEEDED }

        assertEquals("503 + 200 + urgent kioskExit POST", 3, api.checkInRequests.size)
        assertEquals(listOf("kioskExit"), api.checkInRequests.last().events.map { it.type })
        assertTrue("kioskExit must be delivered and cleared", eventLog.buffered().isEmpty())
    }

    @Test fun `urgent kioskExit via scheduleNow after 503 and 200 delivers event`() =
        runUrgentKioskExitAfter503Then200 { CheckInWorker.scheduleNow(context) }

    @Test fun `urgent kioskExit via scheduleAfterCurrentOnce after 503 and 200 delivers event`() =
        runUrgentKioskExitAfter503Then200 { CheckInWorker.scheduleAfterCurrentOnce(context) }

    @Test fun `delayed startup HTTP 503 return with concurrent regular HTTP 200 skips extra retry`() {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val enteredHandoff = CountDownLatch(1)
        val releaseHandoff = CountDownLatch(1)
        val workerExec = Executors.newFixedThreadPool(3)
        val taskExec = Executors.newSingleThreadExecutor()
        try {
            val wm = initPreserveWorkManager(context, workerExec, taskExec, object : WorkerFactory() {
                override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                    CheckInWorker(c, p, coordinator)
            })
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            HandledStartupWorkStore.onBeforeStartupFailureHandoffForTest = {
                enteredHandoff.countDown()
                releaseHandoff.await(5, TimeUnit.SECONDS)
            }

            CheckInWorker.scheduleAfterStartupReconcile(context)
            val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { enteredHandoff.count == 0L }
            assertEquals(1, api.checkInRequests.size)

            // Regular NOW_NAME completes HTTP 200 while START_NAME's 503 handoff continuation is paused.
            api.checkInThrows = null
            CheckInWorker.scheduleNow(context)
            val nowId = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().single().id
            driver.setAllConstraintsMet(nowId)
            awaitMainUntil { wm.getWorkInfoById(nowId).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals(1L, HandledStartupWorkStore.currentCheckInSuccessSeq(context))

            // Release START_NAME's delayed 503 handoff: must see seq advanced past failureSeq=0 and skip retry.
            releaseHandoff.countDown()
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }

            assertEquals("1x START 503 + 1x NOW 200 only", 2, api.checkInRequests.size)
            assertTrue(HandledStartupWorkStore.isHandled(context, startId))
            assertEquals(0, wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished })
        } finally {
            HandledStartupWorkStore.onBeforeStartupFailureHandoffForTest = null
            releaseHandoff.countDown()
            shutdownPreserveWorkManager(context, workerExec, taskExec)
        }
    }

    @Test fun `conditional retry waiting on coordinator mutex behind active startup HTTP 200 skips duplicate POST`() {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val workerExec = Executors.newFixedThreadPool(3)
        val taskExec = Executors.newSingleThreadExecutor()
        try {
            val wm = initPreserveWorkManager(context, workerExec, taskExec, object : WorkerFactory() {
                override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                    CheckInWorker(c, p, coordinator)
            })
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

            // Startup #1 fails 503 -> enqueues conditional NOW_NAME retry.
            runStartupToSucceeded(wm)
            val retryId = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get()
                .single { !it.state.isFinished }.id

            // Startup #2 acquires coordinator.mutex and suspends awaiting HTTP 200.
            api.checkInThrows = null
            val gate = CompletableDeferred<Unit>()
            api.checkInGate = gate
            CheckInWorker.scheduleAfterStartupReconcile(context)
            val start2Id = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get()
                .single { !it.state.isFinished }.id
            driver.setAllConstraintsMet(start2Id)
            awaitMainUntil { api.checkInRequests.size == 2 }
            assertTrue(coordinator.mutex.isLocked)

            // Conditional retry wakes and blocks on coordinator.mutex while Startup #2 is in-flight.
            driver.setInitialDelayMet(retryId)
            driver.setAllConstraintsMet(retryId)
            awaitMainUntil { wm.getWorkInfoById(retryId).get()?.state == WorkInfo.State.RUNNING }
            repeat(4) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
            assertEquals("retry must wait behind mutex, not POST", 2, api.checkInRequests.size)

            // Startup #2 receives HTTP 200 -> retry acquires mutex, sees checkInSuccessSeq=1 > 0, and skips.
            gate.complete(Unit)
            awaitMainUntil { wm.getWorkInfoById(start2Id).get()?.state == WorkInfo.State.SUCCEEDED }
            awaitMainUntil { wm.getWorkInfoById(retryId).get()?.state == WorkInfo.State.SUCCEEDED }

            assertEquals("1x Startup 503 + 1x Startup 200 only", 2, api.checkInRequests.size)
            assertEquals(1L, HandledStartupWorkStore.currentCheckInSuccessSeq(context))
        } finally {
            shutdownPreserveWorkManager(context, workerExec, taskExec)
        }
    }

    @Test fun `context-free runOnce and runOrHandOff persist checkInSuccessSeq across simulated process restart`() {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val wm = initRealCheckInWorkManager(context, coordinator)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

        // Startup #1 hits 503 -> queues conditional retry1 (retryRequiredAfterSeq = 0).
        runStartupToSucceeded(wm)
        val retry1 = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().single { !it.state.isFinished }.id

        // Context-free runOnce() succeeds with HTTP 200 -> persists checkInSuccessSeq = 1 via bound appContext.
        api.checkInThrows = null
        runBlocking { coordinator.runOnce() }
        assertEquals(1L, HandledStartupWorkStore.currentCheckInSuccessSeq(context))

        // Simulate process restart (clear in-memory sequences): retry1 must still skip using persisted seq=1.
        CheckInWorker.checkInSuccessSeq.set(0L)
        HandledStartupWorkStore.retryRequiredAfterSeq.set(HandledStartupWorkStore.NO_RETRY_REQUIRED_SEQ)
        driver.setInitialDelayMet(retry1)
        driver.setAllConstraintsMet(retry1)
        awaitMainUntil { wm.getWorkInfoById(retry1).get()?.state == WorkInfo.State.SUCCEEDED }
        assertEquals("retry1 must skip after context-free runOnce() + restart", 2, api.checkInRequests.size)

        // Startup #2 hits 503 -> queues conditional retry2 (retryRequiredAfterSeq = 1).
        api.checkInThrows = IOException("HTTP 503")
        runStartupToSucceeded(wm)
        val retry2 = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().single { !it.state.isFinished }.id

        // Simulate restart before context-free runOrHandOff() -> must read persisted 1 and persist 2.
        CheckInWorker.checkInSuccessSeq.set(0L)
        api.checkInThrows = null
        val outcome = runBlocking { coordinator.runOrHandOff() }
        assertEquals(CheckInOutcome.RAN, outcome)
        assertEquals(2L, HandledStartupWorkStore.currentCheckInSuccessSeq(context))

        // Simulate another restart after runOrHandOff(): retry2 must still skip using persisted seq=2.
        CheckInWorker.checkInSuccessSeq.set(0L)
        HandledStartupWorkStore.retryRequiredAfterSeq.set(HandledStartupWorkStore.NO_RETRY_REQUIRED_SEQ)
        driver.setInitialDelayMet(retry2)
        driver.setAllConstraintsMet(retry2)
        awaitMainUntil { wm.getWorkInfoById(retry2).get()?.state == WorkInfo.State.SUCCEEDED }

        assertEquals("503 + runOnce 200 + 503 + runOrHandOff 200", 4, api.checkInRequests.size)
        assertEquals(2L, HandledStartupWorkStore.currentCheckInSuccessSeq(context))
    }
}
