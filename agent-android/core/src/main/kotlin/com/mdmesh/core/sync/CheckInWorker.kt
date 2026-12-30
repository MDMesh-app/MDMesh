package com.mdmesh.core.sync

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/**
 * Periodic check-in driven by WorkManager so it survives reboots/process death and
 * gets battery-friendly backoff for free. Hilt-injected via [HiltWorker] so it can
 * reach [CheckInCoordinator] and the whole capability graph.
 */
@HiltWorker
class CheckInWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val coordinator: CheckInCoordinator,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = runCatching {
        coordinator.runOnce()
    }.fold(
        onSuccess = { Result.success() },
        onFailure = { t ->
            Log.w(TAG, "check-in failed", t)
            // Terminal server rejections (burned/expired token, enrollment off) can never succeed
            // by retrying — fail so WorkManager doesn't hammer the enroll endpoint. Everything else
            // (IO/timeout/5xx, and "no enrollment code" — the token may be persisted
            // milliseconds later by the compliance activity) retries with exponential backoff.
            if (isTerminalEnrollmentRejection(t)) Result.failure() else Result.retry()
        },
    )

    private fun isTerminalEnrollmentRejection(t: Throwable): Boolean {
        if (t !is EnrollmentException) return false
        val message = t.message ?: return false
        return TERMINAL_ENROLL_MARKERS.any { message.contains(it) }
    }

    companion object {
        private const val TAG = "CheckInWorker"
        private const val UNIQUE_NAME = "mdm-checkin"
        internal const val NOW_NAME = "$UNIQUE_NAME-now"
        private const val LEGACY_START_NAME = "$UNIQUE_NAME-start"
        private const val INTERVAL_MINUTES = 15L

        /** Server envelope messages (passed through [EnrollmentException]) that mean "never retry". */
        private val TERMINAL_ENROLL_MARKERS =
            listOf("token.used", "token.invalid", "token.expired", "enrollment.disabled")

        /** Enqueue the periodic check-in. Idempotent (KEEP existing schedule). */
        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<CheckInWorker>(
                INTERVAL_MINUTES, TimeUnit.MINUTES,
            )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        /** Unique one-shot check-ins by name: a seam over WorkManager, so the policies can be tested. */
        internal interface CheckInQueue {
            fun enqueue(name: String, policy: ExistingWorkPolicy)
            fun cancel(name: String)
            fun isRunning(name: String): Boolean = false
        }

        private class WorkManagerQueue(private val workManager: WorkManager) : CheckInQueue {
            override fun enqueue(name: String, policy: ExistingWorkPolicy) {
                workManager.enqueueUniqueWork(name, policy, immediateRequest())
            }

            override fun cancel(name: String) {
                workManager.cancelUniqueWork(name)
            }

            override fun isRunning(name: String): Boolean =
                workManager.getWorkInfosForUniqueWork(name).get().any { it.state == WorkInfo.State.RUNNING }
        }

        /**
         * A prompt check-in for a process that just started (after an install, a reboot, or a kill), from
         * `Application.onCreate` only. It uses the same unique work as [scheduleNow], so the boot, self-update and
         * provisioning calls that follow collapse into it (one check-in, not two).
         *
         * REPLACE, not KEEP: a one-shot a dead process left can be waiting out a long retry backoff (hours, after an
         * outage), and KEEP would make the new process wait on it. Replacing can't cancel a running check-in (an
         * enroll): WorkManager enqueues on its serial task executor, and in a new process `Application.onCreate` runs
         * before any job is started on that same executor, so nothing of this name is running yet. The app has one
         * process. That reasoning holds only here: never call this from anywhere but `Application.onCreate`.
         */
        fun scheduleOnProcessStart(context: Context) =
            scheduleOnProcessStart(WorkManagerQueue(WorkManager.getInstance(context)))

        internal fun scheduleOnProcessStart(queue: CheckInQueue) {
            // Work an earlier build of this branch enqueued under its own name (never released): drop it.
            queue.cancel(LEGACY_START_NAME)
            queue.enqueue(NOW_NAME, ExistingWorkPolicy.REPLACE)
        }

        /**
         * Prompt startup check-in queued asynchronously after connectivity-schedule reconciliation finishes.
         * Leaves any already-[WorkInfo.State.RUNNING] check-in/enrollment worker untouched so an active
         * POST is never cancelled mid-flight, while replacing absent, terminal, or retry-backoff work
         * ([ExistingWorkPolicy.REPLACE]) so startup contact runs promptly without waiting out stale backoff.
         */
        fun scheduleAfterStartupReconcile(context: Context) =
            scheduleAfterStartupReconcile(WorkManagerQueue(WorkManager.getInstance(context)))

        internal fun scheduleAfterStartupReconcile(queue: CheckInQueue) {
            queue.cancel(LEGACY_START_NAME)
            if (!queue.isRunning(NOW_NAME)) {
                queue.enqueue(NOW_NAME, ExistingWorkPolicy.REPLACE)
            }
        }

        /** Run a single check-in as soon as the network allows — used right after
         *  enrollment/provisioning AND after a self-update, so a device that updated itself
         *  re-checks-in in well under a minute rather than waiting on the 15-min floor, even when
         *  starting the foreground service from a background receiver is blocked on Android 12+.
         *  A plain one-time job (no expedited) keeps it safe on minSdk 24 — WorkManager runs it
         *  promptly once the network constraint is met. */
        fun scheduleNow(context: Context) = scheduleNow(WorkManagerQueue(WorkManager.getInstance(context)))

        internal fun scheduleNow(queue: CheckInQueue) {
            // KEEP, not REPLACE: replacing cancels an in-flight run, which can kill an enroll
            // AFTER the single-use token was POSTed but before credentials were persisted.
            queue.enqueue(NOW_NAME, ExistingWorkPolicy.KEEP)
        }

        /**
         * Queue a check-in after any current immediate run finishes. This is for state changes
         * that occur while a check-in can already be sending its earlier snapshot: [scheduleNow]
         * would drop this update. It never cancels a running check-in (that could interrupt
         * enrollment); it only replaces a chain that already failed or was cancelled.
         */
        fun scheduleAfterCurrent(context: Context) {
            val request = immediateRequest()

            WorkManager.getInstance(context).enqueueUniqueWork(
                "$UNIQUE_NAME-now",
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request,
            )
        }

        /**
         * [scheduleAfterCurrent], unless a check-in that hasn't started yet is queued already: that one reports this
         * change too. For changes the system makes, which can come in bursts (lock task entered or left): one
         * check-in, not one each. Reads WorkManager's database: never on the main thread.
         */
        @Synchronized
        fun scheduleAfterCurrentOnce(context: Context) {
            val waiting = WorkManager.getInstance(context).getWorkInfosForUniqueWork(NOW_NAME).get()
                .any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
            if (!waiting) scheduleAfterCurrent(context)
        }

        /** A one-time check-in that waits for a network; shared by [scheduleNow] and [scheduleAfterCurrent]. */
        private fun immediateRequest() = OneTimeWorkRequestBuilder<CheckInWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .build()
    }
}
