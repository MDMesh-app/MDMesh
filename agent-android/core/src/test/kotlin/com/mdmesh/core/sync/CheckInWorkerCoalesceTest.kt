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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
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
        val retryReq = OneTimeWorkRequestBuilder<CheckInWorker>()
            .setBackoffCriteria(BackoffPolicy.LINEAR, 2, TimeUnit.HOURS)
            .build()
        wm.enqueueUniqueWork(CheckInWorker.NOW_NAME, ExistingWorkPolicy.REPLACE, retryReq).result.get()

        // First run on mdm-checkin-now returns Result.retry() -> ENQUEUED with ~2-hour backoff remaining.
        val before = wm.getWorkInfoById(retryReq.id).get()!!
        assertEquals(WorkInfo.State.ENQUEUED, before.state)
        assertTrue(
            "expected >1h retry backoff before startup reconcile, got ${before.nextScheduleTimeMillis}",
            before.nextScheduleTimeMillis - System.currentTimeMillis() > TimeUnit.HOURS.toMillis(1),
        )

        // Post-reconciliation startup enqueues dedicated mdm-checkin-start so startup contact runs promptly
        // without waiting on mdm-checkin-now's 2-hour backoff.
        CheckInWorker.scheduleAfterStartupReconcile(context)

        val startWork = wm.getWorkInfosForUniqueWork(CheckInWorker.START_NAME).get()
            .single { it.state == WorkInfo.State.ENQUEUED }
        assertNotEquals(retryReq.id, startWork.id)
        assertEquals(0, startWork.runAttemptCount)
        assertTrue(
            "startup work must not carry 2-hour backoff",
            startWork.nextScheduleTimeMillis - System.currentTimeMillis() <= TimeUnit.SECONDS.toMillis(5),
        )

        // Once network constraint is met, mdm-checkin-start executes immediately despite mdm-checkin-now backoff!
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
            pool.shutdownNow()
        }
    }
}
