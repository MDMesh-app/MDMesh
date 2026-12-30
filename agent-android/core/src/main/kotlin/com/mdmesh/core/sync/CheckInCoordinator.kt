package com.mdmesh.core.sync

import com.mdmesh.core.capability.CapabilitySource
import com.mdmesh.core.command.CommandDispatcher
import com.mdmesh.core.config.AppPermissionsSection
import com.mdmesh.core.di.IoDispatcher
import com.mdmesh.core.install.InstallIntegrityPolicy
import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.net.MdmApi
import com.mdmesh.core.schedule.ClosedWorkFollowUp
import com.mdmesh.core.schedule.ScheduleGate
import com.mdmesh.core.state.DeviceStateSource
import com.mdmesh.core.store.DeviceIdentity
import com.mdmesh.core.telemetry.EventLog
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.core.telemetry.TelemetrySource
import com.mdmesh.proto.AgentCheckInRequest
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.DeviceAction
import com.mdmesh.proto.EventType
import androidx.annotation.VisibleForTesting
import com.mdmesh.policy.factoryreset.FactoryResetWipeHold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One full check-in cycle — the source of truth of the sync loop:
 *
 *  1. ensure the device is enrolled (server-issued id);
 *  2. drain the next batch of pending command acks and of buffered events, and POST them with the fresh capabilities
 *     (results and events beyond one batch, or that the server did not take, wait for the next check-in);
 *  3. dispatch each returned (capability-gated) command;
 *  4. buffer the new results for delivery on the next cycle.
 *
 * [runOnce] is single-flight process-wide (singleton + mutex): the periodic worker, the one-shot
 * worker, the foreground service, the doze heartbeat and WebSocket wakes all race into it, and a
 * fresh device firing several concurrent enrolls burns its single-use token.
 *
 * Network/enroll failures bubble up so [CheckInWorker] applies WorkManager backoff; any
 * drained acks are restored to the buffer so they retry. Per-command failures never abort
 * the batch — they become `failed`/`unsupported`/`expired` results.
 */
