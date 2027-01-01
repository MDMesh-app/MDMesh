package com.mdmesh.core.schedule

import com.mdmesh.core.command.CommandDispatcher
import com.mdmesh.core.command.CommandHandler
import com.mdmesh.core.command.CommandResults
import com.mdmesh.core.install.InstallIntegrityPolicy
import com.mdmesh.core.net.ResponseEnvelope
import com.mdmesh.core.state.DeviceStateSource
import com.mdmesh.core.store.DeviceIdentity
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.sync.CheckInCoordinator
import com.mdmesh.core.sync.CheckInOutcome
import com.mdmesh.core.sync.EnrollmentManager
import com.mdmesh.core.sync.FakeCapabilitySource
import com.mdmesh.core.sync.FakeIdentity
import com.mdmesh.core.sync.FakeMdmApi
import com.mdmesh.core.sync.FakeTokenProvider
import com.mdmesh.core.sync.InMemoryLastCheckIn
import com.mdmesh.core.sync.NoopEventSink
import com.mdmesh.core.sync.PendingResults
import com.mdmesh.core.sync.SyncStatus
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.core.telemetry.TelemetrySource
import com.mdmesh.policy.factoryreset.FactoryResetWipeHold
import com.mdmesh.policy.factoryreset.InMemoryWipeHoldStore
import com.mdmesh.policy.wifi.InMemoryWifiRadioOffState
import com.mdmesh.policy.wifi.WifiRadio
import com.mdmesh.policy.wifi.WifiRadioPolicy
import com.mdmesh.proto.AgentCheckInResponse
import com.mdmesh.proto.AgentDeviceStateDto
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.CommandStatus
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.DailyTimeWindow
import com.mdmesh.proto.TelemetryEventDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * Unit tests for [CheckInCoordinator] schedule enforcement, outside-window HTTP bypasses,
 * [SafetyContactTracker] wall-clock immunity, wipe-hold priority, skip semantics, and wire reporting.
 */
class CheckInCoordinatorScheduleTest {

    private class FakeBackup : PendingResults.Backup {
        var raw: String? = null
        override fun read(): String? = raw
        override fun write(raw: String?) {
            this.raw = raw
        }
    }

    private class InMemoryEventSink : EventSink {
        private val queued = mutableListOf<TelemetryEventDto>()
        private val inFlight = mutableListOf<TelemetryEventDto>()

        override fun record(type: String, detail: String?) {
            queued += TelemetryEventDto(ts = 1L, type = type, detail = detail)
        }

        override fun hasUrgentKioskEvent(): Boolean =
            (inFlight + queued).any { it.type in URGENT_TYPES }

        override fun drain(max: Int): List<TelemetryEventDto> {
            val batch = queued.take(max)
            queued.removeAll(batch)
            inFlight.addAll(batch)
            return batch
        }

        override fun delivered(accepted: Int?) {
            val count = accepted ?: inFlight.size
            val leftover = inFlight.drop(count)
            inFlight.clear()
            queued.addAll(0, leftover)
        }

        override fun restore(events: List<TelemetryEventDto>) {
            inFlight.clear()
            queued.addAll(0, events)
        }

        companion object {
            private val URGENT_TYPES = setOf("kioskPinLockout", "kioskExit", "kioskReturn")
        }
    }

    private val zone = ZoneId.of("UTC")
    // Mon-Fri 08:00-16:00 UTC.
    private val schedule = ConfigCheckInSchedule(
        window = DailyTimeWindow(days = listOf(1, 2, 3, 4, 5), startMinute = 480, endMinute = 960),
    )
    private val closedInstant = Instant.parse("2026-03-02T20:00:00Z") // Mon 20:00 UTC (closed)
    private val openInstant = Instant.parse("2026-03-02T10:00:00Z") // Mon 10:00 UTC (open)

    private fun baseState() = AgentDeviceStateDto(
        battery = 80,
        charging = true,
        locked = false,
        kioskActive = false,
        androidRelease = "14",
        lastBootAt = 1_700_000_000_000L,
    )

