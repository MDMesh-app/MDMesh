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
import com.mdmesh.core.telemetry.EventLog
import com.mdmesh.proto.EventType
import kotlinx.coroutines.CompletableDeferred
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
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** [CheckInWorker] startup rapid-reconnect overlap, coordinator return cancellation, and retry durability tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CheckInWorkerStartupOverlapTest {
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

    /** Captures a runnable dispatched onto [delegate] from [matchThread] (after [skipCount]) until [release]. */
    private class CaptureFromThreadExecutor(
        private val delegate: Executor,
        private val skipCount: Int = 0,
        private val matchThread: () -> Thread?,
    ) : Executor {
        val armed = AtomicBoolean(false)
        val captured = CountDownLatch(1)
        private val remainingSkips = AtomicInteger(skipCount)
        private val held = AtomicReference<Runnable?>(null)

        override fun execute(command: Runnable) {
            if (armed.get() && Thread.currentThread() === matchThread()) {
                if (remainingSkips.getAndDecrement() <= 0 && held.compareAndSet(null, command)) {
                    captured.countDown()
                    return
                }
            }
            delegate.execute(command)
        }

        fun release() {
            held.getAndSet(null)?.let(delegate::execute)
        }
    }

    private fun startAndQueueConnectivityStop(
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
            repeat(5) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }

            assertEquals(1, api.checkInRequests.size)
            assertFalse("must not mark handled in memory", HandledStartupWorkStore.isHandled(context, startId))
            CheckInWorker.lastHandledStartupWorkId = null
            assertFalse("must not persist handled ID on disk", HandledStartupWorkStore.isHandled(context, startId))
            assertEquals(handledBefore, CheckInWorker.startupHandledSeq.get())
            assertEquals(0, wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished })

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
            val startId = startAndQueueConnectivityStop(wm, api, taskExec) {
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

    @Test fun `rapid reconnect after HTTP 503 retry DB insert failure overlaps and preserves retry eligibility`() {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val workerExec = Executors.newFixedThreadPool(3)
        val taskThread = AtomicReference<Thread?>(null)
        val taskExec = Executors.newSingleThreadExecutor { r -> Thread(r).also(taskThread::set) }
        // Skip resume #1 (getWorkInfosForUniqueWork) and capture resume #2 (failed enqueueUniqueWork DB insert).
        val gatingWorker = CaptureFromThreadExecutor(workerExec, skipCount = 1) { taskThread.get() }
        val wm = initPreserveWorkManager(context, gatingWorker, taskExec, object : WorkerFactory() {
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
            val startId = startAndQueueConnectivityStop(wm, api, taskExec) { gatingWorker.armed.set(true) }

            assertTrue(gatingWorker.captured.await(2, TimeUnit.SECONDS))
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.ENQUEUED }
            assertEquals("execution #1 must still hold StartupWorkLocks", 1, StartupWorkLocks.activeCountForTest())
            assertFalse(HandledStartupWorkStore.isHandled(context, startId))

            // Drop DB fault, recover server, and start execution #2 WHILE execution #1 still holds the lock.
            db.execSQL("DROP TRIGGER IF EXISTS fail_now_retry_rapid")
            api.checkInThrows = null
            api.checkInGate = null
            repeat(3) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(15) }
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.RUNNING }
            repeat(4) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
            assertEquals("execution #2 must wait for execution #1's failed handoff", 1, api.checkInRequests.size)

            gatingWorker.release()
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals("must send initial 503 + recovery 200 POST", 2, api.checkInRequests.size)
            assertTrue(HandledStartupWorkStore.isHandled(context, startId))
            assertEquals(handledBefore + 1, CheckInWorker.startupHandledSeq.get())
            awaitMainUntil { StartupWorkLocks.activeCountForTest() == 0 }
        } finally {
            gatingWorker.release()
            runCatching { db.execSQL("DROP TRIGGER IF EXISTS fail_now_retry_rapid") }
            shutdownPreserveWorkManager(context, workerExec, taskExec)
        }
    }

    @Test fun `HTTP 200 delayed coordinator return cancellation does not duplicate POST on rapid reconnect`() {
        val api = FakeMdmApi()
        val ioThread = AtomicReference<Thread?>(null)
        val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r).also(ioThread::set) }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
            ioDispatcher = ioExec.asCoroutineDispatcher(),
        )
        val workerExec = Executors.newFixedThreadPool(3)
        val taskExec = Executors.newSingleThreadExecutor()
        val gatingWorker = CaptureFromThreadExecutor(workerExec) { ioThread.get() }
        try {
            val wm = initPreserveWorkManager(context, gatingWorker, taskExec, object : WorkerFactory() {
                override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                    CheckInWorker(c, p, coordinator)
            })
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            val handledBefore = CheckInWorker.startupHandledSeq.get()
            val startId = startAndQueueConnectivityStop(wm, api, taskExec) { gatingWorker.armed.set(true) }

            assertTrue(gatingWorker.captured.await(2, TimeUnit.SECONDS))
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.ENQUEUED }
            assertEquals(
                "HTTP 200 must publish before ioDispatcher returns",
                handledBefore + 1,
                CheckInWorker.startupHandledSeq.get(),
            )
            assertEquals("execution #1 must still hold StartupWorkLocks", 1, StartupWorkLocks.activeCountForTest())

            // Reconnect launches execution #2 while execution #1's cancelled return continuation is still held.
            api.checkInGate = null
            repeat(3) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(15) }
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.RUNNING }
            repeat(4) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
            assertEquals("execution #2 must wait on StartupWorkLocks", 1, api.checkInRequests.size)

            gatingWorker.release()
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals("rapid reconnect after HTTP 200 must send strictly 1 POST", 1, api.checkInRequests.size)
            assertEquals(handledBefore + 1, CheckInWorker.startupHandledSeq.get())
            assertEquals(0, wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished })
            awaitMainUntil { StartupWorkLocks.activeCountForTest() == 0 }
        } finally {
            gatingWorker.release()
            shutdownPreserveWorkManager(context, workerExec, taskExec, ioExec)
        }
    }

    @Test fun `START_NAME HTTP 503 overlapping RUNNING NOW_NAME appends retry instead of dropping it`() {
        val api = FakeMdmApi()
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val nowPostDone = CountDownLatch(1)
        val releaseNowWorker = CountDownLatch(1)
        val holdFirstNow = AtomicBoolean(true)
        val workerExec = Executors.newFixedThreadPool(3)
        val taskExec = Executors.newSingleThreadExecutor()
        try {
            val wm = initPreserveWorkManager(context, workerExec, taskExec, object : WorkerFactory() {
                override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker {
                    val delegate = CheckInWorker(c, p, coordinator)
                    val isStartup = p.inputData.getBoolean(CheckInWorker.KEY_IS_STARTUP, false)
                    if (isStartup || !holdFirstNow.getAndSet(false)) return delegate
                    return object : CoroutineWorker(c, p) {
                        override suspend fun doWork(): Result {
                            val result = delegate.doWork()
                            nowPostDone.countDown()
                            releaseNowWorker.await(5, TimeUnit.SECONDS)
                            return result
                        }
                    }
                }
            })
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

            // Start an existing NOW_NAME worker, complete its HTTP 200, and hold it in RUNNING.
            CheckInWorker.scheduleNow(context)
            val nowId1 = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().single().id
            driver.setAllConstraintsMet(nowId1)
            awaitMainUntil { nowPostDone.count == 0L }
            assertEquals(WorkInfo.State.RUNNING, wm.getWorkInfoById(nowId1).get()?.state)

            // Now START_NAME hits HTTP 503 while NOW_NAME is still RUNNING.
            api.checkInThrows = IOException("HTTP 503")
            CheckInWorker.scheduleAfterStartupReconcile(context)
            val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
            val startHandled = wm.getWorkInfoById(startId).get()
                ?.outputData?.getBoolean(CheckInWorker.KEY_STARTUP_HANDLED, false)
            assertEquals(true, startHandled)

            // Finish the earlier NOW_NAME worker: the appended 30s retry must remain ENQUEUED and recover on 200.
            releaseNowWorker.countDown()
            awaitMainUntil { wm.getWorkInfoById(nowId1).get()?.state == WorkInfo.State.SUCCEEDED }
            val pendingNow = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().filter { !it.state.isFinished }
            assertEquals("must retain 1 appended NOW_NAME retry", 1, pendingNow.size)
            val retryId = pendingNow.single().id
            assertNotEquals(nowId1, retryId)
            awaitMainUntil { wm.getWorkInfoById(retryId).get()?.state == WorkInfo.State.ENQUEUED }

            api.checkInThrows = null
            driver.setInitialDelayMet(retryId)
            driver.setAllConstraintsMet(retryId)
            awaitMainUntil { wm.getWorkInfoById(retryId).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals("initial NOW 200 + START 503 + appended NOW retry 200", 3, api.checkInRequests.size)
        } finally {
            releaseNowWorker.countDown()
            shutdownPreserveWorkManager(context, workerExec, taskExec)
        }
    }

    @Test fun `overlapping RUNNING NOW_NAME HTTP 503 and START_NAME HTTP 503 send one recovery POST`() {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val nowFailed = CountDownLatch(1)
        val releaseNow = CountDownLatch(1)
        val holdFirstNow = AtomicBoolean(true)
        val workerExec = Executors.newFixedThreadPool(3)
        val taskExec = Executors.newSingleThreadExecutor()
        try {
            val wm = initPreserveWorkManager(context, workerExec, taskExec, object : WorkerFactory() {
                override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker {
                    val delegate = CheckInWorker(c, p, coordinator)
                    val isStartup = p.inputData.getBoolean(CheckInWorker.KEY_IS_STARTUP, false)
                    if (isStartup || !holdFirstNow.getAndSet(false)) return delegate
                    return object : CoroutineWorker(c, p) {
                        override suspend fun doWork(): Result {
                            val result = delegate.doWork()
                            nowFailed.countDown()
                            releaseNow.await(5, TimeUnit.SECONDS)
                            return result
                        }
                    }
                }
            })
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))

            CheckInWorker.scheduleNow(context)
            val nowId1 = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().single().id
            driver.setAllConstraintsMet(nowId1)
            awaitMainUntil { nowFailed.count == 0L }
            assertEquals(WorkInfo.State.RUNNING, wm.getWorkInfoById(nowId1).get()?.state)

            CheckInWorker.scheduleAfterStartupReconcile(context)
            val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals(2, api.checkInRequests.size)

            releaseNow.countDown()
            awaitMainUntil {
                val info = wm.getWorkInfoById(nowId1).get()
                info?.state == WorkInfo.State.ENQUEUED && info.runAttemptCount == 1
            }
            repeat(3) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(15) }
            val retryId = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get()
                .single { it.id != nowId1 && !it.state.isFinished }.id
            assertEquals(WorkInfo.State.BLOCKED, wm.getWorkInfoById(retryId).get()?.state)

            api.checkInThrows = null
            driver.setInitialDelayMet(nowId1)
            driver.setAllConstraintsMet(nowId1)
            awaitMainUntil { wm.getWorkInfoById(nowId1).get()?.state == WorkInfo.State.SUCCEEDED }
            awaitMainUntil { wm.getWorkInfoById(retryId).get()?.state == WorkInfo.State.ENQUEUED }
            driver.setInitialDelayMet(retryId)
            driver.setAllConstraintsMet(retryId)
            awaitMainUntil { wm.getWorkInfoById(retryId).get()?.state == WorkInfo.State.SUCCEEDED }

            assertEquals("2x 503 + strictly 1 recovery 200 POST", 3, api.checkInRequests.size)
            assertEquals(1L, HandledStartupWorkStore.currentCheckInSuccessSeq(context))
        } finally {
            releaseNow.countDown()
            shutdownPreserveWorkManager(context, workerExec, taskExec)
        }
    }

    private fun runEmptyNowQuerySchedulerRace(scheduleCompeting: () -> Unit) {
        val api = FakeMdmApi().apply { checkInThrows = IOException("HTTP 503") }
        val coordinator = buildEnrollmentCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L,
        )
        val afterEmptyQuery = CountDownLatch(1)
        val releaseHandoff = CountDownLatch(1)
        val workerExec = Executors.newFixedThreadPool(3)
        val taskExec = Executors.newSingleThreadExecutor()
        try {
            val wm = initPreserveWorkManager(context, workerExec, taskExec, object : WorkerFactory() {
                override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                    CheckInWorker(c, p, coordinator)
            })
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
            HandledStartupWorkStore.onAfterRetryHandoffQueryForTest = {
                afterEmptyQuery.countDown()
                releaseHandoff.await(5, TimeUnit.SECONDS)
            }

            CheckInWorker.scheduleAfterStartupReconcile(context)
            val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { afterEmptyQuery.count == 0L }

            scheduleCompeting()
            awaitMainUntil {
                wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished } == 1
            }
            val competing = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().single { !it.state.isFinished }
            assertEquals(WorkInfo.State.ENQUEUED, competing.state)

            releaseHandoff.countDown()
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }
            val pendingNow = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().filter { !it.state.isFinished }
            assertEquals("must coalesce to 1 ENQUEUED NOW_NAME worker", 1, pendingNow.size)
            assertEquals(WorkInfo.State.ENQUEUED, pendingNow.single().state)

            api.checkInThrows = null
            driver.setInitialDelayMet(pendingNow.single().id)
            driver.setAllConstraintsMet(pendingNow.single().id)
            awaitMainUntil { wm.getWorkInfoById(pendingNow.single().id).get()?.state == WorkInfo.State.SUCCEEDED }
            assertEquals("1x START 503 + strictly 1 recovery 200 POST", 2, api.checkInRequests.size)
        } finally {
            HandledStartupWorkStore.onAfterRetryHandoffQueryForTest = null
            releaseHandoff.countDown()
            shutdownPreserveWorkManager(context, workerExec, taskExec)
        }
    }

    @Test fun `scheduleNow racing empty NOW_NAME handoff query keeps one worker and one recovery POST`() =
        runEmptyNowQuerySchedulerRace { CheckInWorker.scheduleNow(context) }

    @Test fun `scheduleAfterCurrentOnce racing empty NOW_NAME handoff query keeps one worker and one recovery POST`() =
        runEmptyNowQuerySchedulerRace { CheckInWorker.scheduleAfterCurrentOnce(context) }

    @Test fun `post-200 EventLog flush IOException still marks START_NAME handled with zero retry`() {
        val api = FakeMdmApi()
        val storeMap = HashMap<String, String>()
        val eventLog = EventLog(
            object : EventLog.Store {
                override fun get(key: String): String? = storeMap[key]
                override fun put(vararg changes: Pair<String, String?>) {
                    for ((k, v) in changes) {
                        if (v == null) storeMap.remove(k) else storeMap[k] = v
                    }
                }
                override fun flush() {
                    if (api.checkInRequests.isNotEmpty()) throw IOException("simulated event flush failure")
                }
            },
        )
        eventLog.record(EventType.BOOT, "boot")
        val coordinator = buildScheduledCoordinator(
            api, FakeIdentity("srv-1", "sek-1"), CheckInScheduleStore.inMemory(), 1_000L, eventSink = eventLog,
        )
        val wm = initRealCheckInWorkManager(context, coordinator)
        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(context))
        val handledBefore = CheckInWorker.startupHandledSeq.get()
        val successBefore = HandledStartupWorkStore.currentCheckInSuccessSeq(context)

        CheckInWorker.scheduleAfterStartupReconcile(context)
        val startId = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get().single().id
        driver.setAllConstraintsMet(startId)
        awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }

        val handledOutput = wm.getWorkInfoById(startId).get()
            ?.outputData?.getBoolean(CheckInWorker.KEY_STARTUP_HANDLED, false)
        assertEquals(true, handledOutput)
        assertTrue(HandledStartupWorkStore.isHandled(context, startId))
        assertEquals(handledBefore + 1, CheckInWorker.startupHandledSeq.get())
        assertEquals(successBefore + 1, HandledStartupWorkStore.currentCheckInSuccessSeq(context))
        assertEquals(0, wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get().count { !it.state.isFinished })
        assertEquals("post-200 flush IOException must not duplicate POST", 1, api.checkInRequests.size)
    }
}
