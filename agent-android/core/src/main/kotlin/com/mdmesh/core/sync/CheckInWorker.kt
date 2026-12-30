package com.mdmesh.core.sync

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.common.util.concurrent.ListenableFuture
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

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

    override suspend fun doWork(): Result =
        if (!inputData.getBoolean(KEY_IS_STARTUP, false)) {
            runRegularWork()
        } else {
            StartupWorkLocks.withLock(id) {
                runCatching {
                    runStartupWork()
                }.fold(
                    onSuccess = { it },
                    onFailure = { t -> handleFailure(t, isStartup = true) },
                )
            }
        }

    private suspend fun runRegularWork(): Result {
        val retryAfterSuccessSeq = inputData.getLong(KEY_RETRY_AFTER_SUCCESS_SEQ, NO_RETRY_SUCCESS_SEQ)
        val superseded = retryAfterSuccessSeq != NO_RETRY_SUCCESS_SEQ &&
            HandledStartupWorkStore.currentCheckInSuccessSeq(applicationContext) > retryAfterSuccessSeq
        return if (superseded) {
            Result.success()
        } else {
            runCatching {
                coordinator.runOnce { HandledStartupWorkStore.recordCheckInSuccess(applicationContext) }
                Result.success()
            }.fold(
                onSuccess = { it },
                onFailure = { t -> handleFailure(t, isStartup = false) },
            )
        }
    }

    private suspend fun runStartupWork(): Result {
        if (inputData.getBoolean(KEY_STARTUP_HANDLED, false) ||
            HandledStartupWorkStore.isHandled(applicationContext, id)
        ) {
            return Result.success(workDataOf(KEY_STARTUP_HANDLED to true))
        }
        timedOutLoadingWithoutCheckIn.set(false)
        var markedHandled = false
        val markHandledOnce = {
            if (!markedHandled) {
                markedHandled = true
                HandledStartupWorkStore.markHandled(applicationContext, id)
            }
        }
        val onCheckInSucceeded = {
            HandledStartupWorkStore.recordCheckInSuccess(applicationContext)
            Unit
        }
        var handled = false
        var done = false
        while (!done) {
            val seenSeq = startupReconcileSeq.get()
            val completed = coordinator.runStartup(
                loadingWaitMs = startupLoadingWaitMs,
                onCheckInSucceeded = onCheckInSucceeded,
                onHandled = markHandledOnce,
            )
            if (completed) {
                markHandledOnce()
                handled = true
                done = true
            } else {
                // Timed out while Loading: Dekker handoff with scheduleAfterStartupReconcile().
                timedOutLoadingWithoutCheckIn.set(true)
                val reconciled = startupReconcileSeq.get() != seenSeq || !coordinator.isScheduleLoading()
                done = !reconciled || !timedOutLoadingWithoutCheckIn.compareAndSet(true, false)
            }
        }
        return Result.success(workDataOf(KEY_STARTUP_HANDLED to handled))
    }

    private suspend fun handleFailure(t: Throwable, isStartup: Boolean): Result {
        if (t is CancellationException) throw t
        if (isStartup && HandledStartupWorkStore.isHandled(applicationContext, id)) {
            Log.w(TAG, "post-check-in startup housekeeping failed after HTTP 200", t)
            return Result.success(workDataOf(KEY_STARTUP_HANDLED to true))
        }
        Log.w(TAG, "check-in failed", t)
        // Terminal server rejections (burned/expired token, enrollment off) can never succeed
        // by retrying — fail so WorkManager doesn't hammer the enroll endpoint. Everything else
        // (IO/timeout/5xx, and "no enrollment code" — the token may be persisted
        // milliseconds later by the compliance activity) retries with exponential backoff.
        return when {
            isTerminalEnrollmentRejection(t) -> {
                if (isStartup) HandledStartupWorkStore.markHandled(applicationContext, id)
                Result.failure()
            }
            isStartup -> {
                // Never let START_NAME enter WorkManager retry backoff on normal transient failures:
                // durably hand off retry to NOW_NAME (KEEP unless NOW_NAME is RUNNING, 30s delay) BEFORE
                // marking this startup work ID handled. Run both inside NonCancellable so
                // STOP_REASON_CONSTRAINT_CONNECTIVITY cannot abort awaiting the submitted NOW_NAME insert
                // or skip marking handled once durable.
                val seqAtFailure = HandledStartupWorkStore.currentCheckInSuccessSeq(applicationContext)
                val handedOff = withContext(NonCancellable) {
                    val ok = runCatching {
                        WorkManagerQueue(applicationContext)
                            .enqueueRetryHandoff(STARTUP_RETRY_HANDOFF_DELAY_SECONDS, seqAtFailure)
                    }.onFailure { err ->
                        Log.w(TAG, "startup retry hand-off failed", err)
                    }.isSuccess
                    if (ok) HandledStartupWorkStore.markHandled(applicationContext, id)
                    ok
                }
                if (handedOff) Result.success(workDataOf(KEY_STARTUP_HANDLED to true)) else Result.retry()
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
        internal const val KEY_IS_STARTUP = "mdm_is_startup"
        internal const val KEY_STARTUP_HANDLED = "mdm_startup_handled"
        internal const val KEY_RETRY_AFTER_SUCCESS_SEQ = "mdm_retry_after_success_seq"
        internal const val NO_RETRY_SUCCESS_SEQ = -1L
        internal const val STARTUP_RETRY_HANDOFF_DELAY_SECONDS = 30L
        internal const val STARTUP_LOADING_WAIT_MS = 5_000L
        private const val INTERVAL_MINUTES = 15L

        @Volatile
        internal var startupLoadingWaitMs: Long = STARTUP_LOADING_WAIT_MS

        internal val startupReconcileSeq = AtomicLong(0L)
        internal val startupHandledSeq = AtomicLong(0L)
        internal val checkInSuccessSeq = AtomicLong(0L)
        val currentStartupHandledSeq: Long get() = startupHandledSeq.get()
        internal val timedOutLoadingWithoutCheckIn = AtomicBoolean(false)
        @Volatile
        internal var lastHandledStartupWorkId: UUID? = null
        internal val startupQueueLock = Any()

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
            fun enqueueStartup(
                policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP,
                handledBeforeReconcile: Long? = null,
            )
            suspend fun enqueueRetryHandoff(
                delaySeconds: Long,
                retryAfterSuccessSeq: Long = NO_RETRY_SUCCESS_SEQ,
            )
            fun cancel(name: String)
        }

        private class WorkManagerQueue(context: Context) : CheckInQueue {
            private val appContext = context.applicationContext ?: context
            private val workManager = WorkManager.getInstance(appContext)

            override fun enqueue(name: String, policy: ExistingWorkPolicy) {
                workManager.enqueueUniqueWork(name, policy, immediateRequest())
            }

            override fun enqueueStartup(policy: ExistingWorkPolicy, handledBeforeReconcile: Long?) {
                synchronized(startupQueueLock) {
                    val effectivePolicy = resolveStartupPolicy(policy, handledBeforeReconcile) ?: return
                    workManager.enqueueUniqueWork(
                        START_NAME,
                        effectivePolicy,
                        immediateRequest(isStartup = true),
                    )
                }
            }

            private fun resolveStartupPolicy(
                policy: ExistingWorkPolicy,
                handledBeforeReconcile: Long?,
            ): ExistingWorkPolicy? {
                val infos = runCatching { workManager.getWorkInfosForUniqueWork(START_NAME).get() }.getOrNull()
                val handledDuringReconcile =
                    handledBeforeReconcile != null && startupHandledSeq.get() != handledBeforeReconcile
                return when {
                    handledDuringReconcile -> null
                    infos == null -> policy
                    else -> resolveFromInfos(infos, policy)
                }
            }

            private fun resolveFromInfos(infos: List<WorkInfo>, policy: ExistingWorkPolicy): ExistingWorkPolicy? {
                val hasHandledWork = infos.any {
                    (it.state == WorkInfo.State.SUCCEEDED && it.outputData.getBoolean(KEY_STARTUP_HANDLED, false)) ||
                        HandledStartupWorkStore.isHandled(appContext, it.id)
                }
                val hasUnfinished = infos.any { !it.state.isFinished }
                return when {
                    hasHandledWork && hasUnfinished -> ExistingWorkPolicy.REPLACE
                    policy == ExistingWorkPolicy.KEEP && hasUnfinished -> null
                    policy != ExistingWorkPolicy.APPEND_OR_REPLACE -> policy
                    infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED } -> null
                    infos.none { it.state == WorkInfo.State.RUNNING } -> ExistingWorkPolicy.KEEP
                    else -> ExistingWorkPolicy.APPEND_OR_REPLACE
                }
            }

            override suspend fun enqueueRetryHandoff(delaySeconds: Long, retryAfterSuccessSeq: Long) {
                val infos = workManager.getWorkInfosForUniqueWork(NOW_NAME).awaitResult()
                HandledStartupWorkStore.onAfterRetryHandoffQueryForTest?.invoke()
                val hasQueuedFollowUp = infos.any {
                    it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
                }
                if (hasQueuedFollowUp) return
                val policy = if (infos.any { it.state == WorkInfo.State.RUNNING }) {
                    ExistingWorkPolicy.APPEND_OR_REPLACE
                } else {
                    ExistingWorkPolicy.KEEP
                }
                workManager.enqueueUniqueWork(
                    NOW_NAME,
                    policy,
                    immediateRequest(
                        initialDelaySeconds = delaySeconds,
                        retryAfterSuccessSeq = retryAfterSuccessSeq,
                    ),
                ).result.awaitResult()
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
            scheduleOnProcessStart(WorkManagerQueue(context))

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
        fun scheduleAfterStartupReconcile(
            context: Context,
            handledBeforeReconcile: Long? = null,
        ) = scheduleAfterStartupReconcile(
            WorkManagerQueue(context),
            handledBeforeReconcile,
        )

        internal fun scheduleAfterStartupReconcile(
            queue: CheckInQueue,
            handledBeforeReconcile: Long? = null,
        ) {
            startupReconcileSeq.incrementAndGet()
            if (handledBeforeReconcile != null && startupHandledSeq.get() != handledBeforeReconcile) {
                timedOutLoadingWithoutCheckIn.set(false)
                return
            }
            val policy = if (timedOutLoadingWithoutCheckIn.getAndSet(false)) {
                ExistingWorkPolicy.APPEND_OR_REPLACE
            } else {
                ExistingWorkPolicy.KEEP
            }
            queue.enqueueStartup(policy, handledBeforeReconcile)
        }

        /** Run a single check-in as soon as the network allows — used right after
         *  enrollment/provisioning AND after a self-update, so a device that updated itself
         *  re-checks-in in well under a minute rather than waiting on the 15-min floor, even when
         *  starting the foreground service from a background receiver is blocked on Android 12+.
         *  A plain one-time job (no expedited) keeps it safe on minSdk 24 — WorkManager runs it
         *  promptly once the network constraint is met. */
        fun scheduleNow(context: Context) = scheduleNow(WorkManagerQueue(context))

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
            initialDelaySeconds: Long = 0L,
            retryAfterSuccessSeq: Long = NO_RETRY_SUCCESS_SEQ,
        ): androidx.work.OneTimeWorkRequest {
            val builder = OneTimeWorkRequestBuilder<CheckInWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
            if (isStartup || retryAfterSuccessSeq != NO_RETRY_SUCCESS_SEQ) {
                val data = Data.Builder()
                if (isStartup) data.putBoolean(KEY_IS_STARTUP, true)
                if (retryAfterSuccessSeq != NO_RETRY_SUCCESS_SEQ) {
                    data.putLong(KEY_RETRY_AFTER_SUCCESS_SEQ, retryAfterSuccessSeq)
                }
                builder.setInputData(data.build())
            }
            if (isStartup) builder.addTag(START_NAME)
            if (initialDelaySeconds > 0L) {
                builder.setInitialDelay(initialDelaySeconds, TimeUnit.SECONDS)
            }
            return builder.build()
        }
    }
}

