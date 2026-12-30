package com.mdmesh.core.sync

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.impl.WorkManagerImpl
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.DailyTimeWindow
import kotlinx.coroutines.asCoroutineDispatcher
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
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** [CheckInWorker] startup Loading-timeout Dekker handoff and connectivity-interruption regressions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CheckInWorkerStartupHandoffTest {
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

    @Test fun `startup check-in is not lost when reconciliation races awaitLoaded timeout continuation`() {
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
            val wm = initPreserveWorkManager(context, workerExec, taskExec, factory)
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
            shutdownPreserveWorkManager(context, workerExec, taskExec)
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
            val wm = initPreserveWorkManager(context, pool, pool, factory)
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
            shutdownPreserveWorkManager(context, pool)
        }
    }

    @Test fun `appended startup work survives twelve offline restarts with one worker and one POST`() {
        CheckInWorker.startupLoadingWaitMs = 50L
        val api = FakeMdmApi()
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false)
        val coordinator = buildEnrollmentCoordinator(api, FakeIdentity("srv-1", "sek-1"), scheduleStore, 1_000L)
        val wm = initRealCheckInWorkManager(context, coordinator)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

        // 1. Trigger a real TimedOutLoading handoff, then reconcile while offline.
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
            val wm = initPreserveWorkManager(context, workerExec, taskExec, factory)
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

            // 1. First startup times out while Loading; handoff schedules START_NAME offline.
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
            shutdownPreserveWorkManager(context, workerExec, taskExec)
            ioDisp.close()
        }
    }

    @Test fun `four consecutive loading timeouts still coalesce and deliver one POST upon reconciliation`() {
        CheckInWorker.startupLoadingWaitMs = 40L
        val api = FakeMdmApi()
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false)
        val coordinator = buildEnrollmentCoordinator(api, FakeIdentity("srv-1", "sek-1"), scheduleStore, 1_000L)
        val wm = initRealCheckInWorkManager(context, coordinator)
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

    /**
     * Runs the connectivity-interrupted timeout-handoff setup:
     * 1) real START_NAME worker times out while Loading and holds its Result before WorkManager commits,
     * 2) reconcile + scheduleAfterStartupReconcile appends BLOCKED successor,
     * 3) STOP_REASON_CONSTRAINT_CONNECTIVITY resets parent back to ENQUEUED before commit,
     * 4) waiting-worker guard + 12 offline restarts leave parent [ENQUEUED] -> successor [BLOCKED].
     */
    private fun setUpInterruptedParentAndSuccessor(
        wm: WorkManager,
        timeoutReturned: CountDownLatch,
        holdBeforeCommit: CountDownLatch,
        reconcile: () -> Unit,
    ): Pair<UUID, UUID> {
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
        CheckInWorker.scheduleAfterStartupReconcile(context)
        val parentId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
        driver.setAllConstraintsMet(parentId)
        awaitMainUntil { timeoutReturned.count == 0L }
        assertEquals(WorkInfo.State.RUNNING, wm.getWorkInfoById(parentId).get()?.state)
        assertTrue(CheckInWorker.timedOutLoadingWithoutCheckIn.get())

        reconcile()
        CheckInWorker.scheduleAfterStartupReconcile(context)
        assertFalse(CheckInWorker.timedOutLoadingWithoutCheckIn.get())
        val successorId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get()
            .single { it.id != parentId }.id
        assertEquals(WorkInfo.State.BLOCKED, wm.getWorkInfoById(successorId).get()?.state)

        driver.stopRunningWorkWithReason(parentId, WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY)
        holdBeforeCommit.countDown()
        awaitMainUntil { wm.getWorkInfoById(parentId).get()?.state == WorkInfo.State.ENQUEUED }
        repeat(3) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        // Waiting-worker guard: even if handoff flag is armed while BLOCKED/ENQUEUED exists, no 3rd worker appends.
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(true)
        CheckInWorker.scheduleAfterStartupReconcile(context)
        assertFalse(CheckInWorker.timedOutLoadingWithoutCheckIn.get())

        // Simulate 12 offline process restarts (including WorkManager's restart reschedule):
        // must keep strictly [parent ENQUEUED, successor BLOCKED].
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
        CheckInWorker.startupReconcileSeq.set(0L)
        repeat(12) { CheckInWorker.scheduleAfterStartupReconcile(context) }
        (wm as WorkManagerImpl).rescheduleEligibleWork()
        val unfinished = wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().filter { !it.state.isFinished }
        assertEquals(2, unfinished.size)
        return parentId to successorId
    }

    private fun holdingFirstStartFactory(
        coordinator: CheckInCoordinator,
        timeoutReturned: CountDownLatch,
        holdBeforeCommit: CountDownLatch,
    ): WorkerFactory {
        val holdFirst = AtomicBoolean(true)
        return object : WorkerFactory() {
            override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker {
                val delegate = CheckInWorker(c, p, coordinator)
                if (!holdFirst.getAndSet(false)) return delegate
                return object : CoroutineWorker(c, p) {
                    override suspend fun doWork(): Result {
                        val result = delegate.doWork()
                        timeoutReturned.countDown()
                        holdBeforeCommit.await(5, TimeUnit.SECONDS)
                        return result
                    }
                }
            }
        }
    }

    @Test fun `connectivity-interrupted parent and appended successor send one POST and fresh boot still runs`() {
        CheckInWorker.startupLoadingWaitMs = 50L
        val api = FakeMdmApi()
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false)
        val coordinator = buildEnrollmentCoordinator(api, FakeIdentity("srv-1", "sek-1"), scheduleStore, 1_000L)
        val timeoutReturned = CountDownLatch(1)
        val holdBeforeCommit = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val wm = initPreserveWorkManager(
                context, pool, pool, holdingFirstStartFactory(coordinator, timeoutReturned, holdBeforeCommit),
            )
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            val (parentId, successorId) = setUpInterruptedParentAndSuccessor(
                wm, timeoutReturned, holdBeforeCommit,
            ) { scheduleStore.clear() }

            // Restore connectivity: parent runs POST #1 (outputs KEY_STARTUP_HANDLED=true), successor short-circuits!
            driver.setAllConstraintsMet(parentId)
            awaitMainUntil { wm.getWorkInfoById(parentId).get()?.state == WorkInfo.State.SUCCEEDED }
            awaitMainUntil { wm.getWorkInfoById(successorId).get()?.state == WorkInfo.State.ENQUEUED }
            driver.setAllConstraintsMet(successorId)
            awaitMainUntil { wm.getWorkInfoById(successorId).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals("interrupted parent + successor must send strictly 1 POST", 1, api.checkInRequests.size)
            assertEquals(0, wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().count { !it.state.isFinished })

            // Subsequent fresh boot after SUCCEEDED(KEY_STARTUP_HANDLED=true) must still send 1 POST!
            CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
            CheckInWorker.startupReconcileSeq.set(0L)
            CheckInWorker.scheduleAfterStartupReconcile(context)
            val nextBoot = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get()
                .single { !it.state.isFinished }
            driver.setAllConstraintsMet(nextBoot.id)
            awaitMainUntil { wm.getWorkInfoById(nextBoot.id).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals("subsequent boot must not inherit prior KEY_STARTUP_HANDLED=true", 2, api.checkInRequests.size)
        } finally {
            holdBeforeCommit.countDown()
            scheduleStore.clear()
            shutdownPreserveWorkManager(context, pool)
        }
    }

    @Test fun `connectivity-interrupted parent hitting HTTP 503 hands off once and successor skips duplicate POST`() {
        CheckInWorker.startupLoadingWaitMs = 50L
        val api = FakeMdmApi()
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false)
        val coordinator = buildEnrollmentCoordinator(api, FakeIdentity("srv-1", "sek-1"), scheduleStore, 1_000L)
        val timeoutReturned = CountDownLatch(1)
        val holdBeforeCommit = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val wm = initPreserveWorkManager(
                context, pool, pool, holdingFirstStartFactory(coordinator, timeoutReturned, holdBeforeCommit),
            )
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            val (parentId, successorId) = setUpInterruptedParentAndSuccessor(
                wm, timeoutReturned, holdBeforeCommit,
            ) { scheduleStore.clear() }

            // Server is returning 503 on connectivity restore: parent fails once, hands off to NOW_NAME,
            // and outputs KEY_STARTUP_HANDLED=true so successor does NOT fire an immediate duplicate POST.
            api.checkInThrows = IOException("HTTP 503")
            driver.setAllConstraintsMet(parentId)
            awaitMainUntil { wm.getWorkInfoById(parentId).get()?.state == WorkInfo.State.SUCCEEDED }
            awaitMainUntil { wm.getWorkInfoById(successorId).get()?.state == WorkInfo.State.ENQUEUED }
            driver.setAllConstraintsMet(successorId)
            awaitMainUntil { wm.getWorkInfoById(successorId).get()?.state == WorkInfo.State.SUCCEEDED }

            assertEquals("must attempt exactly 1 POST, not 2", 1, api.checkInRequests.size)
            assertEquals(0, wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().count { !it.state.isFinished })
            val pendingNow = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get()
                .filter { !it.state.isFinished }
            assertEquals("retry must be handed off to NOW_NAME", 1, pendingNow.size)
        } finally {
            holdBeforeCommit.countDown()
            scheduleStore.clear()
            shutdownPreserveWorkManager(context, pool)
        }
    }

    @Test fun `scheduleAfterStartupReconcile skips APPEND_OR_REPLACE when a START_NAME worker is already waiting`() {
        val api = FakeMdmApi()
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val wm = initRealCheckInWorkManager(context, coordinator)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

        // Enqueue an unstarted START_NAME worker (ENQUEUED, network unmet).
        CheckInWorker.scheduleAfterStartupReconcile(context)
        val initial = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single()
        assertEquals(WorkInfo.State.ENQUEUED, initial.state)

        // Even if Dekker handoff flag is armed, do NOT append a second worker behind an already-waiting START_NAME.
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(true)
        CheckInWorker.scheduleAfterStartupReconcile(context)
        assertFalse(CheckInWorker.timedOutLoadingWithoutCheckIn.get())

        val unfinished = wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().filter { !it.state.isFinished }
        assertEquals("must not append behind an ENQUEUED START_NAME", 1, unfinished.size)
        assertEquals(initial.id, unfinished.single().id)

        driver.setAllConstraintsMet(initial.id)
        awaitMainUntil { wm.getWorkInfoById(initial.id).get()?.state == WorkInfo.State.SUCCEEDED }
        assertEquals(1, api.checkInRequests.size)
    }

    @Test fun `fresh boot replaces pending handled successor when schedule opens and coalesces offline restarts`() {
        CheckInWorker.startupLoadingWaitMs = 50L
        val api = FakeMdmApi()
        val weekday = ConfigCheckInSchedule(
            window = DailyTimeWindow(days = listOf(1, 2, 3, 4, 5), startMinute = 480, endMinute = 960),
        )
        var now = Instant.parse("2026-03-02T20:00:00Z") // closed window on Boot A
        val scheduleStore = CheckInScheduleStore.inMemory(autoLoad = false)
        val coordinator = buildScheduledCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), scheduleStore, 1_000L, clock = { now },
        )
        val timeoutReturned = CountDownLatch(1)
        val holdBeforeCommit = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val wm = initPreserveWorkManager(
                context, pool, pool, holdingFirstStartFactory(coordinator, timeoutReturned, holdBeforeCommit),
            )
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            val (parentId, successorId) = setUpInterruptedParentAndSuccessor(
                wm, timeoutReturned, holdBeforeCommit,
            ) { scheduleStore.set(weekday) }
            driver.setAllConstraintsMet(parentId)
            awaitMainUntil { wm.getWorkInfoById(parentId).get()?.state == WorkInfo.State.SUCCEEDED }
            awaitMainUntil { wm.getWorkInfoById(successorId).get()?.state == WorkInfo.State.ENQUEUED }
            assertEquals(0, api.checkInRequests.size)

            now = Instant.parse("2026-03-03T10:00:00Z") // Boot B: open window, replace handled stub before it runs
            CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
            CheckInWorker.startupReconcileSeq.set(0L)
            repeat(13) { CheckInWorker.scheduleAfterStartupReconcile(context) }

            val pending = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().filter { !it.state.isFinished }
            assertEquals("dead stub replaced and 12 offline calls coalesce to 1", 1, pending.size)
            assertNotEquals("fresh boot must replace handled stub", successorId, pending.single().id)
            driver.setAllConstraintsMet(pending.single().id)
            awaitMainUntil { wm.getWorkInfoById(pending.single().id).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals("fresh boot in open window must send strictly 1 POST", 1, api.checkInRequests.size)
        } finally {
            holdBeforeCommit.countDown(); scheduleStore.clear(); shutdownPreserveWorkManager(context, pool)
        }
    }

    private fun runDelayedReconcileOnChangedRace(serverFails: Boolean) {
        val api = FakeMdmApi().apply { if (serverFails) checkInThrows = IOException("HTTP 503") }
        val openSchedule = ConfigCheckInSchedule(
            window = DailyTimeWindow(days = listOf(1, 2, 3, 4, 5), startMinute = 480, endMinute = 960),
        )
        val configStore = InMemoryConfigStateStore().apply {
            delivered = ConfigApplyPayload(revision = "rev-1", checkInSchedule = openSchedule)
        }
        val onChangedEntered = CountDownLatch(1)
        val releaseOnChanged = CountDownLatch(1)
        val scheduleStore = CheckInScheduleStore.inMemory(
            configStateStore = configStore,
            onChanged = { onChangedEntered.countDown(); releaseOnChanged.await(5, TimeUnit.SECONDS) },
            autoLoad = false,
            awaitInitialReconcile = true,
        )
        val coordinator = buildScheduledCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), scheduleStore, 1_000L,
            clock = { Instant.parse("2026-03-02T10:00:00Z") },
        )
        val pool = Executors.newFixedThreadPool(3)
        try {
            val wm = initPreserveWorkManager(context, pool, pool, object : WorkerFactory() {
                override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                    CheckInWorker(c, p, coordinator)
            })
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            val handledBefore = CheckInWorker.startupHandledSeq.get()

            CheckInWorker.scheduleAfterStartupReconcile(context)
            val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.RUNNING }
            Thread.sleep(30)

            val reconcileDone = CountDownLatch(1)
            pool.execute {
                scheduleStore.reconcileWithConfig(configStore)
                CheckInWorker.scheduleAfterStartupReconcile(context, handledBefore)
                reconcileDone.countDown()
            }
            assertTrue(onChangedEntered.await(2, TimeUnit.SECONDS))
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
            releaseOnChanged.countDown()
            assertTrue(reconcileDone.await(2, TimeUnit.SECONDS))
            repeat(3) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }

            assertEquals("must send strictly 1 POST, never a duplicate second root", 1, api.checkInRequests.size)
            assertEquals(0, wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().count { !it.state.isFinished })
            val pendingNow = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished }
            assertEquals(if (serverFails) 1 else 0, pendingNow)
        } finally {
            releaseOnChanged.countDown(); shutdownPreserveWorkManager(context, pool)
        }
    }

    @Test fun `delayed reconciliation onChanged after waiting START_NAME HTTP 200 sends one POST`() =
        runDelayedReconcileOnChangedRace(serverFails = false)

    @Test fun `delayed reconciliation onChanged after waiting START_NAME HTTP 503 sends one POST`() =
        runDelayedReconcileOnChangedRace(serverFails = true)
}