@Singleton
@Suppress(
    "LongParameterList", // A DI root: each parameter is one injected collaborator of the sync loop.
    "TooManyFunctions", // Single-flight check-in loop with hand-off, schedule gate, and bounded closed follow-up.
)
class CheckInCoordinator @Inject constructor(
    private val api: MdmApi,
    private val enrollment: EnrollmentManager,
    private val identity: DeviceIdentity,
    private val capabilitySource: CapabilitySource,
    private val dispatcher: CommandDispatcher,
    private val pending: PendingResults,
    private val stateSource: DeviceStateSource,
    private val telemetrySource: TelemetrySource,
    private val eventSink: EventSink,
    private val installIntegrity: InstallIntegrityPolicy,
    private val hardwareIdSource: HardwareIdSource = HardwareIdSource { null },
    private val syncStatus: SyncStatus = SyncStatus(),
    /**
     * Where the cycle runs: never the caller's thread. The foreground service calls [runOnce] from its main-thread
     * scope, and the kiosk HOME shares that thread, so an APK hash, an apps.scan/apps.icons or a multi-MB result
     * batch there would freeze it (and risk an ANR).
     */
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /**
     * Each cycle first ends a wipe hold past its deadline. The heartbeat alarm checks in even in Doze, when the hold's
     * own check (WipeHoldExpiryWorker) may wait for a maintenance window; and the expiry's event goes out in this
     * check-in.
     */
    private val wipeHold: FactoryResetWipeHold = FactoryResetWipeHold(),
    /** The batch's app installs, each until it ends: the kiosk launcher waits for a pinned app that is among them. */
    private val pendingInstalls: PendingInstalls = PendingInstalls(),
    /** Connectivity schedule gate evaluated inside each cycle (after [wipeHold]). */
    private val scheduleGate: ScheduleGate = ScheduleGate.unscheduled(),
    /** Bounded follow-up trigger when pending results or urgent events remain while closed. */
    private val closedWorkFollowUp: ClosedWorkFollowUp = ClosedWorkFollowUp.NoOp,
) {

    @VisibleForTesting
    internal val mutex = Mutex()

    /** Events the next check-in may send. Only the cycle (under [mutex]) reads and writes it. */
    private var eventBatch = EventLog.OLD_SERVER_EVENTS

    /** Bounded count of closed-window follow-ups scheduled since the last open or drained cycle. */
    private var closedFollowUps = 0

    /** True when the most recent cycle under [mutex] was skipped solely because schedule state was `Loading`. */
    private var lastCycleSkippedWhileLoading = false

    // Hand-offs, all guarded by handOffLock. While a holder is open, a runOrHandOff() that finds the lock busy leaves
    // a request instead of waiting for the lock. Before the running cycle has sent its check-in, the request joins
    // that cycle ([current]); after, it waits for one more cycle ([handOff]). A request is served by a check-in made
    // after it that leaves nothing to report: if that cycle ran commands, it moves on to the next cycle, which
    // carries their results. Each request completes with whether it was served.
    private val handOffLock = Any()
    private var holderOpen = false
    private var currentSent = false
    private val current = mutableListOf<CompletableDeferred<Boolean>>()
    private val handOff = mutableListOf<CompletableDeferred<Boolean>>()

    suspend fun runOnce(
        onCheckInSucceeded: () -> Unit = { HandledStartupWorkStore.recordCheckInSuccess() },
        shouldRun: () -> Boolean = { true },
        onCompleted: () -> Unit = {},
    ): Unit = withContext(ioDispatcher) {
        mutex.withLock {
            if (!shouldRun()) return@withLock
            holderCycles(onCheckInSucceeded = onCheckInSucceeded)
            onCompleted()
        }
    }

    /** True when the connectivity schedule is still in [com.mdmesh.core.schedule.ScheduleLoadState.Loading]. */
    internal fun isScheduleLoading(): Boolean = scheduleGate.isLoading()

    /**
     * Startup worker entry point: runs a normal cycle, and if it was deferred solely because connectivity-schedule
     * startup reconciliation is still [com.mdmesh.core.schedule.ScheduleLoadState.Loading], waits up to
     * [loadingWaitMs] for reconciliation to finish. Re-checks `!scheduleGate.isLoading()` after timeout so a
     * reconciliation completing while the timeout continuation was queued still runs immediately.
     *
     * @return `true` when startup ran or legitimately skipped after loading finished, or `false` when it timed
     *   out while still `Loading` without performing a post-reconciliation check-in.
     */
    internal suspend fun runStartup(
        loadingWaitMs: Long = CheckInWorker.startupLoadingWaitMs,
        onCheckInSucceeded: () -> Unit = { HandledStartupWorkStore.recordCheckInSuccess() },
        onHandled: () -> Unit = {},
        onFailureAtSuccessSeq: (Long) -> Unit = {},
    ): Boolean {
        val onHttp200 = {
            onCheckInSucceeded()
            onHandled()
        }
        val deferredWhileLoading = withContext(ioDispatcher) {
            mutex.withLock {
                holderCyclesCapturingFailure(onHttp200, onFailureAtSuccessSeq)
                if (!lastCycleSkippedWhileLoading) onHandled()
                lastCycleSkippedWhileLoading
            }
        }
        return when {
            !deferredWhileLoading -> true
            scheduleGate.awaitLoaded(loadingWaitMs) || !scheduleGate.isLoading() -> {
                withContext(ioDispatcher) {
                    mutex.withLock {
                        holderCyclesCapturingFailure(onHttp200, onFailureAtSuccessSeq)
                        onHandled()
                    }
                }
                true
            }
            else -> false
        }
    }

    private suspend fun holderCyclesCapturingFailure(
        onCheckInSucceeded: () -> Unit,
        onFailureAtSuccessSeq: (Long) -> Unit,
    ) {
        runCatching {
            holderCycles(onCheckInSucceeded = onCheckInSucceeded)
        }.onFailure { t ->
            if (t !is CancellationException) {
                onFailureAtSuccessSeq(HandledStartupWorkStore.currentCheckInSuccessSeq())
            }
        }.getOrThrow()
    }

    /**
     * A check-in without queueing behind one already running. Idle: runs the cycle itself ([CheckInOutcome.RAN]).
     * Busy: hands the request to the running holder and waits until a check-in has been made for it
     * ([CheckInOutcome.SERVED]): the running cycle if it hadn't sent its request yet, else one trailing cycle after
     * it. [CheckInOutcome.NOT_SERVED] when that holder failed, was cancelled or hit its cap first.
     *
     * For the heartbeat: a long cycle (an install holds it for minutes) must not hold its broadcast, yet the
     * install's result should reach the server right after it, under the heartbeat's wakelock.
     */
    suspend fun runOrHandOff(): CheckInOutcome = withContext(ioDispatcher) {
        var outcome: CheckInOutcome? = null
        while (outcome == null) {
            if (mutex.tryLock()) {
                try {
                    holderCycles()
                } finally {
                    mutex.unlock()
                }
                outcome = CheckInOutcome.RAN
                continue
            }
            val request = synchronized(handOffLock) {
                if (!holderOpen) {
                    null
                } else {
                    CompletableDeferred<Boolean>().also { if (currentSent) handOff += it else current += it }
                }
            }
            if (request != null) {
                outcome = if (request.await()) CheckInOutcome.SERVED else CheckInOutcome.NOT_SERVED
            } else {
                // The holder is just opening or just letting go: nothing to hand off to yet, so look again shortly.
                delay(HAND_OFF_RETRY_MS)
            }
        }
        outcome
    }

    /**
     * Caller holds the lock. One cycle, then one trailing cycle per batch of hand-offs still waiting (requests that
     * arrived after a cycle sent, or joined one that then ran commands; several share one), at most
     * [MAX_TRAILING_CYCLES]. Requests past that, and those of a cycle that failed before sending or was cancelled,
     * are let go unserved; the next trigger covers them.
     */
    private suspend fun holderCycles(
        onCheckInSucceeded: () -> Unit = { HandledStartupWorkStore.recordCheckInSuccess() },
    ) {
        synchronized(handOffLock) {
            holderOpen = true
            currentSent = false
        }
        try {
            servedCycle(onCheckInSucceeded)
            var trailing = 0
            while (true) {
                val proceed = synchronized(handOffLock) {
                    when {
                        handOff.isEmpty() -> false
                        trailing >= MAX_TRAILING_CYCLES -> false // let go: the finally releases them unserved
                        else -> {
                            current += handOff // the next cycle serves them, and anyone who asks before it sends
                            handOff.clear()
                            currentSent = false
                            true
                        }
                    }.also { if (!it) holderOpen = false }
                }
                if (!proceed) break
                trailing++
                servedCycle(onCheckInSucceeded)
            }
        } finally {
            synchronized(handOffLock) {
                holderOpen = false
                (current + handOff).forEach { it.complete(false) }
                current.clear()
                handOff.clear()
            }
        }
        maybeScheduleClosedFollowUp()
    }

    private suspend fun maybeScheduleClosedFollowUp() {
        val deviceId = runCatching { identity.current() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        if (scheduleGate.isEffectiveOpenNow(deviceId) || !scheduleGate.hasUrgentBypass(pending, eventSink)) {
            closedFollowUps = 0
            return
        }
        if (closedFollowUps < MAX_CLOSED_FOLLOW_UPS) {
            closedFollowUps++
            runCatching { closedWorkFollowUp.schedule() }
        }
    }

    /**
     * One cycle, then its joined requests: served if it ran no commands; moved on to the next cycle if it did (that
     * one reports their results); on a failure, served only if the request had gone out.
     */
    private suspend fun servedCycle(onCheckInSucceeded: () -> Unit = {}) {
        var made = false
        var ranCommands = false
        try {
            ranCommands = recordedCycle(onCheckInSucceeded)
            made = true
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            made = synchronized(handOffLock) { currentSent }
            throw t
        } finally {
            synchronized(handOffLock) {
                if (made && ranCommands) {
                    handOff.addAll(0, current)
                } else {
                    current.forEach { it.complete(made) }
                }
                current.clear()
            }
        }
    }

    /** From here on this cycle's request is (being) sent: later hand-offs need a cycle of their own. */
    private fun sending() = synchronized(handOffLock) { currentSent = true }

    /** Returns whether the cycle ran commands. */
    private suspend fun recordedCycle(onCheckInSucceeded: () -> Unit = {}): Boolean {
        try {
            return cycle(onCheckInSucceeded)
        } catch (t: Throwable) {
            if (t !is CancellationException) {
                syncStatus.recordFailure(t)
                val id = runCatching { identity.current() }.getOrNull()?.takeIf { it.isNotBlank() }
                if (id != null) scheduleGate.recordCheckInFailureIfOverdue(id)
            }
            throw t
        }
    }

    companion object {
        /** Trailing cycles one holder runs for hand-offs before it lets go. */
        const val MAX_TRAILING_CYCLES = 3
        /** Maximum bounded follow-up cycles scheduled while closed for newly queued urgent work. */
        const val MAX_CLOSED_FOLLOW_UPS = 3
        private const val HAND_OFF_RETRY_MS = 10L
    }

    /**
     * Evaluates the connectivity schedule gate at cycle entry. Returns `false` when deliberately skipped
     * (after a race-free recheck of urgent bypass state); otherwise `true`.
     */
    private suspend fun checkInitialScheduleGate(): Boolean {
        lastCycleSkippedWhileLoading = false
        val loadingAtGate = scheduleGate.isLoading()
        return when (scheduleGate.checkInDecision(identity, syncStatus, pending, eventSink)) {
            is ScheduleGate.Decision.Allowed -> true
            ScheduleGate.Decision.Skipped -> {
                // Close the current cohort before re-checking persisted urgent state so an urgent write
                // racing this skip either proceeds here or joins `handOff` for a trailing cycle.
                sending()
                if (scheduleGate.hasUrgentBypass(pending, eventSink)) {
                    synchronized(handOffLock) { currentSent = false }
                    true
                } else {
                    lastCycleSkippedWhileLoading = loadingAtGate
                    false
                }
            }
        }
    }

    /**
     * Re-evaluates the schedule right before draining and HTTP submission (after slow telemetry/location
     * collectors finish). Returns the fresh single-snapshot evaluation to report on wire, or `null` if the
     * window closed mid-telemetry and no bypass applies.
     */
    private fun checkPreSubmitScheduleGate(
        deviceId: String,
        hasSecret: Boolean,
    ): com.mdmesh.core.schedule.ScheduleEvaluator.ScheduleEvaluation? = when (
        val decision = scheduleGate.preSubmitDecision(deviceId, hasSecret, syncStatus, pending, eventSink)
    ) {
        is ScheduleGate.Decision.Allowed -> decision.evaluation
        ScheduleGate.Decision.Skipped -> {
            sending()
            if (scheduleGate.hasUrgentBypass(pending, eventSink)) {
                synchronized(handOffLock) { currentSent = false }
                scheduleGate.evaluateNow(deviceId)
            } else {
                null
            }
        }
    }

    private fun checkPostDrainScheduleGate(
        context: ScheduleGate.PostDrainContext,
    ): com.mdmesh.core.schedule.ScheduleEvaluator.ScheduleEvaluation? = when (
        val decision = scheduleGate.postDrainDecision(context, syncStatus, pending, eventSink)
    ) {
        is ScheduleGate.Decision.Allowed -> decision.evaluation
        ScheduleGate.Decision.Skipped -> {
            sending()
            if (scheduleGate.hasUrgentBypass(pending, eventSink)) {
                synchronized(handOffLock) { currentSent = false }
                scheduleGate.evaluateNow(context.deviceId)
            } else {
                null
            }
        }
    }

    private data class PreparedCheckIn(
        val deviceId: String,
        val hasSecret: Boolean,
        val authorization: String,
        val capabilities: com.mdmesh.proto.Capabilities,
        val baseState: com.mdmesh.proto.AgentDeviceStateDto?,
        val telemetry: com.mdmesh.proto.TelemetrySnapshot?,
        val hardwareId: String?,
    )

    private suspend fun prepareCycle(): PreparedCheckIn? {
        if (!checkInitialScheduleGate()) return null
        val deviceId = enrollment.ensureEnrolled()
        // Complete ALL fallible preparation (credentials, capabilities, slow telemetry/location, state)
        // BEFORE draining pending results/events or sampling the final wire schedule pair.
        val secret = identity.secret()
        val hasSecret = !secret.isNullOrBlank()
        val authorization = "Bearer ${secret.orEmpty()}"
        val matrix = capabilitySource.matrix(deviceId)
        val telemetry = runCatching { telemetrySource.snapshot() }.getOrNull()
        val baseState = runCatching { stateSource.snapshot() }.getOrNull()
        val hardwareId = runCatching { hardwareIdSource.get() }.getOrNull()

        return checkPreSubmitScheduleGate(deviceId, hasSecret)?.let {
            PreparedCheckIn(deviceId, hasSecret, authorization, matrix.capabilities, baseState, telemetry, hardwareId)
        }
    }

    private suspend fun drainAndSendCheckIn(prepared: PreparedCheckIn): com.mdmesh.proto.AgentCheckInResponse? {
        val acks = pending.drain()
        var bufferedEvents: List<com.mdmesh.proto.TelemetryEventDto> = emptyList()
        var pendingRestored = false
        var eventsRestored = false
        fun restoreOnce() {
            if (!pendingRestored && acks.isNotEmpty()) {
                pendingRestored = true
                pending.restore(acks)
            }
            if (!eventsRestored && bufferedEvents.isNotEmpty()) {
                eventsRestored = true
                eventSink.restore(bufferedEvents)
            }
        }
        return try {
            bufferedEvents = eventSink.drain(eventBatch)
            val scheduleEval = checkPostDrainScheduleGate(
                ScheduleGate.PostDrainContext(
                    deviceId = prepared.deviceId,
                    hasSecret = prepared.hasSecret,
                    drainedAcks = acks,
                    drainedEvents = bufferedEvents,
                ),
            )
            if (scheduleEval == null) {
                restoreOnce()
                null
            } else {
                sendCheckIn(prepared, scheduleEval, acks, bufferedEvents)
            }
        } catch (t: Throwable) {
            restoreOnce()
            throw t
        }
    }

    private suspend fun sendCheckIn(
        prepared: PreparedCheckIn,
        scheduleEval: com.mdmesh.core.schedule.ScheduleEvaluator.ScheduleEvaluation,
        acks: List<com.mdmesh.proto.CommandResult>,
        bufferedEvents: List<com.mdmesh.proto.TelemetryEventDto>,
    ): com.mdmesh.proto.AgentCheckInResponse {
        val stateSnapshot = prepared.baseState?.copy(
            quietInSec = scheduleEval.quietInSec,
            quietForSec = scheduleEval.quietForSec,
        )
        sending()
        return unwrapCheckInResponse(
            api.checkIn(
                prepared.authorization,
                AgentCheckInRequest(
                    deviceId = prepared.deviceId,
                    capabilities = prepared.capabilities,
                    results = acks,
                    state = stateSnapshot,
                    telemetry = prepared.telemetry,
                    events = bufferedEvents,
                    hardwareId = prepared.hardwareId,
                ),
            ),
        )
    }

    private fun unwrapCheckInResponse(
        response: com.mdmesh.core.net.ResponseEnvelope<com.mdmesh.proto.AgentCheckInResponse>,
    ): com.mdmesh.proto.AgentCheckInResponse {
        val data = response.data
        if (!response.isOk || data == null) {
            throw CheckInException(response.message ?: "check-in rejected")
        }
        return data
    }

    private suspend fun cycle(onCheckInSucceeded: () -> Unit = {}): Boolean {
        wipeHold.expireIfDue()
        val prepared = prepareCycle()
        val data = prepared?.let { drainAndSendCheckIn(it) } ?: return false
        val deviceId = prepared.deviceId

        // Publish HTTP 200 success and settle drained results/events IMMEDIATELY upon receiving the HTTP
        // response inside NonCancellable, BEFORE any fallible post-response housekeeping (syncStatus,
        // safetyStore, installIntegrity, dispatch) so downstream exceptions or cancellation can never
        // leave PendingResults.inFlight out of sync or lose the handled/success publication.
        withContext(NonCancellable) {
            onCheckInSucceeded()
            pending.delivered(data.resultsAccepted)
            eventSink.delivered(data.eventsAccepted)
            // A server that says how many events it took (protocol 1.12) takes up to the whole buffer; one that
            // doesn't (an older one, or after a rollback) keeps only the first 100.
            eventBatch = if (data.eventsAccepted != null) EventLog.CAP else EventLog.OLD_SERVER_EVENTS
        }
        // The server answered: recorded now, not after the commands (an app.install can download for minutes).
        syncStatus.recordSuccess()
        scheduleGate.recordCheckInSuccess(deviceId)
        // Before this batch runs: its installs are judged by what this server guarantees.
        installIntegrity.update(data.installIntegrity)

        // Every app the batch installs is on its way until its own install ends; the kiosk waits on its splash for one.
        pendingInstalls.add(installPackages(data.commands))
        var waiting: CommandEnvelope? = null
        try {
            data.commands.forEachIndexed { i, command ->
                val result = dispatcher.dispatch(command)
                // Saved one by one: a later command can end the process (an agent self-update does), and the results
                // before it must still reach the server.
                pending.add(listOf(result))
                // Record each command outcome as a timeline event (flushed next cycle).
                eventSink.record(EventType.COMMAND_RESULT, "${result.commandId}:${result.status}")
                // Its install ended: installed, it opens; failed, the kiosk says it's missing, without waiting for the
                // rest of the batch. Unless a later install in the batch names it too.
                val later = installPackages(data.commands.subList(i + 1, data.commands.size)).toSet()
                pendingInstalls.remove(installPackages(listOf(command)) - later)
                if (command.type == DeviceAction.CONFIG_APPLY) {
                    waiting = command.takeIf { result.detail.orEmpty().contains(AppPermissionsSection.INSTALL_PENDING) }
                }
            }
            // Rules that waited for this batch's installs: only they are set again, after the whole batch, so what the
            // commands after the configuration changed stands. Their result goes out in place of the first, so the next
            // check-in reports the configuration applied rather than out of sync for the hour.
            waiting?.let { dispatcher.rerun(it) }?.let { pending.addNow(it) }
        } finally {
            pendingInstalls.remove(installPackages(data.commands))
        }
        return data.commands.isNotEmpty()
    }
}

/** What [CheckInCoordinator.runOrHandOff] did with a request. */
enum class CheckInOutcome {
    /** No check-in was running: it ran one itself. */
    RAN,
    /** It handed the request to the running cycle, which checked in for it. */
    SERVED,
    /** It handed the request over, but no check-in ran for it (that cycle failed, was cancelled or hit its cap). */
    NOT_SERVED,
}

/** The packages [commands]' `app.install`s name; one without a readable `packageName` is left out. */
internal fun installPackages(commands: List<CommandEnvelope>): List<String> = commands
    .filter { it.type == APP_INSTALL }
    .mapNotNull { (it.payload?.get("packageName") as? JsonPrimitive)?.contentOrNull }

private const val APP_INSTALL = "app.install"

/** A check-in was rejected by the server. Lets the worker retry with backoff. */
class CheckInException(message: String) : Exception(message)
