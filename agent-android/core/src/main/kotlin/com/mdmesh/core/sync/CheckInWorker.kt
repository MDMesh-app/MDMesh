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
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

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

    override suspend fun doWork(): Result {
        val isStartup = inputData.getBoolean(KEY_IS_STARTUP, false)
        return runCatching {
            if (isStartup) {
                runStartupWork()
            } else {
                coordinator.runOnce()
                Result.success()
            }
        }.fold(
            onSuccess = { it },
            onFailure = { t -> handleFailure(t, isStartup) },
        )
    }

    private suspend fun runStartupWork(): Result {
        val workName = inputData.getString(KEY_STARTUP_WORK_NAME) ?: START_NAME
        timedOutStartupWorkName.compareAndSet(workName, null)
        while (true) {
            val seenSeq = startupReconcileSeq.get()
            if (coordinator.runStartup(startupLoadingWaitMs)) return Result.success()
            // Timed out while Loading: Dekker handoff with scheduleAfterStartupReconcile().
            timedOutStartupWorkName.set(workName)
            val reconciled = startupReconcileSeq.get() != seenSeq || !coordinator.isScheduleLoading()
            if (!reconciled || !timedOutStartupWorkName.compareAndSet(workName, null)) {
                return Result.success()
            }
        }
    }

    private fun handleFailure(t: Throwable, isStartup: Boolean): Result {
        if (t is CancellationException) throw t
        Log.w(TAG, "check-in failed", t)
        // Terminal server rejections (burned/expired token, enrollment off) can never succeed
        // by retrying — fail so WorkManager doesn't hammer the enroll endpoint. Everything else
        // (IO/timeout/5xx, and "no enrollment code" — the token may be persisted
        // milliseconds later by the compliance activity) retries with exponential backoff.
        return when {
            isTerminalEnrollmentRejection(t) -> Result.failure()
            isStartup -> {
                // Never let START_NAME enter WorkManager retry backoff: hand off retry to NOW_NAME with KEEP
                // (short delay so we don't fire an immediate duplicate or disturb an active/backed-off NOW_NAME)
                // and complete START_NAME cleanly so future startups run immediately with 0ms delay.
                runCatching {
                    WorkManagerQueue(WorkManager.getInstance(applicationContext))
                        .enqueueRetryHandoff(STARTUP_RETRY_HANDOFF_DELAY_SECONDS)
                }.onFailure { err -> Log.w(TAG, "startup retry hand-off failed", err) }
                Result.success()
            }
            else -> Result.retry()
        }
    }

    private fun isTerminalEnrollmentRejection(t: Throwable): Boolean {
        if (t !is EnrollmentException) return false
        val message = t.message ?: return false
        return TERMINAL_ENROLL_MARKERS.any { message.contains(it) }
    }

    companion object {
        private const val TAG = "CheckInWorker"
        private const val UNIQUE_NAME = "mdm-checkin"
        internal const val NOW_NAME = "$UNIQUE_NAME-now"
        internal const val START_NAME = "$UNIQUE_NAME-start"
        internal const val START_RECOVERY_NAME = "$UNIQUE_NAME-start-recovery"
        internal const val KEY_IS_STARTUP = "mdm_is_startup"
        internal const val KEY_STARTUP_WORK_NAME = "mdm_startup_work_name"
        internal const val STARTUP_RETRY_HANDOFF_DELAY_SECONDS = 30L
        internal const val STARTUP_LOADING_WAIT_MS = 5_000L
        private const val INTERVAL_MINUTES = 15L

        @Volatile
        internal var startupLoadingWaitMs: Long = STARTUP_LOADING_WAIT_MS

        internal val startupReconcileSeq = AtomicLong(0L)
        internal val timedOutStartupWorkName = AtomicReference<String?>(null)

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
            fun enqueueStartup(name: String = START_NAME)
            fun enqueueRetryHandoff(delaySeconds: Long)
            fun cancel(name: String)
        }

        private class WorkManagerQueue(private val workManager: WorkManager) : CheckInQueue {
            override fun enqueue(name: String, policy: ExistingWorkPolicy) {
                workManager.enqueueUniqueWork(name, policy, immediateRequest())
            }

            override fun enqueueStartup(name: String) {
                workManager.enqueueUniqueWork(
                    name,
                    ExistingWorkPolicy.KEEP,
                    immediateRequest(isStartup = true, startupWorkName = name),
                )
            }

            override fun enqueueRetryHandoff(delaySeconds: Long) {
                workManager.enqueueUniqueWork(
                    NOW_NAME,
                    ExistingWorkPolicy.KEEP,
                    immediateRequest(initialDelaySeconds = delaySeconds),
                )
            }

            override fun cancel(name: String) {
                workManager.cancelUniqueWork(name)
            }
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
            queue.cancel(START_NAME)
            queue.enqueue(NOW_NAME, ExistingWorkPolicy.REPLACE)
        }

        /**
         * Prompt startup check-in queued asynchronously after connectivity-schedule reconciliation finishes.
         * Uses unique [START_NAME] with [ExistingWorkPolicy.KEEP] (`KEY_IS_STARTUP = true`) and never lets
         * [START_NAME] enter `Result.retry()` backoff (transient failures hand off to [NOW_NAME] via `KEEP`
         * and finish [START_NAME] cleanly):
         * - repeated offline restarts coalesce to 1 pending [START_NAME] worker (never unbounded accumulation),
         * - active/starting [NOW_NAME] or [START_NAME] enrollment workers are never cancelled,
         * - 2-hour retry backoff on [NOW_NAME] never delays prompt startup contact, and
         * - outage retries coalesce on [NOW_NAME] while subsequent startups execute with 0ms delay.
         */
        fun scheduleAfterStartupReconcile(context: Context) =
            scheduleAfterStartupReconcile(WorkManagerQueue(WorkManager.getInstance(context)))

        internal fun scheduleAfterStartupReconcile(queue: CheckInQueue) {
            startupReconcileSeq.incrementAndGet()
            val timedOutName = timedOutStartupWorkName.getAndSet(null)
            val target = if (timedOutName == START_NAME) START_RECOVERY_NAME else START_NAME
            queue.enqueueStartup(target)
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

        /** One-time check-in waiting for a network; shared by [scheduleNow], startup, and [scheduleAfterCurrent]. */
        private fun immediateRequest(
            isStartup: Boolean = false,
            startupWorkName: String = START_NAME,
            initialDelaySeconds: Long = 0L,
        ) = OneTimeWorkRequestBuilder<CheckInWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .apply {
                if (isStartup) {
                    setInputData(workDataOf(KEY_IS_STARTUP to true, KEY_STARTUP_WORK_NAME to startupWorkName))
                    addTag(START_NAME)
                }
                if (initialDelaySeconds > 0L) {
                    setInitialDelay(initialDelaySeconds, TimeUnit.SECONDS)
                }
            }
            .build()
    }
}
