package com.mdmesh.core.schedule

import com.mdmesh.core.command.CommandDispatcher
import com.mdmesh.core.install.InstallIntegrityPolicy
import com.mdmesh.core.net.ResponseEnvelope
import com.mdmesh.core.state.DeviceStateSource
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.sync.CheckInCoordinator
import com.mdmesh.core.sync.EnrollmentManager
import com.mdmesh.core.sync.FakeCapabilitySource
import com.mdmesh.core.sync.FakeIdentity
import com.mdmesh.core.sync.FakeMdmApi
import com.mdmesh.core.sync.FakeTokenProvider
import com.mdmesh.core.sync.Heartbeat
import com.mdmesh.core.sync.InMemoryLastCheckIn
import com.mdmesh.core.sync.PendingResults
import com.mdmesh.core.sync.SyncStatus
import com.mdmesh.core.telemetry.EventLog
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.core.telemetry.TelemetrySource
import com.mdmesh.policy.wifi.InMemoryWifiRadioOffState
import com.mdmesh.policy.wifi.WifiRadio
import com.mdmesh.policy.wifi.WifiRadioPolicy
import com.mdmesh.proto.AgentCheckInResponse
import com.mdmesh.proto.AgentDeviceStateDto
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.CommandStatus
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.DailyTimeWindow
import com.mdmesh.proto.EventType
import com.mdmesh.proto.TelemetryEventDto
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Edge-case regression tests for schedule enforcement in [CheckInCoordinator] and [ScheduleGate]:
 * partial ack settlement before post-response housekeeping, drain crossing a close boundary,
 * delayed heartbeat coalescing, Loading safety backoff, and failed schedule repair enforcement.
 */
class CheckInCoordinatorScheduleEdgeTest {

    private class FakeBackup : PendingResults.Backup {
        var raw: String? = null
        override fun read(): String? = raw
        override fun write(raw: String?) {
            this.raw = raw
        }
    }

    private class SimpleEventSink : EventSink {
        val queued = mutableListOf<TelemetryEventDto>()
        override fun record(type: String, detail: String?) {
            queued += TelemetryEventDto(type, 1_000L, detail)
        }
        override fun drain(max: Int): List<TelemetryEventDto> {
            val batch = queued.take(max)
            repeat(batch.size) { queued.removeAt(0) }
            return batch
        }
        override fun restore(events: List<TelemetryEventDto>) {
            queued.addAll(0, events)
        }
        override fun hasUrgentKioskEvent(): Boolean = queued.any { it.type in EventLog.URGENT_KIOSK_EVENT_TYPES }
    }

    private val zone = ZoneId.of("UTC")
    private val schedule = ConfigCheckInSchedule(
        window = DailyTimeWindow(days = listOf(1, 2, 3, 4, 5), startMinute = 480, endMinute = 960),
    )
    private val openInstant = Instant.parse("2026-03-02T10:00:00Z")
    private val closedInstant = Instant.parse("2026-03-02T20:00:00Z")

    private fun TestScope.buildCoordinator(
        api: FakeMdmApi = FakeMdmApi(),
        pending: PendingResults = PendingResults(),
        eventSink: EventSink = SimpleEventSink(),
        syncStatus: SyncStatus = SyncStatus(InMemoryLastCheckIn().apply { okAtMs = 1_000L }),
        scheduleGate: ScheduleGate,
    ): CheckInCoordinator {
        val identity = FakeIdentity("dev-1", "sek-1")
        val caps = FakeCapabilitySource()
        val enroll = EnrollmentManager(
            api = api,
            identity = identity,
            tokenProvider = FakeTokenProvider("tok-1"),
            capabilitySource = caps,
            eventSink = eventSink,
        )
        return CheckInCoordinator(
            api = api,
            enrollment = enroll,
            identity = identity,
            capabilitySource = caps,
            dispatcher = CommandDispatcher(emptyList()),
            pending = pending,
            stateSource = DeviceStateSource {
                AgentDeviceStateDto(
                    battery = 80,
                    charging = true,
                    locked = false,
                    kioskActive = false,
                    androidRelease = "14",
                    lastBootAt = 1_700_000_000_000L,
                )
            },
            telemetrySource = TelemetrySource { null },
            eventSink = eventSink,
            installIntegrity = InstallIntegrityPolicy(),
            syncStatus = syncStatus,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            scheduleGate = scheduleGate,
        )
    }

