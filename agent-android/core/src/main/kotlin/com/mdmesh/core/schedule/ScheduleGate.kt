package com.mdmesh.core.schedule

import com.mdmesh.core.store.DeviceIdentity
import com.mdmesh.core.sync.PendingResults
import com.mdmesh.core.sync.SyncStatus
import com.mdmesh.core.telemetry.EventLog
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.policy.wifi.ScheduleSelfHealContext
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.TelemetryEventDto
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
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

    /** Inputs for the post-drain, pre-HTTP schedule gate check. */
    data class PostDrainContext(
        val deviceId: String,
        val hasSecret: Boolean,
        val drainedAcks: List<CommandResult> = emptyList(),
        val drainedEvents: List<TelemetryEventDto> = emptyList(),
    )

    private data class ContactInput(
        val deviceId: String?,
        val hasCredentials: Boolean,
        val hasDrainedUrgent: Boolean = false,
    )

    @Volatile private var lastSucceededOpeningAt: Instant? = null
    @Volatile private var lastSuccessElapsedMs: Long? = null

    /** True while initial durable schedule load / startup reconciliation has not finished yet. */
    fun isLoading(): Boolean = scheduleStore.state.value is ScheduleLoadState.Loading

    /**
     * Suspends until [scheduleStore] transitions out of [ScheduleLoadState.Loading], returning `true` once
     * loaded or `false` if [timeoutMs] elapses while still loading.
     */
    suspend fun awaitLoaded(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) {
            scheduleStore.state.first { it !is ScheduleLoadState.Loading }
            true
        } ?: false

    /** True when an active connectivity schedule is loaded. */
    fun isScheduled(): Boolean = scheduleStore.state.value is ScheduleLoadState.Scheduled

    /** Evaluates the current schedule at snapshot instant [now]. */
    fun evaluateNow(deviceId: String, now: Instant = clock()): ScheduleEvaluator.ScheduleEvaluation =
        when (val loadState = scheduleStore.state.value) {
            ScheduleLoadState.Loading -> LoadingEvaluation
            ScheduleLoadState.Unscheduled -> ScheduleEvaluator.ScheduleEvaluation.Unscheduled
            is ScheduleLoadState.Scheduled ->
                ScheduleEvaluator.evaluateOrUnscheduled(loadState.schedule, deviceId, now, zone)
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
            input = ContactInput(deviceId = deviceId, hasCredentials = deviceId != null && secret != null),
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
        input = ContactInput(deviceId = deviceId, hasCredentials = deviceId.isNotBlank() && hasSecret),
        syncStatus = syncStatus,
        pending = pending,
        eventSink = eventSink,
    )

    /**
     * Re-evaluates contact eligibility and samples a fresh `(quietInSec, quietForSec)` pair AFTER draining
     * pending results/events and IMMEDIATELY before HTTP submission, so a blocking drain crossing a close
     * boundary can never POST a stale open window pair.
     */
    fun postDrainDecision(
        context: PostDrainContext,
        syncStatus: SyncStatus,
        pending: PendingResults,
        eventSink: EventSink,
    ): Decision {
        val drainedUrgent = context.drainedAcks.isNotEmpty() ||
            context.drainedEvents.any { it.type in EventLog.URGENT_KIOSK_EVENT_TYPES }
        return evaluateDecision(
            input = ContactInput(
                deviceId = context.deviceId,
                hasCredentials = context.deviceId.isNotBlank() && context.hasSecret,
                hasDrainedUrgent = drainedUrgent,
            ),
            syncStatus = syncStatus,
            pending = pending,
            eventSink = eventSink,
        )
    }

    private fun evaluateDecision(
        input: ContactInput,
        syncStatus: SyncStatus,
        pending: PendingResults,
        eventSink: EventSink,
    ): Decision = when (val loadState = scheduleStore.state.value) {
        ScheduleLoadState.Unscheduled -> Decision.Allowed(ScheduleEvaluator.ScheduleEvaluation.Unscheduled)

        ScheduleLoadState.Loading -> {
            val bypass = hasOutsideWindowBypass(input, syncStatus, pending, eventSink)
            if (bypass) Decision.Allowed(LoadingEvaluation) else Decision.Skipped
        }

        is ScheduleLoadState.Scheduled -> {
            val eval = if (input.deviceId != null) {
                ScheduleEvaluator.evaluateOrUnscheduled(loadState.schedule, input.deviceId, clock(), zone)
            } else {
                ScheduleEvaluator.ScheduleEvaluation.Unscheduled
            }
            val allowed = eval.effectiveOpen ||
                hasOutsideWindowBypass(input, syncStatus, pending, eventSink)
            if (allowed) Decision.Allowed(eval) else Decision.Skipped
        }
    }

    private fun hasOutsideWindowBypass(
        input: ContactInput,
        syncStatus: SyncStatus,
        pending: PendingResults,
        eventSink: EventSink,
    ): Boolean = !input.hasCredentials ||
        syncStatus.lastSuccessAtMs == null ||
        input.hasDrainedUrgent ||
        hasUrgentBypass(pending, eventSink) ||
        (input.deviceId != null && safetyContact.isRetryDue(input.deviceId))

    /** Records an accepted server response before command dispatch. */
    fun recordCheckInSuccess(deviceId: String) {
        val eval = evaluateNow(deviceId)
        lastSucceededOpeningAt = if (eval.effectiveOpen) eval.currentOpening?.effectiveOpenAt else null
        lastSuccessElapsedMs = safetyContact.elapsedNowMs()
        safetyContact.recordSuccess(deviceId)
    }

    /** True when a check-in already succeeded during the opening that started at [openingAt]. */
    fun hasSatisfiedOpening(openingAt: Instant): Boolean = lastSucceededOpeningAt == openingAt

    /**
     * True when a delayed heartbeat arrives immediately after the boundary timer's opening check-in already
     * succeeded for the current opening and no urgent or overdue work requires another POST.
     */
    fun shouldSkipRedundantHeartbeat(
        deviceId: String?,
        pending: PendingResults,
        eventSink: EventSink,
    ): Boolean {
        val eligible = scheduleStore.state.value is ScheduleLoadState.Scheduled &&
            !deviceId.isNullOrBlank() &&
            !hasUrgentBypass(pending, eventSink) &&
            !safetyContact.isOverdue(deviceId)
        if (!eligible) return false
        val eval = evaluateNow(deviceId)
        val openingAt = eval.currentOpening?.effectiveOpenAt
        val succeededAt = lastSuccessElapsedMs
        val elapsedSince = if (succeededAt != null) safetyContact.elapsedNowMs() - succeededAt else -1L
        return eval.effectiveOpen &&
            openingAt != null &&
            lastSucceededOpeningAt == openingAt &&
            elapsedSince in 0L until OPENING_HEARTBEAT_COALESCE_MS
    }

    /**
     * Records a failed check-in attempt against safety retry backoff whenever the schedule is active or
     * still loading and the safety contact is currently overdue — whether the attempt failed in a closed,
     * open, or loading state.
     */
    fun recordCheckInFailureIfOverdue(deviceId: String) {
        if (scheduleStore.state.value !is ScheduleLoadState.Unscheduled && safetyContact.isOverdue(deviceId)) {
            safetyContact.recordFailure()
        }
    }

    /**
     * Builds the schedule context for `WifiRadioPolicy.selfHeal`, or `null` when confirmed unscheduled.
     *
     * Uses tri-state `safetyOverdue`:
     * - `null` while [ScheduleLoadState.Loading] or when device identity is still unloaded (preserve any
     *   persisted `safetyOverdueSinceMs` untouched without starting or erasing recovery progress);
     * - `true` when confirmed overdue (or confirmed unenrolled with loaded identity);
     * - `false` when confirmed healthy (clears any stale `safetyOverdueSinceMs`).
     */
    fun selfHealContext(
        deviceId: String?,
        identityLoaded: Boolean = !deviceId.isNullOrBlank(),
    ): ScheduleSelfHealContext? = when (val loadState = scheduleStore.state.value) {
        ScheduleLoadState.Loading -> ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = null,
            acceptedContactSeq = null,
        )
        ScheduleLoadState.Unscheduled -> null
        is ScheduleLoadState.Scheduled -> {
            val eval = ScheduleEvaluator.evaluateOrUnscheduled(loadState.schedule, deviceId.orEmpty(), clock(), zone)
            val overdue: Boolean?
            val contactSeq: Long?
            when {
                !deviceId.isNullOrBlank() -> {
                    overdue = safetyContact.isOverdue(deviceId)
                    contactSeq = safetyContact.contactSeq()
                }
                identityLoaded -> {
                    overdue = true
                    contactSeq = safetyContact.contactSeq()
                }
                else -> {
                    overdue = null
                    contactSeq = null
                }
            }
            ScheduleSelfHealContext(
                effectiveOpen = eval.effectiveOpen,
                currentEffectiveOpenAtMs = eval.currentOpening?.effectiveOpenAt?.toEpochMilli(),
                safetyOverdue = overdue,
                acceptedContactSeq = contactSeq,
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
            val eval = ScheduleEvaluator.evaluateOrUnscheduled(loadState.schedule, deviceId.orEmpty(), now, zone)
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
            val eval = ScheduleEvaluator.evaluateOrUnscheduled(loadState.schedule, deviceId.orEmpty(), now, zone)
            val boundaryDelayMs = eval.nextBoundaryAt
                ?.let { Duration.between(now, it).toMillis().coerceAtLeast(MIN_DELAY_MS) }
            val safetyDelayMs = if (deviceId.isNullOrBlank()) null else safetyContact.nextAlarmDelayMs(deviceId)
            boundaryDelayMs to safetyDelayMs
        }
    }

    companion object {
        private const val MIN_DELAY_MS: Long = 1_000L
        private const val DEFAULT_IMAGE_DEFER_MS: Long = 10L * 60L * 1000L
        internal const val OPENING_HEARTBEAT_COALESCE_MS: Long = 2L * 60L * 1000L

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