/**
 * Durable record of the last `START_NAME` work [UUID] that already handled startup (HTTP 200, 5xx hand-off,
 * closed-window skip, or terminal enrollment rejection). Prevents WorkManager's connectivity-stop reset back
 * to `ENQUEUED` from re-sending a duplicate POST on reconnect, while letting a fresh boot replace the dead
 * handled work ID cleanly.
 */
internal object HandledStartupWorkStore {
    internal const val PREFS_NAME = "mdm_checkin_startup_prefs"
    private const val KEY_LAST_HANDLED_ID = "last_handled_startup_work_id"
    private const val KEY_CHECK_IN_SUCCESS_SEQ = "check_in_success_seq"
    private val successSeqLock = Any()

    @Volatile
    internal var onBeforePersistForTest: (() -> Unit)? = null

    @Volatile
    internal var onAfterRetryHandoffQueryForTest: (() -> Unit)? = null

    fun markHandled(context: Context, workId: UUID) {
        synchronized(CheckInWorker.startupQueueLock) {
            CheckInWorker.startupHandledSeq.incrementAndGet()
            CheckInWorker.lastHandledStartupWorkId = workId
        }
        persistHandled(context, workId)
    }

    private fun persistHandled(context: Context, workId: UUID) {
        onBeforePersistForTest?.invoke()
        runCatching {
            (context.applicationContext ?: context)
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_HANDLED_ID, workId.toString())
                .commit()
        }
    }

    fun isHandled(context: Context, workId: UUID): Boolean =
        CheckInWorker.lastHandledStartupWorkId == workId ||
            runCatching {
                (context.applicationContext ?: context)
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_LAST_HANDLED_ID, null) == workId.toString()
            }.getOrDefault(false)

    fun currentCheckInSuccessSeq(context: Context): Long {
        val inMemory = CheckInWorker.checkInSuccessSeq.get()
        val persisted = runCatching {
            (context.applicationContext ?: context)
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_CHECK_IN_SUCCESS_SEQ, 0L)
        }.getOrDefault(0L)
        return maxOf(inMemory, persisted)
    }

    fun recordCheckInSuccess(context: Context? = null): Long {
        val next = synchronized(successSeqLock) {
            val base = if (context != null) currentCheckInSuccessSeq(context) else CheckInWorker.checkInSuccessSeq.get()
            val updated = base + 1L
            CheckInWorker.checkInSuccessSeq.set(updated)
            updated
        }
        if (context != null) {
            runCatching {
                (context.applicationContext ?: context)
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_CHECK_IN_SUCCESS_SEQ, maxOf(next, CheckInWorker.checkInSuccessSeq.get()))
                    .commit()
            }
        }
        return next
    }

    fun clearForTest(context: Context) {
        onBeforePersistForTest = null
        onAfterRetryHandoffQueryForTest = null
        CheckInWorker.lastHandledStartupWorkId = null
        CheckInWorker.checkInSuccessSeq.set(0L)
        runCatching {
            (context.applicationContext ?: context)
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        }
    }
}

