package com.mdmesh.core.schedule

import com.mdmesh.core.store.DeviceIdentity
import com.mdmesh.core.sync.PendingResults
import com.mdmesh.core.sync.SyncStatus
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.policy.wifi.ScheduleSelfHealContext
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * Bounded follow-up scheduler invoked when pending results or urgent kiosk events remain while closed.
 */
fun interface ClosedWorkFollowUp {
    fun schedule()

    companion object {
        val NoOp: ClosedWorkFollowUp = ClosedWorkFollowUp {}
    }
}

/**
 * Single schedule-enforcement gate shared by `CheckInCoordinator`, `KioskBackgroundImageStore`,
 * `KeepAliveReceiver` (Wi-Fi self-heal), and `WakeKeepAlive`.
 */
class ScheduleGate(
    private val scheduleStore: CheckInScheduleStore,
    private val safetyContact: SafetyContactTracker,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {

    /** Per-cycle decision for `CheckInCoordinator`. */
    sealed interface Decision {
        data class Allowed(
            val evaluation: ScheduleEvaluator.ScheduleEvaluation,
            val isSafetyAttempt: Boolean,
        ) : Decision

        data object Skipped : Decision
    }

    /** Evaluates the current schedule at snapshot instant [now]. */
    fun evaluateNow(deviceId: String, now: Instant = clock()): ScheduleEvaluator.ScheduleEvaluation =
        ScheduleEvaluator.evaluate(scheduleStore.currentScheduleOrNull(), deviceId, now, zone())

    /** True when the device is currently inside an effective open window (or unscheduled). */
    fun isEffectiveOpenNow(deviceId: String): Boolean = evaluateNow(deviceId).effectiveOpen

    /** True when persisted pending results or urgent kiosk events justify a closed-window HTTP bypass. */
    fun hasUrgentBypass(pending: PendingResults, eventSink: EventSink): Boolean =
        pending.hasPending() || eventSink.hasUrgentKioskEvent()

    /**
     * Evaluates whether a check-in cycle may contact the server right now.
     *
     * Outside-window HTTP bypasses (all reading persisted state):
     * 1. Unenrolled / missing credentials, or credentials present before first successful check-in.
     * 2. Persisted pending command results ([PendingResults.hasPending]).
     * 3. Persisted urgent kiosk events ([EventSink.hasUrgentKioskEvent]).
     * 4. Wall-clock-immune safety contact ([SafetyContactTracker.isDue]).
     */
    suspend fun checkInDecision(
        identity: DeviceIdentity,
        syncStatus: SyncStatus,
        pending: PendingResults,
        eventSink: EventSink,
    ): Decision {
        val schedule = scheduleStore.currentScheduleOrNull()
            ?: return Decision.Allowed(ScheduleEvaluator.ScheduleEvaluation.Unscheduled, isSafetyAttempt = false)

        val deviceId = identity.current()?.takeIf { it.isNotBlank() }
        val secret = identity.secret()?.takeIf { it.isNotBlank() }
        return when {
            deviceId == null || secret == null || syncStatus.lastSuccessAtMs == null -> {
                val eval = if (deviceId != null) {
                    ScheduleEvaluator.evaluate(schedule, deviceId, clock(), zone())
                } else {
                    ScheduleEvaluator.ScheduleEvaluation.Unscheduled
                }
                Decision.Allowed(eval, isSafetyAttempt = false)
            }
            else -> {
                val eval = ScheduleEvaluator.evaluate(schedule, deviceId, clock(), zone())
                val safetyDue = !eval.effectiveOpen && safetyContact.isDue(deviceId)
                if (eval.effectiveOpen || hasUrgentBypass(pending, eventSink) || safetyDue) {
                    Decision.Allowed(eval, isSafetyAttempt = safetyDue)
                } else {
                    Decision.Skipped
                }
            }
        }
    }

    /** Records an accepted server response before command dispatch. */
    fun recordCheckInSuccess(deviceId: String) {
        safetyContact.recordSuccess(deviceId)
    }

    /** Records a failed closed-window safety attempt so bounded retry backoff applies. */
    fun recordSafetyFailure() {
        safetyContact.recordFailure()
    }

    /** Builds the schedule context for `WifiRadioPolicy.selfHeal`, or `null` when unscheduled. */
    fun selfHealContext(deviceId: String?): ScheduleSelfHealContext? {
        val schedule = scheduleStore.currentScheduleOrNull() ?: return null
        val eval = ScheduleEvaluator.evaluate(schedule, deviceId.orEmpty(), clock(), zone())
        val overdue = if (deviceId.isNullOrBlank()) true else safetyContact.isDue(deviceId)
        return ScheduleSelfHealContext(
            effectiveOpen = eval.effectiveOpen,
            currentEffectiveOpenAtMs = eval.currentOpening?.effectiveOpenAt?.toEpochMilli(),
            safetyOverdue = overdue,
        )
    }

    /**
     * Returns the defer delay (ms) until the next effective opening when a remote kiosk background
     * image fetch must be deferred because the schedule is currently closed, or `null` when allowed.
     */
    fun closedImageDeferMs(deviceId: String?): Long? {
        val schedule = scheduleStore.currentScheduleOrNull() ?: return null
        val now = clock()
        val eval = ScheduleEvaluator.evaluate(schedule, deviceId.orEmpty(), now, zone())
        return if (eval.effectiveOpen) {
            null
        } else {
            eval.nextBoundaryAt
                ?.let { Duration.between(now, it).toMillis().coerceAtLeast(MIN_DELAY_MS) }
                ?: DEFAULT_IMAGE_DEFER_MS
        }
    }

    /**
     * Computes `(nextBoundaryDelayMs, nextSafetyDelayMs)` for `WakeKeepAlive` alarm arming.
     * Returns `(null, null)` when unscheduled.
     */
    fun nextWakeAlarmDelays(deviceId: String?): Pair<Long?, Long?> {
        val schedule = scheduleStore.currentScheduleOrNull() ?: return null to null
        val now = clock()
        val eval = ScheduleEvaluator.evaluate(schedule, deviceId.orEmpty(), now, zone())
        val boundaryDelayMs = eval.nextBoundaryAt
            ?.let { Duration.between(now, it).toMillis().coerceAtLeast(MIN_DELAY_MS) }
        val safetyDelayMs = if (deviceId.isNullOrBlank()) null else safetyContact.nextAlarmDelayMs(deviceId)
        return boundaryDelayMs to safetyDelayMs
    }

    companion object {
        private const val MIN_DELAY_MS: Long = 1_000L
        private const val DEFAULT_IMAGE_DEFER_MS: Long = 10L * 60L * 1000L

        /** Default always-open gate for tests that do not exercise connectivity schedules. */
        fun unscheduled(): ScheduleGate = ScheduleGate(
            scheduleStore = CheckInScheduleStore.inMemory(),
            safetyContact = SafetyContactTracker.inMemory(),
        )
    }
}
