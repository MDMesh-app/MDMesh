package com.mdmesh.core.sync

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.impl.WorkManagerImpl
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.DailyTimeWindow
import kotlinx.coroutines.CompletableDeferred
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** [CheckInWorker] startup connectivity-interruption, handled-stub, and delayed-reconcile regressions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CheckInWorkerStartupHandoffTest {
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

    private fun openReconcileStores(
        onChangedEntered: CountDownLatch,
        releaseOnChanged: CountDownLatch,
    ): Pair<InMemoryConfigStateStore, CheckInScheduleStore> {
        val openSchedule = ConfigCheckInSchedule(
            window = DailyTimeWindow(days = listOf(1, 2, 3, 4, 5), startMinute = 480, endMinute = 960),
        )
        val configStore = InMemoryConfigStateStore().apply {
            delivered = ConfigApplyPayload(revision = "rev-1", checkInSchedule = openSchedule)
        }
        val scheduleStore = CheckInScheduleStore.inMemory(
            configStateStore = configStore,
            onChanged = { onChangedEntered.countDown(); releaseOnChanged.await(5, TimeUnit.SECONDS) },
            autoLoad = false,
            awaitInitialReconcile = true,
        )
        return configStore to scheduleStore
    }

    private fun runDelayedReconcileOnChangedRace(serverFails: Boolean, holdPersist: Boolean = false) {
        val api = FakeMdmApi().apply { if (serverFails) checkInThrows = IOException("HTTP 503") }
        val onChangedEntered = CountDownLatch(1)
        val releaseOnChanged = CountDownLatch(1)
        val persistEntered = CountDownLatch(1)
        val releasePersist = CountDownLatch(1)
        val (configStore, scheduleStore) = openReconcileStores(onChangedEntered, releaseOnChanged)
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
            if (holdPersist) {
                HandledStartupWorkStore.onBeforePersistForTest = {
                    persistEntered.countDown(); releasePersist.await(5, TimeUnit.SECONDS)
                }
            }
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
            if (holdPersist) {
                awaitMainUntil { persistEntered.count == 0L }
                assertEquals("worker must reach persistence barrier", 0L, persistEntered.count)
                assertTrue(CheckInWorker.startupHandledSeq.get() > handledBefore)
                assertEquals(WorkInfo.State.RUNNING, wm.getWorkInfoById(startId).get()?.state)
                releaseOnChanged.countDown()
                assertTrue(reconcileDone.await(2, TimeUnit.SECONDS))
                releasePersist.countDown()
            }
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
            releaseOnChanged.countDown()
            assertTrue(reconcileDone.await(2, TimeUnit.SECONDS))
            repeat(3) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }

            assertEquals("must send strictly 1 POST, never a duplicate second root", 1, api.checkInRequests.size)
            assertEquals(listOf(startId), wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().map { it.id })
            assertEquals(0, wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().count { !it.state.isFinished })
            val pendingNow = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished }
            assertEquals(if (serverFails) 1 else 0, pendingNow)
        } finally {
            HandledStartupWorkStore.onBeforePersistForTest = null
            releaseOnChanged.countDown(); releasePersist.countDown()
            shutdownPreserveWorkManager(context, pool)
        }
    }

    @Test fun `delayed reconciliation onChanged after waiting START_NAME HTTP 200 sends one POST`() =
        runDelayedReconcileOnChangedRace(serverFails = false)

    @Test fun `delayed reconciliation onChanged after waiting START_NAME HTTP 503 sends one POST`() =
        runDelayedReconcileOnChangedRace(serverFails = true)

    /**
     * Reproduces connectivity stop queued on WorkManager's serial task executor before `SUCCEEDED` commits:
     * returns the work ID after it has handled its POST (200 or 503) and been reset back to `ENQUEUED`.
     */
    private fun interruptRealStartAfterHandledPost(
        wm: WorkManager,
        api: FakeMdmApi,
        taskExec: ExecutorService,
        serverFails: Boolean = false,
    ): UUID {
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
        val gate = CompletableDeferred<Unit>()
        api.checkInGate = gate
        val handledBefore = CheckInWorker.startupHandledSeq.get()

        CheckInWorker.scheduleAfterStartupReconcile(context)
        val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
        driver.setAllConstraintsMet(startId)
        awaitMainUntil { api.checkInRequests.size == 1 }

        val taskHeld = CountDownLatch(1)
        val releaseTaskExec = CountDownLatch(1)
        taskExec.execute {
            taskHeld.countDown()
            releaseTaskExec.await(5, TimeUnit.SECONDS)
        }
        assertTrue(taskHeld.await(2, TimeUnit.SECONDS))
        try {
            driver.stopRunningWorkWithReason(startId, WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY)
            gate.complete(Unit)
            if (serverFails) {
                // While taskExec is paused, NOW_NAME cannot be durably inserted yet:
                // handled marker must NOT be persisted or published before NOW_NAME commits.
                repeat(4) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(25) }
                assertFalse(HandledStartupWorkStore.isHandled(context, startId))
                assertEquals(handledBefore, CheckInWorker.startupHandledSeq.get())
            } else {
                awaitMainUntil { CheckInWorker.startupHandledSeq.get() > handledBefore }
                Thread.sleep(30)
            }
        } finally {
            releaseTaskExec.countDown()
        }
        awaitMainUntil {
            CheckInWorker.startupHandledSeq.get() > handledBefore &&
                wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.ENQUEUED
        }
        if (serverFails) {
            val pendingNow = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().filter { !it.state.isFinished }
            assertEquals("NOW_NAME retry must be durably inserted once taskExec runs", 1, pendingNow.size)
        }
        repeat(3) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        (wm as WorkManagerImpl).rescheduleEligibleWork()
        return startId
    }

    private fun runPostHandledStopReconnect(serverFails: Boolean, simulateProcessRestart: Boolean) {
        val api = FakeMdmApi().apply { if (serverFails) checkInThrows = IOException("HTTP 503") }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val workerExec = Executors.newFixedThreadPool(2)
        val taskExec = Executors.newSingleThreadExecutor()
        try {
            val wm = initPreserveWorkManager(context, workerExec, taskExec, object : WorkerFactory() {
                override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                    CheckInWorker(c, p, coordinator)
            })
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            val startId = interruptRealStartAfterHandledPost(wm, api, taskExec, serverFails = serverFails)
            if (simulateProcessRestart) CheckInWorker.lastHandledStartupWorkId = null

            // Restore connectivity: same work ID re-executes and MUST short-circuit with 0 duplicate POSTs!
            api.checkInGate = null
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals(WorkInfo.State.SUCCEEDED, wm.getWorkInfoById(startId).get()?.state)

            assertEquals("post-POST connectivity stop must not duplicate POST", 1, api.checkInRequests.size)
            assertEquals(0, wm.getWorkInfosByTag(CheckInWorker.START_NAME).get().count { !it.state.isFinished })
            val pendingNow = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished }
            assertEquals(if (serverFails) 1 else 0, pendingNow)
        } finally {
            shutdownPreserveWorkManager(context, workerExec, taskExec)
        }
    }

    @Test fun `post-POST connectivity stop after HTTP 200 does not duplicate POST on same-process reconnect`() =
        runPostHandledStopReconnect(serverFails = false, simulateProcessRestart = false)

    @Test fun `post-POST connectivity stop after HTTP 200 does not duplicate POST after process restart`() =
        runPostHandledStopReconnect(serverFails = false, simulateProcessRestart = true)

    @Test fun `post-POST connectivity stop after HTTP 503 does not duplicate POST and keeps NOW retry`() =
        runPostHandledStopReconnect(serverFails = true, simulateProcessRestart = true)

    @Test fun `fresh boot replaces ENQUEUED START_NAME handled before connectivity stop and coalesces restarts`() {
        val api = FakeMdmApi()
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val workerExec = Executors.newFixedThreadPool(2)
        val taskExec = Executors.newSingleThreadExecutor()
        try {
            val wm = initPreserveWorkManager(context, workerExec, taskExec, object : WorkerFactory() {
                override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                    CheckInWorker(c, p, coordinator)
            })
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            val handledId = interruptRealStartAfterHandledPost(wm, api, taskExec)

            // Simulate fresh Boot B: clear process-local cache while SharedPreferences retains handledId.
            CheckInWorker.lastHandledStartupWorkId = null
            CheckInWorker.startupReconcileSeq.set(0L)
            CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
            repeat(13) { CheckInWorker.scheduleAfterStartupReconcile(context) }

            val pending = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().filter { !it.state.isFinished }
            assertEquals("dead handled work must be replaced and 12 offline calls coalesce to 1", 1, pending.size)
            assertNotEquals("fresh boot must replace already-handled work ID", handledId, pending.single().id)

            api.checkInGate = null
            driver.setAllConstraintsMet(pending.single().id)
            awaitMainUntil { wm.getWorkInfoById(pending.single().id).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals("fresh boot must send strictly 1 new POST (2 total)", 2, api.checkInRequests.size)
        } finally {
            shutdownPreserveWorkManager(context, workerExec, taskExec)
        }
    }

    @Test fun `reconcile resuming while handled START_NAME HTTP 200 blocks in persistence sends one POST`() =
        runDelayedReconcileOnChangedRace(serverFails = false, holdPersist = true)

    @Test fun `reconcile resuming while handled START_NAME HTTP 503 blocks in persistence sends one POST`() =
        runDelayedReconcileOnChangedRace(serverFails = true, holdPersist = true)

    @Test fun `HTTP 503 retry handoff DB insert failure leaves START_NAME retryable and unhandled`() {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val workerExec = Executors.newFixedThreadPool(2)
        val taskExec = Executors.newSingleThreadExecutor()
        val wm = initPreserveWorkManager(context, workerExec, taskExec, object : WorkerFactory() {
            override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                CheckInWorker(c, p, coordinator)
        })
        val db = (wm as WorkManagerImpl).workDatabase.openHelper.writableDatabase
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
        val handledBefore = CheckInWorker.startupHandledSeq.get()
        try {
            db.execSQL(
                "CREATE TRIGGER fail_now_retry BEFORE INSERT ON WorkName " +
                    "WHEN NEW.name = '${CheckInWorker.NOW_NAME}' " +
                    "BEGIN SELECT RAISE(ABORT, 'injected retry db failure'); END;",
            )
            CheckInWorker.scheduleAfterStartupReconcile(context)
            val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
            driver.setAllConstraintsMet(startId)
            awaitMainUntil {
                val info = wm.getWorkInfoById(startId).get()
                info?.state == WorkInfo.State.ENQUEUED && info.runAttemptCount == 1
            }
            // Drain Processor.onExecuted on main looper + TestScheduler reschedule on taskExec.
            repeat(5) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }

            assertEquals(1, api.checkInRequests.size)
            assertFalse("must not mark handled in memory", HandledStartupWorkStore.isHandled(context, startId))
            CheckInWorker.lastHandledStartupWorkId = null
            assertFalse("must not persist handled ID on disk", HandledStartupWorkStore.isHandled(context, startId))
            assertEquals(handledBefore, CheckInWorker.startupHandledSeq.get())
            assertEquals(0, wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished })

            // Drop injected DB fault, restore server, and confirm START_NAME retries and recovers cleanly.
            db.execSQL("DROP TRIGGER IF EXISTS fail_now_retry")
            api.checkInThrows = null
            driver.setInitialDelayMet(startId)
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }

            assertEquals("retry must send the recovery POST", 2, api.checkInRequests.size)
            assertTrue(HandledStartupWorkStore.isHandled(context, startId))
            assertTrue(CheckInWorker.startupHandledSeq.get() > handledBefore)
        } finally {
            runCatching { db.execSQL("DROP TRIGGER IF EXISTS fail_now_retry") }
            shutdownPreserveWorkManager(context, workerExec, taskExec)
        }
    }

    private fun start503AndQueueConnectivityStop(
        wm: WorkManager,
        api: FakeMdmApi,
        taskExec: ExecutorService,
        onTaskPaused: () -> Unit = {},
    ): UUID {
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
        val gate = CompletableDeferred<Unit>()
        api.checkInGate = gate
        CheckInWorker.scheduleAfterStartupReconcile(context)
        val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
        driver.setAllConstraintsMet(startId)
        awaitMainUntil { api.checkInRequests.size == 1 }

        val taskHeld = CountDownLatch(1)
        val releaseTaskExec = CountDownLatch(1)
        taskExec.execute { taskHeld.countDown(); releaseTaskExec.await(5, TimeUnit.SECONDS) }
        assertTrue(taskHeld.await(2, TimeUnit.SECONDS))
        try {
            onTaskPaused()
            driver.stopRunningWorkWithReason(startId, WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY)
            gate.complete(Unit)
            repeat(3) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        } finally {
            releaseTaskExec.countDown()
        }
        return startId
    }

    @Test fun `rapid reconnect after HTTP 503 while publication is delayed sends one POST`() {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val workerExec = Executors.newFixedThreadPool(3)
        val taskExec = Executors.newSingleThreadExecutor()
        val lockExec = Executors.newSingleThreadExecutor()
        val releaseQueueLock = CountDownLatch(1)
        try {
            val wm = initPreserveWorkManager(context, workerExec, taskExec, object : WorkerFactory() {
                override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                    CheckInWorker(c, p, coordinator)
            })
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            val handledBefore = CheckInWorker.startupHandledSeq.get()
            val startId = start503AndQueueConnectivityStop(wm, api, taskExec) {
                val lockHeld = CountDownLatch(1)
                lockExec.execute {
                    synchronized(CheckInWorker.startupQueueLock) {
                        lockHeld.countDown()
                        releaseQueueLock.await(5, TimeUnit.SECONDS)
                    }
                }
                assertTrue(lockHeld.await(2, TimeUnit.SECONDS))
            }

            awaitMainUntil {
                wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.ENQUEUED &&
                    wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished } == 1
            }
            repeat(3) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(15) }
            assertEquals("publication must still be delayed", handledBefore, CheckInWorker.startupHandledSeq.get())

            // Rapid reconnect launches execution #2 of the exact same UUID before publication completes.
            api.checkInGate = null
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.RUNNING }
            repeat(4) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
            assertEquals("execution #2 must wait on StartupWorkLocks, not POST", 1, api.checkInRequests.size)

            releaseQueueLock.countDown()
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
            val handledOutput = wm.getWorkInfoById(startId).get()
                ?.outputData?.getBoolean(CheckInWorker.KEY_STARTUP_HANDLED, false)
            assertEquals(true, handledOutput)
            assertEquals("rapid reconnect after HTTP 503 must send strictly 1 POST", 1, api.checkInRequests.size)
            assertEquals(handledBefore + 1, CheckInWorker.startupHandledSeq.get())
            assertEquals(1, wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished })
            awaitMainUntil { StartupWorkLocks.activeCountForTest() == 0 }
            assertEquals(0, StartupWorkLocks.activeCountForTest())
        } finally {
            releaseQueueLock.countDown()
            shutdownPreserveWorkManager(context, workerExec, taskExec, lockExec)
        }
    }

    @Test fun `rapid reconnect after HTTP 503 retry DB insert failure preserves retry eligibility`() {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val workerExec = Executors.newFixedThreadPool(3)
        val taskExec = Executors.newSingleThreadExecutor()
        val wm = initPreserveWorkManager(context, workerExec, taskExec, object : WorkerFactory() {
            override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                CheckInWorker(c, p, coordinator)
        })
        val db = (wm as WorkManagerImpl).workDatabase.openHelper.writableDatabase
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
        val handledBefore = CheckInWorker.startupHandledSeq.get()
        try {
            db.execSQL(
                "CREATE TRIGGER fail_now_retry_rapid BEFORE INSERT ON WorkName " +
                    "WHEN NEW.name = '${CheckInWorker.NOW_NAME}' " +
                    "BEGIN SELECT RAISE(ABORT, 'injected rapid retry db failure'); END;",
            )
            val startId = start503AndQueueConnectivityStop(wm, api, taskExec)

            awaitMainUntil {
                wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.ENQUEUED &&
                    StartupWorkLocks.activeCountForTest() == 0
            }
            assertFalse(HandledStartupWorkStore.isHandled(context, startId))
            assertEquals(handledBefore, CheckInWorker.startupHandledSeq.get())
            assertEquals(0, wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished })

            // Drop DB fault and recover server, then reconnect immediately: execution #2 must retry and succeed.
            db.execSQL("DROP TRIGGER IF EXISTS fail_now_retry_rapid")
            api.checkInThrows = null
            api.checkInGate = null
            repeat(3) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(15) }
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }

            assertEquals("must send initial 503 + recovery 200 POST", 2, api.checkInRequests.size)
            assertTrue(HandledStartupWorkStore.isHandled(context, startId))
            assertEquals(handledBefore + 1, CheckInWorker.startupHandledSeq.get())
            awaitMainUntil { StartupWorkLocks.activeCountForTest() == 0 }
            assertEquals(0, StartupWorkLocks.activeCountForTest())
        } finally {
            runCatching { db.execSQL("DROP TRIGGER IF EXISTS fail_now_retry_rapid") }
            shutdownPreserveWorkManager(context, workerExec, taskExec)
        }
    }

    @Test fun `HTTP 200 startup check-in cancelled right after the response sends one POST`() {
        val api = FakeMdmApi()
        val responded = CountDownLatch(1)
        val releaseResponse = CountDownLatch(1)
        val coordinator = buildScheduledCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
            eventSink = object : EventSink by NoopEventSink {
                override fun delivered(accepted: Int?) {
                    responded.countDown()
                    releaseResponse.await(5, TimeUnit.SECONDS)
                }
            },
        )
        val pool = Executors.newFixedThreadPool(3)
        try {
            val wm = initPreserveWorkManager(context, pool, pool, object : WorkerFactory() {
                override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                    CheckInWorker(c, p, coordinator)
            })
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            CheckInWorker.scheduleAfterStartupReconcile(context)
            val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { responded.count == 0L }

            // Connectivity drops while the accepted response is being processed, then returns at once.
            driver.stopRunningWorkWithReason(startId, WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.ENQUEUED }
            releaseResponse.countDown()

            awaitMainUntil {
                // Repeated: the test scheduler drops a constraints signal sent before the stopped run has ended.
                if (wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.ENQUEUED) {
                    driver.setAllConstraintsMet(startId)
                }
                wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED
            }
            assertEquals("an accepted startup check-in must not be sent again", 1, api.checkInRequests.size)
        } finally {
            releaseResponse.countDown()
            shutdownPreserveWorkManager(context, pool)
        }
    }

    @Test fun `failure after HTTP 200 does not queue a startup retry`() {
        val api = FakeMdmApi()
        val coordinator = buildScheduledCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
            eventSink = object : EventSink by NoopEventSink {
                override fun delivered(accepted: Int?) = throw IOException("event store write failed")
            },
        )
        val wm = initRealCheckInWorkManager(context, coordinator)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

        CheckInWorker.scheduleAfterStartupReconcile(context)
        val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
        driver.setAllConstraintsMet(startId)
        awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }

        assertEquals(1, api.checkInRequests.size)
        assertEquals(0, wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished })
    }
}