    @Suppress("LongParameterList")
    private fun TestScope.buildCoordinator(
        api: FakeMdmApi = FakeMdmApi(),
        identity: DeviceIdentity = FakeIdentity("dev-1", "sek-1"),
        pending: PendingResults = PendingResults(),
        eventSink: EventSink = NoopEventSink,
        telemetrySource: TelemetrySource = TelemetrySource { null },
        syncStatus: SyncStatus = SyncStatus().apply { recordSuccess() },
        wipeHold: FactoryResetWipeHold = FactoryResetWipeHold(),
        handlers: List<CommandHandler> = emptyList(),
        scheduleGate: ScheduleGate,
        closedFollowUp: ClosedWorkFollowUp = ClosedWorkFollowUp.NoOp,
    ): CheckInCoordinator {
        val enroll = EnrollmentManager(
            api = api,
            identity = identity,
            tokenProvider = FakeTokenProvider("tok-1"),
            capabilitySource = FakeCapabilitySource(),
            eventSink = eventSink,
        )
        return CheckInCoordinator(
            api = api,
            enrollment = enroll,
            identity = identity,
            capabilitySource = FakeCapabilitySource(),
            dispatcher = CommandDispatcher(handlers),
            pending = pending,
            stateSource = DeviceStateSource { baseState() },
            telemetrySource = telemetrySource,
            eventSink = eventSink,
            installIntegrity = InstallIntegrityPolicy(),
            syncStatus = syncStatus,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            wipeHold = wipeHold,
            scheduleGate = scheduleGate,
            closedWorkFollowUp = closedFollowUp,
        )
    }

