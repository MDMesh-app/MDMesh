package com.mdmesh.core.sync

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.mdmesh.core.config.ConfigApplier
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.kiosk.KioskResult
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Makes the kiosk guard match the device ([KioskApplier.reconcileGuard]) after lock task was entered or left, whatever
 * entered or left it (the kiosk launcher at boot, a relock, an exit whose disarm had to wait for lock task to end).
 * Off the receiver, under the applier's lock; WorkManager keeps it across a process death. A failure is logged and
 * not retried here: a retry with backoff would hold back the run queued after it (a later lock-task change), so the
 * guard could stay on for minutes after a kiosk ends. Boot, an agent update, `config.apply` and every lock-task change
 * run it again.
 *
 * Scheduled after a kiosk entry too: a switch from one kiosk to another keeps lock task on, so it isn't a change.
 *
 * Each run then claims the kiosk's HOME once lock task is on ([KioskApplier.homeOnceLocked]), and sets the
 * configuration's app access rules again ([ConfigApplier.recheckAppAccess]), since the kiosk's apps stay available.
 * Queued with a delay under its own name, the same worker is instead the net ([KioskApplier.homeNet]) for a kiosk whose
 * launcher never locks.
 */
@HiltWorker
class KioskGuardWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val kiosk: KioskApplier,
    private val applier: ConfigApplier,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val r = kiosk.reconcileGuard()
        if (r is KioskResult.Failed) runCatching { Log.w(TAG, "kiosk guard not settled: ${r.reason}") }
        val delay = inputData.getLong(NET_DELAY, 0L)
        if (delay == 0L) {
            kiosk.homeOnceLocked()
            recheckAppAccess()
            return Result.success()
        }
        // Fails closed at the second usable run in a row (the first shows the kiosk again); off or locked: later.
        val usable = applicationContext.getSystemService(PowerManager::class.java).isInteractive &&
            !applicationContext.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (kiosk.homeNet(usable, failClosed = usable && inputData.getBoolean(NET_USABLE, false))) {
            val next = if (usable) NET_FIRST_MS else (delay * 2).coerceAtMost(NET_MAX_MS)
            queueNet(applicationContext, next, again = true, usable = usable)
        }
        return Result.success()
    }

    /**
     * A kiosk was entered or left, or the process started: an app of the kiosk is shown, and hidden or suspended again
     * when the kiosk ends (the configuration's app access rules). A failure is logged, never retried here, as for the
     * guard.
     */
    private suspend fun recheckAppAccess() {
        try {
            applier.recheckAppAccess()
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.w(TAG, "app access not rechecked", e)
        }
    }

    companion object {
        private const val TAG = "KioskGuardWorker"
        const val NAME = "kiosk-guard"
        const val NET_NAME = "kiosk-home-net"
        internal const val NET_DELAY = "delayMs"
        internal const val NET_USABLE = "usableBefore"
        const val NET_FIRST_MS = 30_000L
        const val NET_MAX_MS = 15 * 60_000L

        /**
         * After a lock-task change. Appended to a run in progress, never replacing it: that one may have read the
         * device before this change, so another run follows it.
         */
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<KioskGuardWorker>().build(),
            )
        }

        /**
         * The net, [delayMs] from now, replacing one queued before, or after this one when it runs [again] (replaced,
         * the running one would be cancelled), told whether this run found the screen [usable]. Returns once the queue
         * is durable.
         */
        suspend fun queueNet(context: Context, delayMs: Long = NET_FIRST_MS, again: Boolean = false,
            usable: Boolean = false) {
            val run = OneTimeWorkRequestBuilder<KioskGuardWorker>().setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(NET_DELAY to delayMs, NET_USABLE to usable)).build()
            val policy = if (again) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
            WorkManager.getInstance(context).enqueueUniqueWork(NET_NAME, policy, run).await()
        }
    }
}
