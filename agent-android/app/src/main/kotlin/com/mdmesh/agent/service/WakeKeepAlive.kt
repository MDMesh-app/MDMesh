package com.mdmesh.agent.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import com.mdmesh.core.di.AgentScope
import com.mdmesh.core.schedule.ScheduleGate
import com.mdmesh.core.store.DeviceIdStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Doze-proof reconcile heartbeat. WorkManager's periodic floor gets deferred in deep Doze, and a
 * parked device's WebSocket can be suspended — so we also schedule an [AlarmManager] alarm with
 * `setAndAllowWhileIdle`, which fires during Doze maintenance windows (throttled to ~once / 9 min)
 * WITHOUT needing the exact-alarm permission. Each firing triggers a check-in (see
 * [KeepAliveReceiver]) and reschedules the next one.
 */
object WakeKeepAlive {

    private const val REQUEST_CODE = 0x57414B45 // "WAKE"
    private val INTERVAL_MS = TimeUnit.MINUTES.toMillis(10)
    private const val MIN_DELAY_MS = 1_000L
    private val resolvingIdentity = AtomicBoolean(false)

    /** Counts [schedule] calls: one that took long must not replace the alarm of a later one. */
    private val latest = AtomicLong()

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ScheduleAlarmDeps {
        fun scheduleGate(): ScheduleGate
        fun deviceIdStore(): DeviceIdStore
        @AgentScope fun scope(): CoroutineScope
    }

    /** Schedule the next heartbeat. Idempotent (FLAG_UPDATE_CURRENT replaces any pending alarm). */
    fun schedule(context: Context) {
        val deps = runCatching {
            EntryPointAccessors.fromApplication(context.applicationContext, ScheduleAlarmDeps::class.java)
        }.getOrNull()
        schedule(context, deps)
    }

    @VisibleForTesting
    internal fun schedule(context: Context, deps: ScheduleAlarmDeps?) {
        // First, whatever is still loading or fails below: a device with no alarm set never wakes to recover. The
        // schedule's own times replace it as soon as they are known.
        val call = latest.incrementAndGet()
        armAlarm(context, call, boundaryDelayMs = null, safetyDelayMs = null)
        val deferred = deps != null && (deps.scheduleGate().isLoading() || deferForColdIdentity(context, deps))
        if (deferred) return
        val (boundaryDelayMs, safetyDelayMs) = runCatching {
            deps?.scheduleGate()?.nextWakeAlarmDelays(deps.deviceIdStore().cachedId)
        }.getOrNull() ?: return
        armAlarm(context, call, boundaryDelayMs, safetyDelayMs)
    }

    /**
     * When a schedule is active and [DeviceIdStore] has not loaded the persisted device ID yet, resolve
     * identity off the main thread and re-arm with the real device ID's jitter instead of arming with `""`. Until
     * then, or if it can't be read, the plain alarm stands.
     */
    private fun deferForColdIdentity(context: Context, deps: ScheduleAlarmDeps): Boolean {
        if (!deps.scheduleGate().isScheduled() || deps.deviceIdStore().isLoaded) return false
        if (resolvingIdentity.compareAndSet(false, true)) {
            val appContext = context.applicationContext
            deps.scope().launch(Dispatchers.IO) {
                runCatching { deps.deviceIdStore().current() }.onSuccess { schedule(appContext, deps) }
            }.invokeOnCompletion { resolvingIdentity.set(false) } // also when cancelled before it started
        }
        return true
    }

    /** Sets the alarm, unless a [schedule] call later than [call] has set its own. */
    @Synchronized
    private fun armAlarm(context: Context, call: Long, boundaryDelayMs: Long?, safetyDelayMs: Long?) {
        if (call != latest.get()) return
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(context)
        // Inexact and allowed while idle: fires in Doze maintenance windows without the exact-alarm permission.
        arm(
            now = SystemClock.elapsedRealtime(),
            nextBoundaryDelayMs = boundaryDelayMs,
            nextSafetyDelayMs = safetyDelayMs,
        ) { type, triggerAt -> am.setAndAllowWhileIdle(type, triggerAt, pi) }
    }

    /**
     * Picks the clock, trigger time and Doze allowance for the next heartbeat; [set] schedules it. The elapsed clock,
     * not wall time: a device that boots with a wrong clock which NTP then moves back would otherwise wait out the
     * correction. [now] is `elapsedRealtime()`. An alarm an older agent set on the wall clock uses the same
     * PendingIntent, so the first schedule here replaces it.
     *
     * Arms for `min(10 min, nextBoundaryDelayMs, nextSafetyDelayMs)` so schedule boundaries and safety deadlines are
     * reached promptly while keeping the 10-minute Doze upkeep floor.
     */
    @VisibleForTesting
    internal fun arm(
        now: Long,
        nextBoundaryDelayMs: Long? = null,
        nextSafetyDelayMs: Long? = null,
        set: (type: Int, triggerAt: Long) -> Unit,
    ) {
        set(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + nextDelayMs(nextBoundaryDelayMs, nextSafetyDelayMs))
    }

    @VisibleForTesting
    internal fun nextDelayMs(nextBoundaryDelayMs: Long?, nextSafetyDelayMs: Long?): Long {
        val candidates = listOfNotNull(
            INTERVAL_MS,
            nextBoundaryDelayMs?.coerceAtLeast(MIN_DELAY_MS),
            nextSafetyDelayMs?.coerceAtLeast(MIN_DELAY_MS),
        )
        return candidates.min().coerceIn(MIN_DELAY_MS, INTERVAL_MS)
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, KeepAliveReceiver::class.java)
        // Alarm broadcast carries no result extras, so IMMUTABLE is correct here.
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or PendingIntent.FLAG_IMMUTABLE
        }
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags)
    }
}