    @Test
    fun `failed schedule repair during reconciliation still enforces closed window with zero POSTs`() = runTest {
        val primary = CheckInScheduleStore.InMemoryStorage().apply { failWrites = true }
        val mirror = CheckInScheduleStore.InMemoryStorage()
        val configStore = InMemoryConfigStateStore().apply {
            delivered = ConfigApplyPayload(revision = "r-deliv", configurationId = 1, checkInSchedule = schedule)
        }
        val store = CheckInScheduleStore(
            primary = primary,
            mirror = mirror,
            configStateStore = configStore,
            awaitInitialReconcile = true,
        )
        store.reconcileWithConfig(configStore)
        assertTrue(store.state.value is ScheduleLoadState.Scheduled)

        val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L }).apply { recordSuccess("dev-1") }
        val gate = ScheduleGate(store, safety, clock = { closedInstant }, zone = { zone })
        val api = FakeMdmApi()
        val coord = buildCoordinator(api = api, scheduleGate = gate)
        coord.runOnce()
        assertEquals("closed window must remain enforced despite primary write failure", 0, api.checkInRequests.size)
    }

    @Test
    fun `safetyStore exception after partial or null resultsAccepted never discards unaccepted results`() = runTest {
        var failSafetySave = true
        val flakySafetyStore = object : SafetyContactTracker.Store {
            override var deviceId: String? = "dev-1"
            override var bootMarker: String? = "count:1"
            override var savedElapsedMs: Long? = 1_000L
            override var bootDue: Boolean = false
            override var contactSeq: Long = 1L
            override fun saveSuccess(deviceId: String, bootMarker: String?, elapsedMs: Long) {
                if (failSafetySave) error("safety prefs write failed")
                this.deviceId = deviceId
                this.bootMarker = bootMarker
                this.savedElapsedMs = elapsedMs
                this.bootDue = false
                this.contactSeq += 1L
            }
        }
        val safety = SafetyContactTracker(flakySafetyStore, { 1L }, { null }, { 2_000L })
        val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
        val gate = ScheduleGate(store, safety, clock = { openInstant }, zone = { zone })
        val pending = PendingResults(FakeBackup())
        val api = FakeMdmApi()
        val coord = buildCoordinator(api = api, pending = pending, scheduleGate = gate)

        fun result(id: String) =
            CommandResult(commandId = id, status = CommandStatus.DONE, completedAt = "2026-03-02T10:00:00Z")

        // Part A: [C, D] sent -> server returns resultsAccepted=1 -> safetyStore throws, which the check-in survives.
        pending.add(listOf(result("C"), result("D")))
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(resultsAccepted = 1))
        safety.markBootDue()
        coord.runOnce()
        assertEquals("the contact wasn't saved, so its next try backs off", 1, safety.failureCount())
        assertEquals(listOf("C", "D"), api.checkInRequests[0].results.map { it.commandId })

        // Queue [E, F]; next check-in MUST send [D, E, F] — D was settled before safetyStore threw.
        pending.add(listOf(result("E"), result("F")))
        failSafetySave = false
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(resultsAccepted = 3))
        coord.runOnce()
        assertEquals(listOf("D", "E", "F"), api.checkInRequests[1].results.map { it.commandId })
        assertFalse("all results delivered cleanly", pending.hasPending())

        // Part B: older server returns resultsAccepted=null for [C, D] -> safetyStore throws ->
        // next check-in with [E, F] and resultsAccepted=1 must NOT drop F due to stale inFlight!
        pending.add(listOf(result("C"), result("D")))
        failSafetySave = true
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(resultsAccepted = null))
        safety.markBootDue()
        coord.runOnce()
        assertEquals("the contact wasn't saved, so its next try backs off", 1, safety.failureCount())
        pending.add(listOf(result("E"), result("F")))
        failSafetySave = false
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(resultsAccepted = 1))
        coord.runOnce()
        assertEquals(listOf("E", "F"), api.checkInRequests[3].results.map { it.commandId })
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(resultsAccepted = 1))
        coord.runOnce()
        assertEquals(listOf("F"), api.checkInRequests[4].results.map { it.commandId })
        assertFalse(pending.hasPending())
    }

    @Test
    fun `blocking event drain crossing close boundary skips ordinary POST and sends fresh closed pair on bypass`() =
        runTest {
            val beforeClose = Instant.parse("2026-03-02T15:59:59.500Z")
            val afterClose = Instant.parse("2026-03-02T16:00:00.300Z")
            var now = beforeClose
            val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
            val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L }).apply { recordSuccess("dev-1") }
            val gate = ScheduleGate(store, safety, clock = { now }, zone = { zone })

            val slowEvents = object : EventSink {
                val queued = mutableListOf<TelemetryEventDto>()
                override fun record(type: String, detail: String?) {
                    queued += TelemetryEventDto(type, now.toEpochMilli(), detail)
                }
                override fun drain(max: Int): List<TelemetryEventDto> {
                    // Simulate an 800ms blocking disk flush crossing the 16:00:00 close boundary.
                    now = afterClose
                    val batch = queued.take(max)
                    repeat(batch.size) { queued.removeAt(0) }
                    return batch
                }
                override fun restore(events: List<TelemetryEventDto>) {
                    queued.addAll(0, events)
                }
                override fun hasUrgentKioskEvent(): Boolean =
                    queued.any { it.type in EventLog.URGENT_KIOSK_EVENT_TYPES }
            }

            val api = FakeMdmApi()
            val coord = buildCoordinator(api = api, eventSink = slowEvents, scheduleGate = gate)

            // (a) Ordinary check-in with only a non-urgent event: crosses close during drain ->
            // 0 POSTs and non-urgent event is cleanly restored!
            slowEvents.record(EventType.BOOT, "booted")
            coord.runOnce()
            assertEquals("ordinary check-in crossing close during drain must not POST", 0, api.checkInRequests.size)
            assertEquals(listOf(EventType.BOOT), slowEvents.queued.map { it.type })

            // (b) Bypass check-in with an urgent kiosk event: crosses close during drain ->
            // submits with freshly sampled closed-window (quietInSec = 0, fresh quietForSec)!
            now = beforeClose
            slowEvents.record("kioskExit", "pin")
            coord.runOnce()
            assertEquals(1, api.checkInRequests.size)
            val sentState = api.checkInRequests.single().state!!
            val expectedClosed = ScheduleEvaluator.evaluate(schedule, "dev-1", afterClose, zone)
            assertEquals("must report closed quietInSec=0 after drain crossed close", 0L, sentState.quietInSec)
            assertEquals(expectedClosed.quietForSec, sentState.quietForSec)
        }

    @Test
    fun `delayed heartbeat after opening check-in skips redundant POST while urgent or later heartbeats run`() =
        runTest {
            val jitterSec = ScheduleEvaluator.jitterSeconds("dev-1", LocalDate.of(2026, 3, 2))
            val effectiveOpen = Instant.parse("2026-03-02T08:00:00Z").plusSeconds(jitterSec.toLong())
            var now = effectiveOpen
            var elapsed = 100_000L
            val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
            val safety = SafetyContactTracker.inMemory(elapsedMs = { elapsed }).apply { recordSuccess("dev-1") }
            val gate = ScheduleGate(store, safety, clock = { now }, zone = { zone })
            val pending = PendingResults()
            val events = SimpleEventSink()
            val api = FakeMdmApi()
            val coord = buildCoordinator(api = api, pending = pending, eventSink = events, scheduleGate = gate)

            // 1. Boundary timer runs the opening check-in and succeeds.
            coord.runOrHandOff()
            assertEquals(1, api.checkInRequests.size)

            // 2. Delayed inexact alarm fires 30s later: skips redundant duplicate POST (still runs selfHeal)!
            now = effectiveOpen.plusSeconds(30)
            elapsed += 30_000L
            var selfHealRuns = 0
            Heartbeat.checkIn(
                coordinator = coord,
                log = {},
                shouldSkipCheckIn = { gate.shouldSkipRedundantHeartbeat("dev-1", pending, events) },
            ) { selfHealRuns++ }
            assertEquals("delayed heartbeat must not fire duplicate POST", 1, api.checkInRequests.size)
            assertEquals("selfHeal still runs when duplicate POST is skipped", 1, selfHealRuns)

            // 3. If a pending command result arrives 5s later, heartbeat DOES run!
            pending.add(
                listOf(
                    CommandResult(
                        commandId = "cmd-u",
                        status = CommandStatus.DONE,
                        completedAt = "2026-03-02T08:05:00Z",
                    ),
                ),
            )
            Heartbeat.checkIn(
                coordinator = coord,
                log = {},
                shouldSkipCheckIn = { gate.shouldSkipRedundantHeartbeat("dev-1", pending, events) },
            ) {}
            assertEquals("urgent work overrides heartbeat coalescing", 2, api.checkInRequests.size)

            // 4. Regular 10-minute heartbeat runs normally once coalescing window elapses.
            now = effectiveOpen.plusSeconds(600)
            elapsed += 600_000L
            Heartbeat.checkIn(
                coordinator = coord,
                log = {},
                shouldSkipCheckIn = { gate.shouldSkipRedundantHeartbeat("dev-1", pending, events) },
            ) {}
            assertEquals("10-minute heartbeat runs normally", 3, api.checkInRequests.size)
        }

    @Test
    fun `safety backoff is recorded and enforced during Loading state`() = runTest {
        val elapsed = 100_000L
        val store = CheckInScheduleStore.inMemory(autoLoad = false)
        assertEquals(ScheduleLoadState.Loading, store.state.value)
        val safety = SafetyContactTracker.inMemory(elapsedMs = { elapsed }).apply {
            recordSuccess("dev-1")
            markBootDue()
        }
        val gate = ScheduleGate(store, safety, clock = { closedInstant }, zone = { zone })
        val api = FakeMdmApi().apply { checkInThrows = IOException("offline") }
        val coord = buildCoordinator(api = api, scheduleGate = gate)

        // Attempt 1 runs because safety is due during Loading, fails, and increments failureCount.
        assertTrue(runCatching { coord.runOnce() }.exceptionOrNull() is IOException)
        assertEquals(1, api.checkInRequests.size)
        assertEquals("Loading safety failure must advance failure count", 1, safety.failureCount())

        // Repeat immediate triggers during Loading are blocked by backoff (0 extra HTTP attempts).
        repeat(5) { coord.runOnce() }
        assertEquals("backoff must block rapid safety retries while Loading", 1, api.checkInRequests.size)
    }

    @Test
    fun `post-drain abort restore flush failure does not duplicate events in real EventLog`() = runTest {
        val beforeClose = Instant.parse("2026-03-02T15:59:59.500Z")
        val afterClose = Instant.parse("2026-03-02T16:00:00.300Z")
        var now = beforeClose
        var flushCalls = 0
        val backing = mutableMapOf<String, String>()
        val flakyEventStore = object : EventLog.Store {
            override fun get(key: String): String? = backing[key]
            override fun put(vararg changes: Pair<String, String?>) {
                for ((k, v) in changes) {
                    if (v == null) backing.remove(k) else backing[k] = v
                }
            }
            override fun flush() {
                flushCalls++
                // Flush #1 is inside drain(): advance clock past the 16:00 close boundary.
                if (flushCalls == 1) now = afterClose
                // Flush #2 is inside post-drain abort's restore() AFTER put() already wrote [one]:
                // throwing here must NOT trigger a second restore() in the outer catch block!
                if (flushCalls == 2) throw IOException("restore flush failed after write")
            }
        }
        val realEventLog = EventLog(flakyEventStore)
        realEventLog.record(EventType.BOOT, "one")

        val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
        val safety = SafetyContactTracker.inMemory(elapsedMs = { 1_000L }).apply { recordSuccess("dev-1") }
        val gate = ScheduleGate(store, safety, clock = { now }, zone = { zone })
        val api = FakeMdmApi()
        val coord = buildCoordinator(api = api, eventSink = realEventLog, scheduleGate = gate)

        val err = runCatching { coord.runOnce() }.exceptionOrNull()
        assertTrue("expected IOException from restore flush", err is IOException)
        assertEquals("aborted closed check-in must send 0 POSTs", 0, api.checkInRequests.size)

        // Next opening POST must contain ["one"] exactly once — never duplicated as ["one", "one"]!
        now = openInstant
        coord.runOnce()
        assertEquals(1, api.checkInRequests.size)
        assertEquals(listOf("one"), api.checkInRequests.single().events.map { it.detail })
    }

    @Test
    fun `successful check-in followed by reboot resets Wi-Fi safety overdue timer instead of healing immediately`() =
        runTest {
            val minMs = 60_000L
            // Base closed time: Monday 2026-03-02 18:00:00Z (window is 08:00–16:00 UTC).
            val baseEpochMs = Instant.parse("2026-03-02T18:00:00Z").toEpochMilli()
            var wallMs = baseEpochMs + 100 * minMs
            var bootNum = 1L
            var elapsedMs = 25L * 60L * 60L * 1000L // overdue (>24h since last contact at elapsed=0)

            // Initial contact on boot 1 at elapsed=0 (then 25h pass -> safety overdue at minute 200).
            val initSafetyStore = SafetyContactTracker.InMemoryStore().apply {
                saveSuccess("dev-1", "count:1", 0L)
            }
            val realSafety = SafetyContactTracker(initSafetyStore, { bootNum }, { null }, { elapsedMs })
            val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
            val gate = ScheduleGate(store, realSafety, clock = { Instant.ofEpochMilli(wallMs) }, zone = { zone })
            val syncStatus = SyncStatus(InMemoryLastCheckIn().apply { okAtMs = baseEpochMs })
            val api = FakeMdmApi()
            val coord = buildCoordinator(api = api, syncStatus = syncStatus, scheduleGate = gate)

            var wifiOn = true
            val radio = object : WifiRadio {
                override fun isEnabled(): Boolean = wifiOn
                override fun setEnabled(enabled: Boolean): Boolean {
                    wifiOn = enabled
                    return true
                }
                override fun hasNonWifiInternet(): Boolean = true
            }
            val offState = InMemoryWifiRadioOffState()
            val wifiPolicy = WifiRadioPolicy(
                radio = radio,
                restrict = { _, _ -> },
                sdkInt = 35,
                state = offState,
                clock = { wallMs },
                isDeviceOwner = { true },
            )

            // 1. Disable Wi-Fi at minute 100.
            wifiPolicy.setEnabled(false)
            assertFalse(wifiOn)

            // 2. Start overdue recovery at minute 200 (closed window, safety overdue).
            wallMs = baseEpochMs + 200 * minMs
            assertFalse(wifiPolicy.selfHeal(syncStatus.lastSuccessAtMs, gate.selfHealContext("dev-1")))
            assertEquals(baseEpochMs + 200 * minMs, offState.safetyOverdueSinceMs)
            assertEquals(1L, offState.safetyOverdueContactSeq)

            // 3. At minute 220: self-heal (20m < 30m, stays OFF), then genuine check-in succeeds!
            wallMs = baseEpochMs + 220 * minMs
            assertFalse(wifiPolicy.selfHeal(syncStatus.lastSuccessAtMs, gate.selfHealContext("dev-1")))
            assertFalse(wifiOn)
            coord.runOnce()
            assertEquals("genuine safety check-in succeeded", 1, api.checkInRequests.size)
            assertEquals(2L, realSafety.contactSeq())

            // 4. Reboot BEFORE next heartbeat/self-heal runs: boot 2, 1 min into new boot, still closed.
            bootNum = 2L
            elapsedMs = 60_000L
            wallMs = baseEpochMs + 230 * minMs
            assertTrue("post-boot safety contact is overdue", realSafety.isOverdue("dev-1"))

            // 5. Self-heal at minute 230: MUST reset safetyOverdueSinceMs to minute 230 (NOT reuse minute 200)!
            assertFalse(wifiPolicy.selfHeal(syncStatus.lastSuccessAtMs, gate.selfHealContext("dev-1")))
            assertFalse("Wi-Fi must stay OFF after genuine check-in 10m before reboot", wifiOn)
            assertEquals(baseEpochMs + 230 * minMs, offState.safetyOverdueSinceMs)
            assertEquals(2L, offState.safetyOverdueContactSeq)

            // 6. Still OFF at minute 259 (29m), heals cleanly at minute 260 (30m) if post-boot contact fails.
            wallMs = baseEpochMs + 259 * minMs
            assertFalse(wifiPolicy.selfHeal(syncStatus.lastSuccessAtMs, gate.selfHealContext("dev-1")))
            assertFalse(wifiOn)
            wallMs = baseEpochMs + 260 * minMs
            assertTrue(wifiPolicy.selfHeal(syncStatus.lastSuccessAtMs, gate.selfHealContext("dev-1")))
            assertTrue("Wi-Fi heals cleanly 30m after post-reboot overdue episode started", wifiOn)
        }
}