    @Test
    fun `wipeHold expires before schedule gating even when check-in is skipped`() = runTest {
        var expired = 0
        var elapsed = 0L
        val holdStore = InMemoryWipeHoldStore()
        val wipeHold = FactoryResetWipeHold(
            store = holdStore,
            bootId = { 1L },
            nowMs = { elapsed },
            onExpired = { expired++ },
        )
        wipeHold.hold()
        elapsed = FactoryResetWipeHold.MAX_HOLD_MS + 1L

        val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
        val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L }).apply { recordSuccess("dev-1") }
        val gate = ScheduleGate(store, safety, clock = { closedInstant }, zone = { zone })
        val api = FakeMdmApi()
        val lastCheckIn = InMemoryLastCheckIn().apply { okAtMs = 5_000L }
        val syncStatus = SyncStatus(lastCheckIn)

        val coord = buildCoordinator(api = api, syncStatus = syncStatus, wipeHold = wipeHold, scheduleGate = gate)
        coord.runOnce()

        assertEquals("wipeHold must expire before schedule gate", 1, expired)
        assertFalse(wipeHold.held)
        assertTrue("check-in stayed skipped while closed", api.checkInRequests.isEmpty())
        assertEquals("lastSuccessAtMs must not bump on skip", 5_000L, syncStatus.lastSuccessAtMs)
        assertNull("no failure recorded on deliberate skip", syncStatus.lastError.value)
    }

    @Test
    fun `deliberate skip completes hand-off waiters without retry and in-flight commands finish`() = runTest {
        var now = openInstant
        val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
        val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L }).apply { recordSuccess("dev-1") }
        val gate = ScheduleGate(store, safety, clock = { now }, zone = { zone })
        val api = FakeMdmApi()

        val cmdGate = CompletableDeferred<Unit>()
        var cmdFinished = false
        val slowHandler = object : CommandHandler {
            override val type = "test.slow"
            override suspend fun handle(command: CommandEnvelope): CommandResult {
                cmdGate.await()
                cmdFinished = true
                return CommandResults.done(command)
            }
        }
        val slowCmd = CommandEnvelope(
            commandId = "c1",
            issuedAt = "2026-03-02T10:00:00Z",
            type = "test.slow",
        )
        api.checkInResponse = ResponseEnvelope(
            status = "OK",
            data = AgentCheckInResponse(commands = listOf(slowCmd)),
        )
        val pending = PendingResults()
        val coord = buildCoordinator(api = api, pending = pending, handlers = listOf(slowHandler), scheduleGate = gate)

        val first = async { coord.runOrHandOff() }
        advanceUntilIdle()
        // Schedule closes mid-command!
        now = closedInstant
        val waiter = async { coord.runOrHandOff() }
        advanceUntilIdle()

        // Release in-flight command: finishes cleanly and queues its result; trailing cycle delivers it.
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
        cmdGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(CheckInOutcome.RAN, first.await())
        assertEquals(CheckInOutcome.SERVED, waiter.await())
        assertTrue("in-flight command finished cleanly across close", cmdFinished)
        assertEquals("trailing cycle delivered pending result", 2, api.checkInRequests.size)
        assertFalse("pending drained", pending.hasPending())

        // Now closed with nothing pending: skip succeeds cleanly with zero HTTP calls.
        assertEquals(CheckInOutcome.RAN, coord.runOrHandOff())
        assertEquals(2, api.checkInRequests.size)
    }

    @Test
    fun `unenrolled and pre-first-success devices bypass closed window`() = runTest {
        val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
        val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L })
        val gate = ScheduleGate(store, safety, clock = { closedInstant }, zone = { zone })

        // Unenrolled (no credentials yet) bypasses closed window to enroll and check in.
        val api1 = FakeMdmApi()
        val coord1 = buildCoordinator(
            api = api1,
            identity = FakeIdentity(null, null),
            syncStatus = SyncStatus(),
            scheduleGate = gate,
        )
        coord1.runOnce()
        assertEquals(1, api1.enrollRequests.size)
        assertEquals(1, api1.checkInRequests.size)

        // Credentials present, but first check-in never succeeded yet (lastSuccessAtMs == null) -> bypasses!
        val api2 = FakeMdmApi()
        val safety2 = SafetyContactTracker.inMemory(elapsedMs = { 1_000L }).apply { recordSuccess("dev-1") }
        val gate2 = ScheduleGate(store, safety2, clock = { closedInstant }, zone = { zone })
        val coord2 = buildCoordinator(
            api = api2,
            identity = FakeIdentity("dev-1", "sek-1"),
            syncStatus = SyncStatus(),
            scheduleGate = gate2,
        )
        coord2.runOnce()
        assertEquals(1, api2.checkInRequests.size)
    }

    @Test
    fun `persisted pending results and urgent kiosk events bypass closed window`() = runTest {
        val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
        val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L }).apply { recordSuccess("dev-1") }
        val gate = ScheduleGate(store, safety, clock = { closedInstant }, zone = { zone })

        // Lazy-loaded persisted PendingResults after process restart bypasses closed window.
        val backup = FakeBackup()
        val writerPending = PendingResults(backup)
        writerPending.add(
            listOf(
                CommandResult(
                    commandId = "cmd-9",
                    status = CommandStatus.DONE,
                    completedAt = "2026-03-02T20:00:00Z",
                ),
            ),
        )
        val restartedPending = PendingResults(backup)
        assertTrue("lazy load detects pending without draining", restartedPending.hasPending())

        val api1 = FakeMdmApi()
        val coord1 = buildCoordinator(api = api1, pending = restartedPending, scheduleGate = gate)
        coord1.runOnce()
        assertEquals(1, api1.checkInRequests.size)
        assertEquals("cmd-9", api1.checkInRequests[0].results.single().commandId)
        assertFalse(restartedPending.hasPending())

        // Non-urgent event does NOT bypass closed window.
        val events = InMemoryEventSink()
        events.record("batteryLow", "15%")
        val api2 = FakeMdmApi()
        val coord2 = buildCoordinator(api = api2, eventSink = events, scheduleGate = gate)
        coord2.runOnce()
        assertTrue(api2.checkInRequests.isEmpty())

        // Urgent kiosk event DOES bypass closed window.
        events.record("kioskPinLockout", "5 wrong PINs")
        coord2.runOnce()
        assertEquals(1, api2.checkInRequests.size)
    }

    @Test
    fun `safety contact tracks boot count, boot_id fallback, bootDue, wrap, 24h, and backoff`() {
        var bootCount = 3L
        var bootId: String? = "boot-uuid-1"
        var elapsed = 10_000L
        val tracker = SafetyContactTracker.inMemory(
            bootCount = { bootCount },
            bootId = { bootId },
            elapsedMs = { elapsed },
        )
        assertTrue("initially due when missing", tracker.isDue("dev-1"))

        tracker.recordSuccess("dev-1")
        assertFalse(tracker.isDue("dev-1"))

        // 23h59m elapsed -> not due; 24h elapsed -> due.
        elapsed += SafetyContactTracker.SAFETY_INTERVAL_MS - 60_000L
        assertFalse(tracker.isDue("dev-1"))
        elapsed += 60_000L
        assertTrue("24h uptime makes safety due", tracker.isDue("dev-1"))

        tracker.recordSuccess("dev-1")
        assertFalse(tracker.isDue("dev-1"))

        // Elapsed wrap -> due.
        elapsed = 5_000L
        assertTrue("elapsed wrap makes safety due", tracker.isDue("dev-1"))
        tracker.recordSuccess("dev-1")

        // BOOT_COUNT increment -> due.
        bootCount = 4L
        assertTrue("BOOT_COUNT change makes safety due", tracker.isDue("dev-1"))
        tracker.recordSuccess("dev-1")

        // BOOT_COUNT == 0 falls back to boot_id!
        bootCount = 0L
        bootId = "uuid-a"
        tracker.recordSuccess("dev-1")
        assertFalse(tracker.isDue("dev-1"))
        bootId = "uuid-b"
        assertTrue("boot_id change detected when BOOT_COUNT == 0", tracker.isDue("dev-1"))
        tracker.recordSuccess("dev-1")

        // Explicit bootDue marker -> due; cleared on success.
        tracker.markBootDue()
        assertTrue(tracker.isDue("dev-1"))

        // Failed safety attempts stay due with bounded exponential retry delays (30s, 60s, ..., capped 10m).
        tracker.recordFailure()
        assertTrue(tracker.isDue("dev-1"))
        assertEquals(30_000L, tracker.nextAlarmDelayMs("dev-1"))
        tracker.recordFailure()
        assertEquals(60_000L, tracker.nextAlarmDelayMs("dev-1"))
        repeat(10) { tracker.recordFailure() }
        assertEquals(SafetyContactTracker.MAX_RETRY_BACKOFF_MS, tracker.nextAlarmDelayMs("dev-1"))
    }

    @Test
    fun `safety baseline saves BEFORE command dispatch and failed safety records failure backoff`() = runTest {
        val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
        var elapsed = 100_000L
        val safety = SafetyContactTracker.inMemory(elapsedMs = { elapsed })
        val gate = ScheduleGate(store, safety, clock = { closedInstant }, zone = { zone })

        // First attempt fails -> safety stays due and failure count increments.
        val api = FakeMdmApi().apply { checkInThrows = IOException("offline") }
        var followUps = 0
        val coord = buildCoordinator(
            api = api,
            scheduleGate = gate,
            closedFollowUp = ClosedWorkFollowUp { followUps++ },
        )
        runCatching { coord.runOnce() }
        assertTrue(safety.isDue("dev-1"))
        assertEquals(1, safety.failureCount())

        // Second attempt succeeds after backoff elapses with a command: verify safety.isDue == false INSIDE handler!
        elapsed += SafetyContactTracker.RETRY_BASE_MS
        var dueDuringCommand: Boolean? = null
        val handler = object : CommandHandler {
            override val type = "test.check"
            override suspend fun handle(command: CommandEnvelope): CommandResult {
                dueDuringCommand = safety.isDue("dev-1")
                return CommandResults.done(command)
            }
        }
        api.checkInThrows = null
        val checkCmd = CommandEnvelope(
            commandId = "c2",
            issuedAt = "2026-03-02T20:00:00Z",
            type = "test.check",
        )
        api.checkInResponse = ResponseEnvelope(
            status = "OK",
            data = AgentCheckInResponse(commands = listOf(checkCmd)),
        )
        val pending = PendingResults()
        val coord2 = buildCoordinator(
            api = api,
            pending = pending,
            handlers = listOf(handler),
            scheduleGate = gate,
            closedFollowUp = ClosedWorkFollowUp { followUps++ },
        )
        coord2.runOnce()
        assertEquals("safety baseline must be saved BEFORE command dispatch", false, dueDuringCommand)
        assertEquals("closed follow-up scheduled for command result", 1, followUps)
    }

    @Test
    fun `check-in populates quietInSec and quietForSec from single snapshot instant`() = runTest {
        val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
        var now = openInstant
        val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L })
        val gate = ScheduleGate(store, safety, clock = { now }, zone = { zone })
        val api = FakeMdmApi()
        val coord = buildCoordinator(api = api, scheduleGate = gate)

        // Open check-in: quietInSec > 0, quietForSec > quietInSec.
        coord.runOnce()
        val openState = api.checkInRequests.last().state
        assertNotNull(openState)
        val expectedOpen = ScheduleEvaluator.evaluate(schedule, "dev-1", openInstant, zone)
        assertEquals(expectedOpen.quietInSec, openState!!.quietInSec)
        assertEquals(expectedOpen.quietForSec, openState.quietForSec)
        assertTrue(openState.quietInSec!! > 0L)

        // Closed safety check-in: quietInSec == 0, quietForSec > 0.
        now = closedInstant
        safety.markBootDue()
        coord.runOnce()
        val closedState = api.checkInRequests.last().state
        val expectedClosed = ScheduleEvaluator.evaluate(schedule, "dev-1", closedInstant, zone)
        assertEquals(0L, closedState!!.quietInSec)
        assertEquals(expectedClosed.quietForSec, closedState.quietForSec)

        // Unscheduled check-in: both null.
        store.clear()
        coord.runOnce()
        val unscheduledState = api.checkInRequests.last().state
        assertNull(unscheduledState!!.quietInSec)
        assertNull(unscheduledState.quietForSec)
    }

    @Test
    fun `credential read IOException and older-server null resultsAccepted never discard two-batch pending results`() =
        runTest {
            val largeDetail = "x".repeat(PendingResults.MAX_DETAIL_CHARS)
            val resultC = CommandResult(
                commandId = "cmd-C",
                status = CommandStatus.DONE,
                detail = largeDetail,
                completedAt = "2026-03-02T10:00:00Z",
            )
            val resultD = CommandResult(
                commandId = "cmd-D",
                status = CommandStatus.DONE,
                detail = largeDetail,
                completedAt = "2026-03-02T10:00:01Z",
            )

            // Fail on the 2nd secret() read (inside prepareCheckIn, after initial schedule gate succeeded).
            var secretReads = 0
            val flakyIdentity = object : DeviceIdentity {
                override suspend fun current(): String = "dev-1"
                override suspend fun secret(): String {
                    secretReads++
                    if (secretReads == 2) throw IOException("keystore transient failure")
                    return "sek-1"
                }
                override suspend fun saveCredentials(id: String, secret: String?) = Unit
            }

            val backup = FakeBackup()
            val pending = PendingResults(backup)
            pending.add(listOf(resultC, resultD))
            val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
            val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L }).apply { recordSuccess("dev-1") }
            val gate = ScheduleGate(store, safety, clock = { openInstant }, zone = { zone })
            val api = FakeMdmApi()
            api.checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(resultsAccepted = 1),
            )
            val coord = buildCoordinator(api = api, identity = flakyIdentity, pending = pending, scheduleGate = gate)

            // Attempt 1 fails on credential read: neither C nor D may be drained or leaked into inFlight.
            val err = runCatching { coord.runOnce() }.exceptionOrNull()
            assertTrue("expected IOException from secret()", err is IOException)
            assertTrue("zero HTTP calls made", api.checkInRequests.isEmpty())

            // Attempt 2 sends batch 1 ([C]) and server accepts 1 -> C acknowledged, D preserved!
            coord.runOnce()
            assertEquals(listOf("cmd-C"), api.checkInRequests[0].results.map { it.commandId })
            assertTrue("D must remain pending", pending.hasPending())

            // Attempt 3 sends batch 2 ([D]) and server accepts 1 -> D acknowledged, buffer empty!
            coord.runOnce()
            assertEquals(listOf("cmd-D"), api.checkInRequests[1].results.map { it.commandId })
            assertFalse("all results delivered", pending.hasPending())

            // Older-server response (resultsAccepted == null) with two batches after a credential failure.
            secretReads = 0
            pending.add(listOf(resultC, resultD))
            api.checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(resultsAccepted = null),
            )
            assertTrue(runCatching { coord.runOnce() }.exceptionOrNull() is IOException)
            coord.runOnce()
            assertEquals(listOf("cmd-C"), api.checkInRequests[2].results.map { it.commandId })
            assertTrue("D preserved on older-server null resultsAccepted", pending.hasPending())
            coord.runOnce()
            assertEquals(listOf("cmd-D"), api.checkInRequests[3].results.map { it.commandId })
            assertFalse(pending.hasPending())
        }

    @Test
    fun `coroutine cancellation after drain restores pending results and buffered events`() = runTest {
        val pending = PendingResults()
        pending.add(
            listOf(
                CommandResult(
                    commandId = "cmd-cancel",
                    status = CommandStatus.DONE,
                    completedAt = "2026-03-02T10:00:00Z",
                ),
            ),
        )
        val events = InMemoryEventSink()
        events.record("kioskExit", "user exit")

        val api = FakeMdmApi().apply { checkInThrows = CancellationException("worker cancelled") }
        val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
        val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L }).apply { recordSuccess("dev-1") }
        val gate = ScheduleGate(store, safety, clock = { openInstant }, zone = { zone })
        val coord = buildCoordinator(api = api, pending = pending, eventSink = events, scheduleGate = gate)

        val err = runCatching { coord.runOnce() }.exceptionOrNull()
        assertTrue(err is CancellationException)
        assertTrue("pending result restored on cancellation", pending.hasPending())
        assertTrue("event restored on cancellation", events.hasUrgentKioskEvent())

        // Retry succeeds and delivers both restored result and restored event cleanly.
        api.checkInThrows = null
        coord.runOnce()
        assertEquals(listOf("cmd-cancel"), api.checkInRequests.last().results.map { it.commandId })
        assertEquals(listOf("kioskExit"), api.checkInRequests.last().events.map { it.type })
        assertFalse(pending.hasPending())
        assertFalse(events.hasUrgentKioskEvent())
    }

    @Test
    fun `safety retry backoff blocks closed retries while urgent bypasses run and open outages advance backoff`() =
        runTest {
            var now = closedInstant
            var elapsed = 100_000L
            val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
            val safety = SafetyContactTracker.inMemory(elapsedMs = { elapsed }).apply {
                recordSuccess("dev-1")
                markBootDue()
            }
            val gate = ScheduleGate(store, safety, clock = { now }, zone = { zone })
            val pending = PendingResults()
            val events = InMemoryEventSink()
            val api = FakeMdmApi().apply { checkInThrows = IOException("offline") }
            val coord = buildCoordinator(api = api, pending = pending, eventSink = events, scheduleGate = gate)

            // 1st closed safety attempt runs and fails -> failureCount = 1, 30s backoff.
            assertTrue(runCatching { coord.runOnce() }.exceptionOrNull() is IOException)
            assertEquals(1, api.checkInRequests.size)
            assertEquals(1, safety.failureCount())
            assertTrue("safety remains overdue for policy/Wi-Fi", safety.isOverdue("dev-1"))
            assertFalse("retry blocked inside backoff window", safety.isRetryDue("dev-1"))

            // 10 immediate repeat triggers during closed outage: 0 extra HTTP attempts!
            repeat(10) { coord.runOnce() }
            assertEquals("backoff must block rapid closed safety retries", 1, api.checkInRequests.size)
            elapsed += SafetyContactTracker.RETRY_BASE_MS - 1L
            coord.runOnce()
            assertEquals(1, api.checkInRequests.size)

            // Inside backoff window, pending result bypass is NOT blocked!
            pending.add(
                listOf(
                    CommandResult(
                        commandId = "cmd-u",
                        status = CommandStatus.DONE,
                        completedAt = "2026-03-02T20:00:00Z",
                    ),
                ),
            )
            assertTrue(runCatching { coord.runOnce() }.exceptionOrNull() is IOException)
            assertEquals("pending result bypassed safety backoff", 2, api.checkInRequests.size)
            pending.drain()
            pending.delivered(1)

            // Inside backoff window, urgent kiosk event bypass is NOT blocked!
            events.record("kioskExit", "pin")
            assertTrue(runCatching { coord.runOnce() }.exceptionOrNull() is IOException)
            assertEquals("urgent event bypassed safety backoff", 3, api.checkInRequests.size)
            events.drain(10)
            events.delivered(1)

            // Open-window outage with overdue safety contact MUST also advance failure count and backoff!
            now = openInstant
            val failuresBeforeOpen = safety.failureCount()
            repeat(3) {
                assertTrue(runCatching { coord.runOnce() }.exceptionOrNull() is IOException)
            }
            assertEquals(
                "open-window overdue failures must advance failure count",
                failuresBeforeOpen + 3,
                safety.failureCount(),
            )

            // Success clears overdue status and resets failure count.
            api.checkInThrows = null
            coord.runOnce()
            assertFalse(safety.isOverdue("dev-1"))
            assertEquals(0, safety.failureCount())
        }

    @Test
    fun `slow telemetry crossing close boundary skips ordinary check-in and sends fresh closed pair on bypass`() =
        runTest {
            val beforeClose = Instant.parse("2026-03-02T15:59:59.500Z")
            val afterClose = Instant.parse("2026-03-02T16:00:34.500Z")
            var now = beforeClose
            val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
            val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L }).apply { recordSuccess("dev-1") }
            val gate = ScheduleGate(store, safety, clock = { now }, zone = { zone })
            val slowTelemetry = TelemetrySource {
                now = afterClose
                null
            }
            val lastCheckIn = InMemoryLastCheckIn().apply { okAtMs = 5_000L }
            val syncStatus = SyncStatus(lastCheckIn)
            val api = FakeMdmApi()
            val pending = PendingResults()
            val coord = buildCoordinator(
                api = api,
                pending = pending,
                telemetrySource = slowTelemetry,
                syncStatus = syncStatus,
                scheduleGate = gate,
            )

            // (a) Ordinary periodic check-in starts 500ms before close; telemetry crosses into closed -> skipped!
            coord.runOnce()
            assertTrue("ordinary check-in must skip after closing during slow telemetry", api.checkInRequests.isEmpty())
            assertEquals(5_000L, syncStatus.lastSuccessAtMs)

            // (b) Bypass check-in (pending result) starts 500ms before close; telemetry crosses into closed ->
            // submits with fresh closed-window (quietInSec = 0, fresh quietForSec)!
            now = beforeClose
            pending.add(
                listOf(
                    CommandResult(
                        commandId = "cmd-b",
                        status = CommandStatus.DONE,
                        completedAt = "2026-03-02T15:59:59Z",
                    ),
                ),
            )
            coord.runOnce()
            assertEquals(1, api.checkInRequests.size)
            val sentState = api.checkInRequests.single().state!!
            val expectedClosed = ScheduleEvaluator.evaluate(schedule, "dev-1", afterClose, zone)
            assertEquals("must report closed quietInSec=0 after crossing close", 0L, sentState.quietInSec)
            assertEquals(expectedClosed.quietForSec, sentState.quietForSec)
        }

    @Test
    fun `cold-cache null identity never fabricates overdue Wi-Fi recovery overnight`() {
        val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
        var elapsed = 10_000L
        val safety = SafetyContactTracker.inMemory(elapsedMs = { elapsed }).apply { recordSuccess("dev-1") }
        val gate = ScheduleGate(store, safety, clock = { closedInstant }, zone = { zone })

        val radio = object : WifiRadio {
            var enabled = true
            override fun isEnabled() = enabled
            override fun setEnabled(enabled: Boolean): Boolean {
                this.enabled = enabled
                return true
            }
            override fun hasNonWifiInternet() = true
        }
        var wallClock = 0L
        val min = 60_000L
        val offState = InMemoryWifiRadioOffState()
        val policy = WifiRadioPolicy(radio, { _, _ -> }, sdkInt = 34, state = offState, clock = { wallClock }) { true }
        policy.setEnabled(false)

        // Heartbeat at t=10m with cold-cache null identity (identityLoaded=false) after check-in at t=0m:
        wallClock = 10 * min
        val coldCtx = gate.selfHealContext(deviceId = null, identityLoaded = false)!!
        assertNull("unloaded identity must report unknown (null) safetyOverdue", coldCtx.safetyOverdue)
        assertFalse(policy.selfHeal(lastCheckInOkMs = 0L, schedule = coldCtx))
        assertNull("safetyOverdueSinceMs must not be spuriously persisted", offState.safetyOverdueSinceMs)

        // Warm-cache heartbeat 30 minutes later (t=40m): Wi-Fi stays OFF overnight!
        wallClock = 40 * min
        elapsed += 30 * min
        val warmCtx = gate.selfHealContext(deviceId = "dev-1", identityLoaded = true)!!
        assertEquals(false, warmCtx.safetyOverdue)
        assertFalse(policy.selfHeal(lastCheckInOkMs = 0L, schedule = warmCtx))
        assertFalse("Wi-Fi must remain off overnight", radio.enabled)

        // Genuinely unenrolled device (identityLoaded=true, deviceId=null) DOES report safetyOverdue=true.
        val unenrolledCtx = gate.selfHealContext(deviceId = null, identityLoaded = true)!!
        assertEquals(true, unenrolledCtx.safetyOverdue)

        // While Loading, selfHealContext reports unknown (null) safetyOverdue so recovery progress is kept.
        val loadingStore = CheckInScheduleStore.inMemory(autoLoad = false)
        val loadingGate = ScheduleGate(loadingStore, safety, { closedInstant }, { zone })
        assertNull(
            "Loading must report unknown (null) safetyOverdue",
            loadingGate.selfHealContext("dev-1")!!.safetyOverdue,
        )
    }

    @Test
    fun `startup reconciliation holds Loading without premature HTTP check-in and transitions directly to Scheduled`() =
        runTest {
            val primary = CheckInScheduleStore.InMemoryStorage()
            val mirror = CheckInScheduleStore.InMemoryStorage()
            val configStore = InMemoryConfigStateStore().apply {
                delivered = ConfigApplyPayload(revision = "r1", configurationId = 1, checkInSchedule = schedule)
            }
            val store = CheckInScheduleStore(
                primary = primary,
                mirror = mirror,
                configStateStore = configStore,
                awaitInitialReconcile = true,
            )
            val observedStates = mutableListOf<ScheduleLoadState>()
            val collector = launch { store.state.collect { observedStates += it } }
            advanceUntilIdle()

            val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L }).apply { recordSuccess("dev-1") }
            val gate = ScheduleGate(store, safety, clock = { closedInstant }, zone = { zone })
            val api = FakeMdmApi()
            val coord = buildCoordinator(api = api, scheduleGate = gate)

            // Before reconciliation: stays Loading, 0 premature HTTP requests!
            assertEquals(ScheduleLoadState.Loading, store.state.value)
            assertEquals(ScheduleLoadState.Loading, store.loadBlocking())
            assertTrue(gate.isLoading())
            coord.runOnce()
            assertEquals("no premature HTTP check-in while Loading", 0, api.checkInRequests.size)

            // Reconciliation restores Scheduled(effectiveOpen=false) directly without ever publishing Unscheduled!
            store.reconcileWithConfig(configStore)
            advanceUntilIdle()
            assertTrue(store.state.value is ScheduleLoadState.Scheduled)
            assertFalse(
                "must never emit Unscheduled during recovery",
                observedStates.any { it is ScheduleLoadState.Unscheduled },
            )
            assertFalse(gate.isEffectiveOpenNow("dev-1"))
            coord.runOnce()
            assertEquals("still 0 HTTP requests while closed after reconciliation", 0, api.checkInRequests.size)
            collector.cancel()
        }
}