/**
 * Ref-counted per-UUID suspending [Mutex] serializing concurrent executions of the same `START_NAME`
 * work ID (for example, when `STOP_REASON_CONSTRAINT_CONNECTIVITY` resets a work ID to `ENQUEUED` and
 * rapid reconnect starts execution #2 while execution #1 is still finishing its `NonCancellable` retry
 * handoff and handled-ID publication).
 */
internal object StartupWorkLocks {
    private class Entry(val mutex: Mutex = Mutex(), var refs: Int = 0)

    private val guard = Any()
    private val entries = HashMap<UUID, Entry>()

    suspend fun <T> withLock(workId: UUID, block: suspend () -> T): T {
        val entry = synchronized(guard) {
            entries.getOrPut(workId) { Entry() }.also { it.refs++ }
        }
        return try {
            entry.mutex.withLock { block() }
        } finally {
            synchronized(guard) {
                entry.refs--
                if (entry.refs == 0 && entries[workId] === entry) {
                    entries.remove(workId)
                }
            }
        }
    }

    internal fun activeCountForTest(): Int = synchronized(guard) { entries.size }
}

private suspend fun <T> ListenableFuture<T>.awaitResult(): T {
    if (isDone) {
        return try {
            get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }
    return suspendCoroutine { cont ->
        addListener(
            {
                try {
                    cont.resume(get())
                } catch (e: ExecutionException) {
                    cont.resumeWithException(e.cause ?: e)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    cont.resumeWithException(e)
                } catch (e: CancellationException) {
                    cont.resumeWithException(e)
                }
            },
            { it.run() },
        )
    }
}
