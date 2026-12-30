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
@Suppress("TooManyFunctions") // Single shared schedule-enforcement gate across coordinator, kiosk, Wi-Fi, and alarms.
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
        ) : Decision

        data object Skipped : Decision
    }

    /** True while initial durable schedule load / startup reconciliation has not finished yet. */
    fun isLoading(): Boolean = scheduleStore.state.value is ScheduleLoadState.Loading

    /** Evaluates the current schedule at snapshot instant [now]. */
    fun evaluateNow(deviceId: String, now: Instant = clock()): ScheduleEvaluator.ScheduleEvaluation =
        when (val loadState = scheduleStore.state.value) {
            ScheduleLoadState.Loading -> LoadingEvaluation
            ScheduleLoadState.Unscheduled -> ScheduleEvaluator.ScheduleEvaluation.Unscheduled
            is ScheduleLoadState.Scheduled -> ScheduleEvaluator.evaluate(loadState.schedule, deviceId, now, zone())
        }

    /** True when the device is currently inside an effective open window (or confirmed unscheduled). */
    fun isEffectiveOpenNow(deviceId: String): Boolean = evaluateNow(deviceId).effectiveOpen

    /** True when persisted pending results or urgent kiosk events justify a closed-window HTTP bypass. */
    fun hasUrgentBypass(pending: PendingResults, eventSink: EventSink): Boolean =
        pending.hasPending() || eventSink.hasUrgentKioskEvent()

    /**
     * Evaluates whether a check-in cycle may start right now.
     *
     * Outside-window HTTP bypasses (all reading persisted state):
     * 1. Unenrolled / missing credentials, or credentials present before first successful check-in.
     * 2. Persisted pending command results ([PendingResults.hasPending]).
     * 3. Persisted urgent kiosk events ([EventSink.hasUrgentKioskEvent]).
     * 4. Wall-clock-immune safety contact eligible after retry backoff ([SafetyContactTracker.isRetryDue]).
     *
     * While [ScheduleLoadState.Loading], non-urgent/unreconciled schedule-gated contact is held until
     * startup reconciliation completes (only the four bypasses above are permitted).
     */
    suspend fun checkInDecision(
        identity: DeviceIdentity,
        syncStatus: SyncStatus,
        pending: PendingResults,
        eventSink: EventSink,
    ): Decision {
        val deviceId = identity.current()?.takeIf { it.isNotBlank() }
        val secret = identity.secret()?.takeIf { it.isNotBlank() }
        return evaluateDecision(
            deviceId = deviceId,
            hasCredentials = deviceId != null && secret != null,
            syncStatus = syncStatus,
            pending = pending,
            eventSink = eventSink,
        )
    }

    /**
     * Re-evaluates contact eligibility and samples a single-snapshot `(quietInSec, quietForSec)` pair
     * immediately before draining pending work and submitting HTTP (after slow telemetry/location finishes).
     */
    fun preSubmitDecision(
        deviceId: String,
        hasSecret: Boolean,
        syncStatus: SyncStatus,
        pending: PendingResults,
        eventSink: EventSink,
    ): Decision = evaluateDecision(
        deviceId = deviceId,
        hasCredentials = deviceId.isNotBlank() && hasSecret,
        syncStatus = syncStatus,
        pending = pending,
        eventSink = eventSink,
    )

    private fun evaluateDecision(
        deviceId: String?,
        hasCredentials: Boolean,
        syncStatus: SyncStatus,
        pending: PendingResults,
        eventSink: EventSink,
    ): Decision = when (val loadState = scheduleStore.state.value) {
        ScheduleLoadState.Unscheduled -> Decision.Allowed(ScheduleEvaluator.ScheduleEvaluation.Unscheduled)

        ScheduleLoadState.Loading -> {
            val bypass = hasOutsideWindowBypass(deviceId, hasCredentials, syncStatus, pending, eventSink)
            if (bypass) Decision.Allowed(LoadingEvaluation) else Decision.Skipped
        }

        is ScheduleLoadState.Scheduled -> {
            val eval = if (deviceId != null) {
                ScheduleEvaluator.evaluate(loadState.schedule, deviceId, clock(), zone())
            } else {
                ScheduleEvaluator.ScheduleEvaluation.Unscheduled
            }
            val allowed = eval.effectiveOpen ||
                hasOutsideWindowBypass(deviceId, hasCredentials, syncStatus, pending, eventSink)
            if (allowed) Decision.Allowed(eval) else Decision.Skipped
        }
    }

    private fun hasOutsideWindowBypass(
        deviceId: String?,
        hasCredentials: Boolean,
        syncStatus: SyncStatus,
        pending: PendingResults,
        eventSink: EventSink,
    ): Boolean = !hasCredentials ||
        syncStatus.lastSuccessAtMs == null ||
        hasUrgentBypass(pending, eventSink) ||
        (deviceId != null && safetyContact.isRetryDue(deviceId))

    /** Records an accepted server response before command dispatch. */
    fun recordCheckInSuccess(deviceId: String) {
        safetyContact.recordSuccess(deviceId)
    }

    /**
     * Records a failed check-in attempt against safety retry backoff whenever a schedule is active and
     * the safety contact is currently overdue — whether the attempt failed in a closed OR open window.
     */
    fun recordCheckInFailureIfOverdue(deviceId: String) {
        if (scheduleStore.state.value is ScheduleLoadState.Scheduled && safetyContact.isOverdue(deviceId)) {
            safetyContact.recordFailure()
        }
    }

    /**
     * Builds the schedule context for `WifiRadioPolicy.selfHeal`, or `null` when confirmed unscheduled.
     *
     * Distinguishes unloaded/cold-cache identity ([identityLoaded] == false) from a genuinely unenrolled
     * device ([identityLoaded] == true with blank/null [deviceId]) so cold start never fabricates a
     * spurious overdue safety timer overnight.
     */
    fun selfHealContext(
        deviceId: String?,
        identityLoaded: Boolean = !deviceId.isNullOrBlank(),
    ): ScheduleSelfHealContext? = when (val loadState = scheduleStore.state.value) {
        ScheduleLoadState.Loading -> ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = false,
        )
        ScheduleLoadState.Unscheduled -> null
        is ScheduleLoadState.Scheduled -> {
            val eval = ScheduleEvaluator.evaluate(loadState.schedule, deviceId.orEmpty(), clock(), zone())
            val overdue = if (deviceId.isNullOrBlank()) identityLoaded else safetyContact.isOverdue(deviceId)
            ScheduleSelfHealContext(
                effectiveOpen = eval.effectiveOpen,
                currentEffectiveOpenAtMs = eval.currentOpening?.effectiveOpenAt?.toEpochMilli(),
                safetyOverdue = overdue,
            )
        }
    }

    /**
     * Returns the defer delay (ms) until the next effective opening when a remote kiosk background
     * image fetch must be deferred because the schedule is currently closed (or still loading), or `null` when allowed.
     */
    fun closedImageDeferMs(deviceId: String?): Long? = when (val loadState = scheduleStore.state.value) {
        ScheduleLoadState.Loading -> DEFAULT_IMAGE_DEFER_MS
        ScheduleLoadState.Unscheduled -> null
        is ScheduleLoadState.Scheduled -> {
            val now = clock()
            val eval = ScheduleEvaluator.evaluate(loadState.schedule, deviceId.orEmpty(), now, zone())
            if (eval.effectiveOpen) {
                null
            } else {
                eval.nextBoundaryAt
                    ?.let { Duration.between(now, it).toMillis().coerceAtLeast(MIN_DELAY_MS) }
                    ?: DEFAULT_IMAGE_DEFER_MS
            }
        }
    }

    /**
     * Computes `(nextBoundaryDelayMs, nextSafetyDelayMs)` for `WakeKeepAlive` alarm arming.
     * Returns `(null, null)` when unscheduled or still loading.
     */
    fun nextWakeAlarmDelays(deviceId: String?): Pair<Long?, Long?> = when (val loadState = scheduleStore.state.value) {
        ScheduleLoadState.Loading, ScheduleLoadState.Unscheduled -> null to null
        is ScheduleLoadState.Scheduled -> {
            val now = clock()
            val eval = ScheduleEvaluator.evaluate(loadState.schedule, deviceId.orEmpty(), now, zone())
            val boundaryDelayMs = eval.nextBoundaryAt
                ?.let { Duration.between(now, it).toMillis().coerceAtLeast(MIN_DELAY_MS) }
            val safetyDelayMs = if (deviceId.isNullOrBlank()) null else safetyContact.nextAlarmDelayMs(deviceId)
            boundaryDelayMs to safetyDelayMs
        }
    }

    companion object {
        private const val MIN_DELAY_MS: Long = 1_000L
        private const val DEFAULT_IMAGE_DEFER_MS: Long = 10L * 60L * 1000L

        private val LoadingEvaluation = ScheduleEvaluator.ScheduleEvaluation(
            effectiveOpen = false,
            currentOpening = null,
            nextOpening = null,
            nextBoundaryAt = null,
            quietInSec = null,
            quietForSec = null,
        )

        /** Default always-open gate for tests that do not exercise connectivity schedules. */
        fun unscheduled(): ScheduleGate = ScheduleGate(
            scheduleStore = CheckInScheduleStore.inMemory(),
            safetyContact = SafetyContactTracker.inMemory(),
        )
    }
}
