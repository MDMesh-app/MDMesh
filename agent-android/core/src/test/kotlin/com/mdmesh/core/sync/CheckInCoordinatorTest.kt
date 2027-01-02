package com.mdmesh.core.sync

import com.mdmesh.core.command.CommandDispatcher
import android.Manifest.permission.CAMERA
import android.content.ComponentName
import com.mdmesh.core.command.handlers.ConfigApplyHandler
import com.mdmesh.core.command.handlers.KioskExitHandler
import com.mdmesh.core.command.handlers.PolicyApplyHandler
import com.mdmesh.core.config.ConfigApplier
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.reportedRevision
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.policy.AppPermissionOutcome
import com.mdmesh.policy.AppRuntimePermissions
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ResolvedToggles
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.proto.ConfigAppPermissions
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigApplyResult
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.proto.ProtocolJson
import kotlinx.serialization.json.jsonObject
import com.mdmesh.core.command.CommandHandler
import com.mdmesh.core.command.CommandResults
import com.mdmesh.core.command.DeviceReboot
import com.mdmesh.core.command.handlers.DeviceRebootHandler
import com.mdmesh.core.config.AppPermissionsSection
import com.mdmesh.core.install.InstallIntegrityPolicy
import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.proto.AgentCheckInResponse
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.CommandStatus
import com.mdmesh.core.net.ResponseEnvelope
import com.mdmesh.policy.factoryreset.FactoryResetWipeHold
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Suppress("LargeClass") // Existing coordinator lifecycle cases share one realistic test fixture.
class CheckInCoordinatorTest {

    private class TestHandler : CommandHandler {
        override val type: String = "test.cmd"
        override suspend fun handle(command: CommandEnvelope): CommandResult =
            CommandResults.done(command)
    }

    /** Never returns, like an agent self-update: the process is replaced mid-command. */
    private class HangingHandler : CommandHandler {
        override val type: String = "test.hang"
        override suspend fun handle(command: CommandEnvelope): CommandResult = awaitCancellation()
    }

    /** Runs until its gate opens, like an install waiting on the platform. */
    private class GateHandler(@Volatile var gate: CompletableDeferred<Unit> = CompletableDeferred()) : CommandHandler {
        override val type: String = "test.gate"
        override suspend fun handle(command: CommandEnvelope): CommandResult {
            gate.await()
            return CommandResults.done(command)
        }
    }

    /** Remembers the thread its command ran on. */
    private open class ThreadProbeHandler : CommandHandler {
        override val type: String = "test.thread"
        @Volatile var ranOn: Thread? = null
        override suspend fun handle(command: CommandEnvelope): CommandResult {
            ranOn = Thread.currentThread()
            return CommandResults.done(command)
        }
    }

    /** Stands in for SharedPreferences: what a new process would read back. */
    private class FakeBackup : PendingResults.Backup {
        var raw: String? = null
        override fun read(): String? = raw
        override fun write(raw: String?) { this.raw = raw }
    }

    // A test factory: every parameter past the first two is an optional override with a working default.
    @Suppress("LongParameterList")
    private fun TestScope.coordinator(
        api: FakeMdmApi,
        pending: PendingResults,
        identityId: String? = "dev-1",
        syncStatus: SyncStatus = SyncStatus(),
        installIntegrity: InstallIntegrityPolicy = InstallIntegrityPolicy(),
        probe: ThreadProbeHandler = ThreadProbeHandler(),
        gate: GateHandler = GateHandler(),
        // Virtual-time tests run the cycle on the test scheduler; one test checks the real dispatcher.
        ioDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
        events: com.mdmesh.core.telemetry.EventSink? = null,
        tokens: FakeTokenProvider = FakeTokenProvider("t"),
        identity: FakeIdentity = FakeIdentity(initialId = identityId, initialSecret = "sek-1"),
        wipeHold: FactoryResetWipeHold = FactoryResetWipeHold(),
        extraHandlers: List<CommandHandler> = emptyList(),
        pendingInstalls: PendingInstalls = PendingInstalls(),
    ): CheckInCoordinator {
        val eventSink = events ?: object : com.mdmesh.core.telemetry.EventSink {
            override fun record(type: String, detail: String?) {}
            override fun drain(max: Int) = emptyList<com.mdmesh.proto.TelemetryEventDto>()
            override fun restore(events: List<com.mdmesh.proto.TelemetryEventDto>) {}
        }
        // One SyncStatus for both, as in production (a singleton): enrollment reads the check-ins the cycle records.
        val enrollment = EnrollmentManager(
            api, identity, tokens, FakeCapabilitySource(), eventSink,
            EnrollmentEnvironment(syncStatus = syncStatus),
        )
        return CheckInCoordinator(
            api = api,
            enrollment = enrollment,
            identity = identity,
            capabilitySource = FakeCapabilitySource(),
            dispatcher = CommandDispatcher(listOf(TestHandler(), HangingHandler(), probe, gate) + extraHandlers),
            pending = pending,
            stateSource = { null },
            telemetrySource = { null },
            eventSink = eventSink,
            syncStatus = syncStatus,
            installIntegrity = installIntegrity,
            ioDispatcher = ioDispatcher,
            wipeHold = wipeHold,
            pendingInstalls = pendingInstalls,
        )
    }

    private fun command(id: String) =
        CommandEnvelope(commandId = id, issuedAt = "2026-01-01T00:00:00Z", type = "test.cmd")

    @Test
    fun `dispatches returned commands and buffers their results`() = runTest {
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(commands = listOf(command("c1"))),
            )
        }
        val pending = PendingResults()

        coordinator(api, pending).runOnce()

        assertEquals(1, api.checkInRequests.size)
        assertEquals("dev-1", api.checkInRequests.first().deviceId)
        assertEquals("must present the per-device secret as a bearer token", "Bearer sek-1", api.checkInAuth.first())
        assertTrue("first cycle sends no acks", api.checkInRequests.first().results.isEmpty())
        // The dispatched command's result is buffered for the next cycle.
        val buffered = pending.drain()
        assertEquals(1, buffered.size)
        assertEquals("c1", buffered.first().commandId)
        assertEquals(CommandStatus.DONE, buffered.first().status)
    }

    @Test
    fun `bookkeeping that fails after the response does not drop the delivered batch`() = runTest {
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(commands = listOf(command("c1"), command("c2"))),
            )
        }
        val diskFull = IllegalStateException("no space left on device")
        val lastCheckIn = object : LastCheckIn {
            override var okAtMs: Long?
                get() = null
                set(_) = throw diskFull
            override val okAtMsChanges = flowOf<Long?>(null)
        }
        val events = object : com.mdmesh.core.telemetry.EventSink by NoopEventSink {
            override fun record(type: String, detail: String?) = throw diskFull
        }
        val pending = PendingResults()

        coordinator(api, pending, syncStatus = SyncStatus(lastCheckIn), events = events).runOnce()

        assertEquals(listOf("c1", "c2"), pending.drain().map { it.commandId })
    }

    @Test
    fun `a sent batch that can't be settled does not drop the delivered one`() = runTest {
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(commands = listOf(command("c1"), command("c2"))),
            )
        }
        val diskFull = IllegalStateException("no space left on device")
        val pending = PendingResults(object : PendingResults.Backup by PendingResults.Backup.None {
            override fun write(raw: String?) =
                if (api.checkInRequests.isNotEmpty()) throw diskFull else Unit
        })
        pending.add(listOf(CommandResults.done(command("c0"))))
        var eventsSettled = 0
        val events = object : com.mdmesh.core.telemetry.EventSink by NoopEventSink {
            override fun delivered(accepted: Int?) {
                eventsSettled++
                throw diskFull
            }
        }

        coordinator(api, pending, events = events).runOnce()

        assertEquals("the results' failure is not the events'", 1, eventsSettled)
        assertEquals("both ran, and c0 is settled", listOf("c1", "c2"), pending.drain().map { it.commandId })
    }

    @Test
    fun `the cycle and its commands run off the caller's thread`() = runTest {
        // The foreground service calls runOnce from the main thread, which the kiosk HOME shares: an apps.scan,
        // apps.icons or APK hash there must not block it.
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(commands = listOf(command("c1").copy(type = "test.thread"))),
            )
        }
        val probe = ThreadProbeHandler()
        val caller = Thread.currentThread()

        coordinator(api, PendingResults(), probe = probe, ioDispatcher = Dispatchers.IO).runOnce()

        val ranOn = probe.ranOn
        assertNotNull("the command ran", ranOn)
        assertNotSame("command ran on the caller's thread", caller, ranOn)
        assertEquals(1, api.checkInRequests.size)
    }

    /** Survives a "process restart": a new EventLog on the same store. */
    private class FakeEventStore : com.mdmesh.core.telemetry.EventLog.Store {
        val values = mutableMapOf<String, String>()
        override fun get(key: String): String? = values[key]
        override fun put(vararg changes: Pair<String, String?>) {
            for ((key, value) in changes) if (value == null) values.remove(key) else values[key] = value
        }
        override fun flush() = Unit
    }

    @Test
    fun `buffered events are kept until a check-in carrying them succeeds`() = runTest {
        val store = FakeEventStore()
        com.mdmesh.core.telemetry.EventLog(store).record("boot")
        val api = FakeMdmApi().apply { checkInThrows = IOException("network down") }

        runCatching { coordinator(api, PendingResults(), events = com.mdmesh.core.telemetry.EventLog(store)).runOnce() }
        api.checkInThrows = null
        coordinator(api, PendingResults(), events = com.mdmesh.core.telemetry.EventLog(store)).runOnce()

        assertEquals(listOf("boot"), api.checkInRequests.last().events.map { it.type })
        assertTrue("gone once delivered", com.mdmesh.core.telemetry.EventLog(store).drain().isEmpty())
    }

    /**
     * PR #227 review: every check-in cycle, the heartbeat's included, ends a wipe hold past its deadline, even offline.
     * The heartbeat alarm still fires in Doze, when WipeHoldExpiryWorker may wait for a maintenance window.
     */
    @Test
    fun `a check-in ends an expired wipe hold even when the server is out of reach`() = runTest {
        var nowMs = 0L
        var expired = 0
        val hold = FactoryResetWipeHold(nowMs = { nowMs }) { expired++ }
        hold.hold()
        nowMs = FactoryResetWipeHold.MAX_HOLD_MS
        val api = FakeMdmApi().apply { checkInThrows = IOException("network down") }

        runCatching { coordinator(api, PendingResults(), wipeHold = hold).runOnce() }

        assertEquals(1, expired)
        assertFalse(hold.held)
    }

    @Test
    fun `the wipeNotStarted event an expiry records goes out with that check-in`() = runTest {
        val store = FakeEventStore()
        val events = com.mdmesh.core.telemetry.EventLog(store)
        var nowMs = 0L
        val hold = FactoryResetWipeHold(nowMs = { nowMs }) { events.record("wipeNotStarted") }
        hold.hold()
        nowMs = FactoryResetWipeHold.MAX_HOLD_MS
        val api = FakeMdmApi()

        coordinator(api, PendingResults(), events = events, wipeHold = hold).runOnce()

        assertEquals(listOf("wipeNotStarted"), api.checkInRequests.last().events.map { it.type })
    }

    @Test
    fun `an offline backlog reaches the server over several check-ins, none of it lost`() = runTest {
        // Servers keep the first 100 events of a check-in; the agent used to send its whole buffer (up to 500) and
        // count all of it delivered.
        val store = FakeEventStore()
        val log = com.mdmesh.core.telemetry.EventLog(store)
        repeat(250) { log.record("e$it") }
        val api = FakeMdmApi()
        val coordinator = coordinator(api, PendingResults(), events = log)

        repeat(3) { coordinator.runOnce() }

        assertEquals(listOf(100, 100, 50), api.checkInRequests.map { it.events.size })
        assertEquals((0 until 250).map { "e$it" }, api.checkInRequests.flatMap { it.events }.map { it.type })
    }

    @Test
    fun `a server that reports eventsAccepted gets the backlog in larger batches, and what it skipped is resent`() =
        runTest {
            val log = com.mdmesh.core.telemetry.EventLog(FakeEventStore())
            repeat(450) { log.record("e$it") }
            val api = FakeMdmApi()
            val coordinator = coordinator(api, PendingResults(), events = log)

            // The first check-in can't know the server yet: 100, as for an older one. It took 30 of them.
            api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(eventsAccepted = 30))
            coordinator.runOnce()
            api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(eventsAccepted = 420))
            coordinator.runOnce()
            // The server took all 420, so the backlog is gone: the next check-in has nothing to send.
            api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
            coordinator.runOnce()

            assertEquals(listOf(100, 420, 0), api.checkInRequests.map { it.events.size })
            assertEquals("e30", api.checkInRequests[1].events.first().type)
            assertEquals("e449", api.checkInRequests[1].events.last().type)
        }

    @Test
    fun `after an older server's answer, a check-in sends 100 events again`() = runTest {
        val log = com.mdmesh.core.telemetry.EventLog(FakeEventStore())
        repeat(450) { log.record("e$it") }
        val api = FakeMdmApi()
        val coordinator = coordinator(api, PendingResults(), events = log)

        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(eventsAccepted = 100))
        coordinator.runOnce()
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
        coordinator.runOnce() // up to 500 sent, an older server took the first 100
        coordinator.runOnce()

        assertEquals(listOf(100, 350, 100), api.checkInRequests.map { it.events.size })
        assertEquals("e200", api.checkInRequests[2].events.first().type)
    }

    @Test
    fun `follows the server's installIntegrity on every check-in`() = runTest {
        val policy = InstallIntegrityPolicy()
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(installIntegrity = AgentCheckInResponse.INSTALL_INTEGRITY_REQUIRED),
            )
        }
        val coordinator = coordinator(api, PendingResults(), installIntegrity = policy)
        coordinator.runOnce()
        assertTrue(policy.required)

        // A server that doesn't send it (an older one, e.g. after a rollback) gets the old behaviour back.
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
        coordinator.runOnce()
        assertFalse(policy.required)
    }

    @Test
    fun `delivers previously-buffered acks on the next check-in`() = runTest {
        val api = FakeMdmApi()
        val pending = PendingResults().apply {
            add(listOf(CommandResult(commandId = "old", status = CommandStatus.DONE, completedAt = "t")))
        }

        coordinator(api, pending).runOnce()

        val sent = api.checkInRequests.first().results
        assertEquals(1, sent.size)
        assertEquals("old", sent.first().commandId)
        assertTrue("buffer emptied after successful delivery", pending.drain().isEmpty())
    }

    @Test
    fun `restores acks when the check-in call fails`() = runTest {
        val api = FakeMdmApi().apply { checkInThrows = IOException("network down") }
        val pending = PendingResults().apply {
            add(listOf(CommandResult(commandId = "old", status = CommandStatus.DONE, completedAt = "t")))
        }

        runCatching { coordinator(api, pending).runOnce() }

        // Acks must survive a failed delivery so they retry next cycle.
        assertEquals(1, pending.drain().size)
    }

    @Test
    fun `concurrent runOnce calls are serialized, never interleaved`() = runTest {
        val api = FakeMdmApi().apply { checkInGate = CompletableDeferred() }
        val coordinator = coordinator(api, PendingResults())

        val first = launch { coordinator.runOnce() }
        val second = launch { coordinator.runOnce() }
        testScheduler.advanceUntilIdle()

        // With one cycle held in flight, the second caller must be parked on the mutex.
        assertEquals("second cycle must wait for the in-flight one", 1, api.checkInRequests.size)
        api.checkInGate!!.complete(Unit)
        joinAll(first, second)
        assertEquals(2, api.checkInRequests.size)
    }

    @Test
    fun `a turned-away request is handed to the running cycle and returns once served`() = runTest {
        val gate = GateHandler()
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(commands = listOf(command("c1").copy(type = "test.gate"))),
            )
        }
        val coordinator = coordinator(api, PendingResults(), gate = gate)

        val running = launch { coordinator.runOnce() } // an install is running in it
        testScheduler.advanceUntilIdle()
        val heartbeats = (1..3).map { async { coordinator.runOrHandOff() } }
        testScheduler.advanceUntilIdle()
        assertEquals("no cycle of their own while one runs", 1, api.checkInRequests.size)
        assertTrue("they wait to be served", heartbeats.none { it.isCompleted })

        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
        gate.gate.complete(Unit)
        running.join()
        assertEquals(List(3) { CheckInOutcome.SERVED }, heartbeats.awaitAll())
        assertEquals("one trailing check-in serves them all", 2, api.checkInRequests.size)
        assertEquals("it carries the install's result", listOf("c1"),
            api.checkInRequests.last().results.map { it.commandId })
    }

    @Test
    fun `an idle coordinator runs the request itself`() = runTest {
        val api = FakeMdmApi()
        assertEquals(CheckInOutcome.RAN, coordinator(api, PendingResults()).runOrHandOff())
        assertEquals(1, api.checkInRequests.size)
    }

    @Test
    fun `a request turned away during the trailing cycle gets one more`() = runTest {
        val gate = GateHandler()
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(commands = listOf(command("c1").copy(type = "test.gate"))),
            )
        }
        val coordinator = coordinator(api, PendingResults(), gate = gate)
        val running = launch { coordinator.runOnce() }
        testScheduler.advanceUntilIdle()
        val first = async { coordinator.runOrHandOff() }
        testScheduler.advanceUntilIdle()

        api.checkInResponse = ResponseEnvelope(
            status = "OK",
            data = AgentCheckInResponse(commands = listOf(command("c2").copy(type = "test.gate"))),
        )
        val firstGate = gate.gate
        gate.gate = CompletableDeferred()
        firstGate.complete(Unit) // the trailing cycle starts, and gets a second install
        testScheduler.advanceUntilIdle()
        val second = async { coordinator.runOrHandOff() }
        testScheduler.advanceUntilIdle()

        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
        gate.gate.complete(Unit)
        running.join()
        assertEquals(List(2) { CheckInOutcome.SERVED }, listOf(first.await(), second.await()))
        assertEquals(3, api.checkInRequests.size)
        assertEquals(listOf("c2"), api.checkInRequests.last().results.map { it.commandId })
    }

    @Test
    fun `trailing cycles are bounded`() = runTest {
        // Every cycle gets a command, and every command brings another request: the holder still lets go.
        lateinit var coordinator: CheckInCoordinator
        val waiters = mutableListOf<kotlinx.coroutines.Deferred<CheckInOutcome>>()
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(commands = listOf(command("c").copy(type = "test.thread"))),
            )
        }
        val probe = object : ThreadProbeHandler() {
            var next = 0
            override suspend fun handle(command: CommandEnvelope): CommandResult {
                // A new command id each time: the dispatcher never runs the same command twice.
                api.checkInResponse = ResponseEnvelope(
                    status = "OK",
                    data = AgentCheckInResponse(commands = listOf(command("c${++next}").copy(type = "test.thread"))),
                )
                waiters += async { coordinator.runOrHandOff() }
                repeat(5) { kotlinx.coroutines.yield() } // let it start, switch dispatchers and be turned away
                return CommandResults.done(command)
            }
        }
        coordinator = coordinator(api, PendingResults(), probe = probe)
        coordinator.runOnce()
        testScheduler.advanceUntilIdle()

        assertEquals("one cycle plus at most three trailing", 1 + CheckInCoordinator.MAX_TRAILING_CYCLES,
            api.checkInRequests.size)
        assertTrue("every waiter returned", waiters.all { it.isCompleted })
    }

    @Test
    fun `a waiter is let go, unserved, when the running cycle fails`() = runTest {
        val api = FakeMdmApi().apply {
            checkInGate = CompletableDeferred()
            checkInThrows = IOException("network down")
        }
        val coordinator = coordinator(api, PendingResults())
        val running = launch { runCatching { coordinator.runOnce() } }
        testScheduler.advanceUntilIdle()
        val waiter = async { coordinator.runOrHandOff() }
        testScheduler.advanceUntilIdle()

        api.checkInGate!!.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertTrue("released, not left waiting forever", waiter.isCompleted)
        assertEquals(CheckInOutcome.NOT_SERVED, waiter.await())
        assertEquals("no trailing cycle after a failed one", 1, api.checkInRequests.size)
        running.join()
    }

    @Test
    fun `a waiter is let go, unserved, when the running cycle is cancelled`() = runTest {
        val api = FakeMdmApi().apply { checkInGate = CompletableDeferred() }
        val coordinator = coordinator(api, PendingResults())
        val running = launch { coordinator.runOnce() } // a worker WorkManager stops, or the service's scope
        testScheduler.advanceUntilIdle()
        val waiter = async { coordinator.runOrHandOff() }
        testScheduler.advanceUntilIdle()

        running.cancel()
        testScheduler.advanceUntilIdle()
        assertTrue("released, not left waiting forever", waiter.isCompleted)
        assertEquals(CheckInOutcome.NOT_SERVED, waiter.await())
        assertEquals(1, api.checkInRequests.size)
    }

    @Test
    fun `a request that finds the lock held but no cycle open runs its own once it can`() = runTest {
        // The moment a holder opens or lets go: nothing to hand off to, so it must not count as served.
        val api = FakeMdmApi()
        val coordinator = coordinator(api, PendingResults())
        coordinator.mutex.lock()
        val request = async { coordinator.runOrHandOff() }
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertFalse("waits for the lock instead of pretending", request.isCompleted)
        assertTrue(api.checkInRequests.isEmpty())

        coordinator.mutex.unlock()
        assertEquals(CheckInOutcome.RAN, request.await())
        assertEquals(1, api.checkInRequests.size)
    }

    @Test
    fun `a request that arrives before the running cycle has sent joins it instead of adding one`() = runTest {
        // A cold start by the alarm: the start-up check-in is still enrolling or building its request when the
        // heartbeat asks; that same request serves both.
        val api = FakeMdmApi().apply { enrollGate = CompletableDeferred() }
        val coordinator = coordinator(api, PendingResults(), identityId = null)
        val running = launch { coordinator.runOnce() }
        testScheduler.advanceUntilIdle()
        assertTrue("still enrolling, nothing sent", api.checkInRequests.isEmpty())
        val waiter = async { coordinator.runOrHandOff() }
        testScheduler.advanceUntilIdle()

        api.enrollGate!!.complete(Unit)
        running.join()
        assertEquals(CheckInOutcome.SERVED, waiter.await())
        assertEquals("one check-in for both", 1, api.checkInRequests.size)
    }

    @Test
    fun `a request that joined a cycle which then ran commands gets their results delivered`() = runTest {
        // A cold start picks up a queued install while the heartbeat waits: joining saves a check-in only when the
        // joined one has nothing to report afterwards.
        val gate = GateHandler()
        val api = FakeMdmApi().apply {
            enrollGate = CompletableDeferred()
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(commands = listOf(command("c1").copy(type = "test.gate"))),
            )
        }
        val coordinator = coordinator(api, PendingResults(), identityId = null, gate = gate)
        val running = launch { coordinator.runOnce() }
        testScheduler.advanceUntilIdle()
        val waiter = async { coordinator.runOrHandOff() }
        testScheduler.advanceUntilIdle()

        api.enrollGate!!.complete(Unit) // the joined cycle sends, and gets c1
        testScheduler.advanceUntilIdle()
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
        gate.gate.complete(Unit)
        running.join()

        assertEquals(CheckInOutcome.SERVED, waiter.await())
        assertEquals("one trailing check-in for the results", 2, api.checkInRequests.size)
        assertEquals(listOf("c1"), api.checkInRequests.last().results.map { it.commandId })
    }

    @Test
    fun `a request that joined a cycle which failed before sending is not served`() = runTest {
        val api = FakeMdmApi().apply {
            enrollGate = CompletableDeferred()
            enrollResponse = ResponseEnvelope(status = "ERROR", message = "token used")
        }
        val coordinator = coordinator(api, PendingResults(), identityId = null)
        val running = launch { runCatching { coordinator.runOnce() } }
        testScheduler.advanceUntilIdle()
        val waiter = async { coordinator.runOrHandOff() }
        testScheduler.advanceUntilIdle()

        api.enrollGate!!.complete(Unit)
        running.join()
        assertEquals(CheckInOutcome.NOT_SERVED, waiter.await())
        assertTrue(api.checkInRequests.isEmpty())
    }

    @Test
    fun `without a turned-away request there is no extra check-in`() = runTest {
        val api = FakeMdmApi()
        val coordinator = coordinator(api, PendingResults())
        coordinator.runOnce()
        coordinator.runOnce()
        assertEquals(2, api.checkInRequests.size)
    }

    @Test
    fun `records the failure in SyncStatus and clears it on the next success`() = runTest {
        val api = FakeMdmApi().apply { checkInThrows = IOException("network down") }
        val syncStatus = SyncStatus()
        val coordinator = coordinator(api, PendingResults(), syncStatus = syncStatus)

        runCatching { coordinator.runOnce() }
        assertEquals("network down", syncStatus.lastError.value?.message)
        assertNotNull(syncStatus.lastError.value?.atMillis)

        api.checkInThrows = null
        coordinator.runOnce()
        assertNull(syncStatus.lastError.value)
    }

    @Test
    fun `remembers when a check-in last reached the server`() = runTest {
        val api = FakeMdmApi().apply { checkInThrows = IOException("network down") }
        val last = InMemoryLastCheckIn()
        val coordinator = coordinator(api, PendingResults(), syncStatus = SyncStatus(last))
        runCatching { coordinator.runOnce() }
        assertNull("a failed check-in is not recorded", last.okAtMs)
        api.checkInThrows = null
        coordinator.runOnce()
        assertNotNull(last.okAtMs)
    }

    @Test
    fun `a rejected check-in is not recorded as reaching the server`() = runTest {
        val last = InMemoryLastCheckIn()
        val api = FakeMdmApi().apply { checkInResponse = ResponseEnvelope(status = "ERROR", message = "nope") }
        val coordinator = coordinator(api, PendingResults(), syncStatus = SyncStatus(last))
        runCatching { coordinator.runOnce() }
        assertNull("ERROR envelope", last.okAtMs)
        api.checkInResponse = ResponseEnvelope(status = "OK", data = null)
        runCatching { coordinator.runOnce() }
        assertNull("OK without data", last.okAtMs)
    }

    @Test
    fun `the check-in counts as reaching the server before its commands run`() = runTest {
        // A long command (an app.install download) must not look like a missed check-in.
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(commands = listOf(command("c1").copy(type = "test.hang"))),
            )
        }
        val last = InMemoryLastCheckIn()
        val cycle = launch { coordinator(api, PendingResults(), syncStatus = SyncStatus(last)).runOnce() }
        testScheduler.advanceUntilIdle()
        assertNotNull("recorded while the command is still running", last.okAtMs)
        cycle.cancel()
    }

    @Test
    fun `delivered acks leave the persisted buffer only after the check-in succeeds`() = runTest {
        val backup = FakeBackup()
        val old = CommandResult(commandId = "old", status = CommandStatus.DONE, completedAt = "t")
        PendingResults(backup).add(listOf(old))
        val api = FakeMdmApi().apply { checkInThrows = IOException("network down") }

        runCatching { coordinator(api, PendingResults(backup)).runOnce() }
        assertEquals("kept after a failed check-in", listOf("old"), PendingResults(backup).drain().map { it.commandId })

        api.checkInThrows = null
        coordinator(api, PendingResults(backup)).runOnce()
        assertEquals("old", api.checkInRequests.last().results.single().commandId)
        assertTrue("gone once delivered", PendingResults(backup).drain().isEmpty())
    }

    @Test
    fun `each result is persisted as soon as its command finishes`() = runTest {
        val backup = FakeBackup()
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(
                    commands = listOf(command("c1"), command("c2").copy(type = "test.hang")),
                ),
            )
        }

        val cycle = launch { coordinator(api, PendingResults(backup)).runOnce() }
        testScheduler.advanceUntilIdle()

        // c2 is still running (a self-update replaces the process here): c1's result must already be saved.
        assertEquals(listOf("c1"), PendingResults(backup).drain().map { it.commandId })
        cycle.cancel()
    }

    private fun ack(id: String) = CommandResult(commandId = id, status = CommandStatus.DONE, completedAt = "t")

    @Test
    fun `a backlog beyond one batch waits for the next check-in`() = runTest {
        val api = FakeMdmApi()
        val total = PendingResults.MAX_BATCH_RESULTS + 5
        val pending = PendingResults().apply { add((1..total).map { ack("c$it") }) }

        val coordinator = coordinator(api, pending)
        coordinator.runOnce()
        assertEquals(listOf(PendingResults.MAX_BATCH_RESULTS), api.checkInRequests.map { it.results.size })

        coordinator.runOnce()
        assertEquals(5, api.checkInRequests.last().results.size)
    }

    @Test
    fun `results the server did not accept are resent on the next check-in`() = runTest {
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(resultsAccepted = 1))
        }
        val pending = PendingResults().apply { add(listOf(ack("a"), ack("b"), ack("c"))) }

        val coordinator = coordinator(api, pending)
        coordinator.runOnce()
        coordinator.runOnce()

        assertEquals(listOf(listOf("a", "b", "c"), listOf("b", "c")),
            api.checkInRequests.map { r -> r.results.map { it.commandId } })
        assertEquals(listOf("c"), pending.drain().map { it.commandId })
    }

    /** A [LastCheckIn] that remembers the thread each success was recorded on. */
    private class ThreadRecordingLastCheckIn(private val inner: InMemoryLastCheckIn = InMemoryLastCheckIn()) :
        LastCheckIn by inner {
        @Volatile var writtenOn: Thread? = null
        override var okAtMs: Long?
            get() = inner.okAtMs
            set(v) {
                writtenOn = Thread.currentThread()
                inner.okAtMs = v
            }
    }

    @Test
    fun `a check-in on the background path ends a lost-credentials state and tells its watchers`() = runTest {
        // Marked lost before any check-in succeeded; the cycle runs on the real IO dispatcher, as from the service.
        val tokens = FakeTokenProvider("t").apply { credentialsLostMark = CredentialsLost.NO_SUCCESS }
        val last = ThreadRecordingLastCheckIn()
        val syncStatus = SyncStatus(last)
        val coordinator = coordinator(
            FakeMdmApi(), PendingResults(), syncStatus = syncStatus, tokens = tokens, ioDispatcher = Dispatchers.IO,
        )
        val seen = mutableListOf<Long?>()
        val watcher = launch(Dispatchers.Unconfined) { syncStatus.lastSuccessAtMsChanges.collect { seen += it } }
        val announced = async(Dispatchers.Unconfined) { syncStatus.successes.first() }
        assertTrue("lost before", CredentialsLost.stillLost(tokens.credentialsLostMark, syncStatus.lastSuccessAtMs))

        val caller = Thread.currentThread()
        coordinator.runOnce()

        assertNotSame("recorded off the caller's thread", caller, last.writtenOn)
        announced.await() // the wake channel's "server reachable" hint
        val success = syncStatus.lastSuccessAtMs
        assertNotNull(success)
        assertEquals("the status screen got the success", listOf(null, success), seen)
        assertFalse(
            "the screen stops showing it at once",
            CredentialsLost.stillLost(tokens.credentialsLostMark, syncStatus.lastSuccessAtMs),
        )

        coordinator.runOnce()
        assertNull("the next cycle clears the stored mark", tokens.credentialsLostMark)
        watcher.cancel()
    }

    @Test
    fun `a mark made at the last success stays until a later check-in succeeds`() = runTest {
        // Marker equality, not clocks: a mark stores the success current when it was made, and only a newer success
        // (a cycle on the background path) ends it.
        val tokens = FakeTokenProvider("t")
        val syncStatus = SyncStatus(InMemoryLastCheckIn())
        val coordinator = coordinator(
            FakeMdmApi(), PendingResults(), syncStatus = syncStatus, tokens = tokens, ioDispatcher = Dispatchers.IO,
        )
        coordinator.runOnce()
        val markedAt = syncStatus.lastSuccessAtMs
        tokens.credentialsLostMark = CredentialsLost.markerOf(markedAt)
        Thread.sleep(2) // the next success is stamped later, as on a device

        coordinator.runOnce() // its enrollment step reads the mark while the success it was made at is still the last
        assertEquals("kept: no newer success when it was read", markedAt, tokens.credentialsLostMark)
        assertFalse(
            "this cycle's success ends it on screen",
            CredentialsLost.stillLost(markedAt, syncStatus.lastSuccessAtMs),
        )

        coordinator.runOnce()
        assertNull("and in the store at the next cycle", tokens.credentialsLostMark)
    }

    @Test
    fun `a check-in recovering the server's credential sends it and announces the success`() = runTest {
        // The first check-in is refused (the server holds another secret); the next cycle resumes the enrollment,
        // saves the credential the server holds and checks in with it, on the background path.
        val tokens = FakeTokenProvider("t", attempt = "attempt-0123456789abcdef").apply { resumable = true }
        val identity = FakeIdentity(initialId = "dev-1", initialSecret = "sek-dead")
        val syncStatus = SyncStatus()
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(status = "ERROR", message = "error.agent.unauthorized")
            enrollResponse = ResponseEnvelope(
                status = "OK",
                data = com.mdmesh.proto.AgentEnrollResponse(
                    deviceId = "dev-1", deviceSecret = "sek-live", resumeSupported = true,
                ),
            )
        }
        val coordinator = coordinator(
            api, PendingResults(), syncStatus = syncStatus, tokens = tokens, identity = identity,
            ioDispatcher = Dispatchers.IO,
        )
        runCatching { coordinator.runOnce() }
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
        val announced = async(Dispatchers.Unconfined) { syncStatus.successes.first() }

        coordinator.runOnce()

        announced.await()
        assertEquals(listOf("Bearer sek-dead", "Bearer sek-live"), api.checkInAuth)
        // What the wake channel reads when that success arrives (Credentials.changes): the recovered secret.
        assertEquals("sek-live", identity.secret())
    }

    private fun rebootCommand(api: FakeMdmApi) {
        api.checkInResponse = ResponseEnvelope(
            status = "OK",
            data = AgentCheckInResponse(commands = listOf(command("c1").copy(type = "device.reboot"))),
        )
    }

    @Test
    fun `a reboot's done result is on disk while the reboot call blocks`() = runTest {
        // On a device the call never returns: the result a new process reads is the one the console gets.
        val api = FakeMdmApi().apply(::rebootCommand)
        val backup = FakeBackup()
        val pending = PendingResults(backup)
        val calling = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reboot = DeviceReboot(isDeviceOwner = { true }, call = {
            calling.countDown()
            release.await()
        })
        val handler = DeviceRebootHandler(reboot, pending::addNow)
        val coordinator = coordinator(api, pending, ioDispatcher = Dispatchers.IO, extraHandlers = listOf(handler))

        val run = launch(Dispatchers.IO) { coordinator.runOnce() }
        try {
            assertTrue("the reboot was called", calling.await(10, TimeUnit.SECONDS))
            val onDisk = PendingResults(backup).drain().single()
            assertEquals("c1", onDisk.commandId)
            assertEquals(CommandStatus.DONE, onDisk.status)
            assertEquals("rebooting", onDisk.detail)
        } finally {
            release.countDown()
        }
        run.join()
    }

    @Test
    fun `a refused reboot sends one failed result`() = runTest {
        val api = FakeMdmApi().apply(::rebootCommand)
        val pending = PendingResults(FakeBackup())
        val reboot = DeviceReboot(isDeviceOwner = { true }, call = { throw IllegalStateException("ongoing call") })
        val handler = DeviceRebootHandler(reboot, pending::addNow)
        val coordinator = coordinator(api, pending, extraHandlers = listOf(handler))

        coordinator.runOnce()
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
        coordinator.runOnce()

        assertEquals(
            listOf("c1" to CommandStatus.FAILED),
            api.checkInRequests.flatMap { it.results }.map { it.commandId to it.status },
        )
    }

    private fun cmd(id: String, type: String, pkg: String? = null) = CommandEnvelope(
        commandId = id, issuedAt = "2026-01-01T00:00:00Z", type = type,
        payload = pkg?.let { buildJsonObject { put("packageName", it) } },
    )

    /** Handles [type] by recording the command and what is pending then; fails the installs of [failing]. */
    private class Recorder(
        override val type: String,
        private val installs: PendingInstalls,
        private val ran: MutableList<String>,
        private val failing: Set<String> = emptySet(),
    ) : CommandHandler {
        override suspend fun handle(command: CommandEnvelope): CommandResult {
            ran += "${command.commandId} ${installs.packages.value.sorted()}"
            val pkg = (command.payload?.get("packageName") as? JsonPrimitive)?.content
            return if (pkg != null && pkg in failing) {
                CommandResults.failed(command, "install failed")
            } else {
                CommandResults.done(command)
            }
        }
    }

    private fun TestScope.batchCoordinator(
        commands: List<CommandEnvelope>,
        installs: PendingInstalls,
        handlers: List<CommandHandler>,
    ): CheckInCoordinator {
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(commands = commands))
        }
        return coordinator(api, PendingResults(), extraHandlers = handlers, pendingInstalls = installs)
    }

    @Test fun `a batch's installs name their packages, and the rest of the batch names none`() {
        val batch = listOf(cmd("1", "app.install", "com.a"), cmd("2", "config.apply"), cmd("3", "app.install"))
        assertEquals(listOf("com.a"), installPackages(batch))
    }

    @Test fun `a batch's installs are on their way from its start until each ends, in the server's order`() = runTest {
        // Enrollment: the configuration first, then its apps. A failed install is no longer on its way while the
        // next one downloads, so the kiosk says its app is missing at once.
        val installs = PendingInstalls()
        val ran = mutableListOf<String>()
        val batch = listOf(
            cmd("1", "config.apply"), cmd("2", "app.install", "com.a"), cmd("3", "app.install", "com.b"),
            cmd("4", "app.install", "com.c"),
        )
        batchCoordinator(
            batch, installs,
            listOf(Recorder("config.apply", installs, ran), Recorder("app.install", installs, ran, setOf("com.a"))),
        ).runOnce()

        assertEquals(
            listOf("1 [com.a, com.b, com.c]", "2 [com.a, com.b, com.c]", "3 [com.b, com.c]", "4 [com.c]"),
            ran,
        )
        assertEquals(emptySet<String>(), installs.packages.value)
    }

    @Test fun `an install and an uninstall of one app keep the server's order around config_apply`() = runTest {
        val installs = PendingInstalls()
        val ran = mutableListOf<String>()
        val batch = listOf(
            cmd("1", "app.install", "com.a"), cmd("2", "app.uninstall", "com.a"), cmd("3", "config.apply"),
        )
        batchCoordinator(
            batch, installs,
            listOf("app.install", "app.uninstall", "config.apply").map { Recorder(it, installs, ran) },
        ).runOnce()

        assertEquals(listOf("1", "2", "3"), ran.map { it.substringBefore(' ') })
    }

    @Test fun `an app the batch installs twice stays on its way until the second install`() = runTest {
        val installs = PendingInstalls()
        val ran = mutableListOf<String>()
        val batch = listOf(cmd("1", "app.install", "com.a"), cmd("2", "config.apply"), cmd("3", "app.install", "com.a"))
        batchCoordinator(batch, installs, listOf("app.install", "config.apply").map { Recorder(it, installs, ran) })
            .runOnce()

        assertEquals(listOf("1 [com.a]", "2 [com.a]", "3 [com.a]"), ran)
        assertEquals(emptySet<String>(), installs.packages.value)
    }

    @Test fun `a batch cut off mid-install leaves no app on its way`() = runTest {
        val installs = PendingInstalls()
        val hanging = object : CommandHandler {
            override val type = "app.install"
            override suspend fun handle(command: CommandEnvelope): CommandResult = awaitCancellation()
        }
        val coordinator = batchCoordinator(listOf(cmd("1", "app.install", "com.a")), installs, listOf(hanging))

        val run = launch { coordinator.runOnce() }
        installs.packages.first { "com.a" in it }
        run.cancel()
        run.join()

        assertEquals(emptySet<String>(), installs.packages.value)
    }

    /**
     * A batch of a config.apply, whose runs answer [details] in turn, then an install; and the next check-in. Returns
     * the commands run and the results that check-in reported.
     */
    private suspend fun TestScope.applyThenInstall(
        vararg details: String,
    ): Pair<List<String>, List<Pair<String, String?>>> {
        val ran = mutableListOf<String>()
        val answers = ArrayDeque(details.toList())
        val apply = object : CommandHandler {
            override val type = "config.apply"
            override suspend fun handle(command: CommandEnvelope): CommandResult {
                ran += command.commandId
                return CommandResults.done(command, answers.removeFirst())
            }
            override suspend fun rerun(command: CommandEnvelope): CommandResult = handle(command)
        }
        val installs = PendingInstalls()
        val batch = listOf(cmd("1", "config.apply"), cmd("2", "app.install", "com.a"))
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(commands = batch))
        }
        val coordinator = coordinator(
            api, PendingResults(), extraHandlers = listOf(apply, Recorder("app.install", installs, ran)),
            pendingInstalls = installs,
        )
        coordinator.runOnce()
        api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
        coordinator.runOnce()
        return ran to api.checkInRequests.flatMap { it.results }.map { it.commandId to it.detail }
    }

    @Test fun `a configuration whose rules waited for the batch's installs runs again and reports that result`() =
        runTest {
            val (ran, reported) = applyThenInstall("{\"r\":\"${AppPermissionsSection.INSTALL_PENDING}\"}", "applied")
            assertEquals(listOf("1", "2 [com.a]", "1"), ran)
            assertEquals(listOf("1" to "applied", "2" to null), reported)
        }

    @Test fun `a configuration that waited for no install runs once`() = runTest {
        val (ran, reported) = applyThenInstall("applied")
        assertEquals(listOf("1", "2 [com.a]"), ran)
        assertEquals(listOf("1" to "applied", "2" to null), reported)
    }

    /**
     * A device with the real applier, kiosk and handlers. The batch is `config.apply` [doc] (rules for `com.a`, which
     * waits for its install), `app.install com.a`, then [after]; then the next check-in.
     */
    private inner class WaitingBatch(
        scope: TestScope,
        val doc: ConfigApplyPayload,
        after: List<CommandEnvelope>,
        installFails: Boolean = false,
    ) {
        val installs = PendingInstalls()
        val controller = FakeController(KioskResult.Ok)
        val savedKiosk = InMemoryKioskStateStore()
        val config = InMemoryConfigStateStore()
        val camera = Toggle("camera")
        private val installed = mutableSetOf<String>()
        private val kiosk = KioskApplier(
            controller, savedKiosk, FakeHome(), ComponentName("com.mdmesh.agent", "b"),
        ) { false }
        private val permissions = object : AppRuntimePermissions {
            override fun set(packageName: String, permission: String, state: String) =
                if (packageName in installed) AppPermissionOutcome.Applied else AppPermissionOutcome.NotInstalled
        }
        private val applier = ConfigApplier(
            { ResolvedToggles(mapOf(camera.capabilityKey to camera)) }, kiosk, {}, config,
            appPermissions = permissions, installs = installs,
        )
        private val install = object : CommandHandler {
            override val type = "app.install"
            override suspend fun handle(command: CommandEnvelope): CommandResult {
                if (installFails) return CommandResults.failed(command, "apk fetch failed: timeout")
                installed += "com.a"
                return CommandResults.done(command)
            }
        }
        /** A wipe whose call and restore both failed: it leaves the configuration marked stale (DeviceWipeHandler). */
        private val failedWipe = object : CommandHandler {
            override val type = "device.wipe"
            override suspend fun handle(command: CommandEnvelope): CommandResult {
                config.markStale()
                return CommandResults.failed(command, "wipe failed; could not restore no_factory_reset")
            }
        }
        val api = FakeMdmApi().apply {
            val apply = CommandEnvelope(
                commandId = "1", issuedAt = "2026-01-01T00:00:00Z", type = "config.apply", payload = payloadOf(doc),
            )
            val batch = listOf(apply, cmd("2", "app.install", "com.a")) + after
            checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse(commands = batch))
        }
        private val coordinator = scope.coordinator(
            api, PendingResults(), pendingInstalls = installs,
            extraHandlers = listOf(
                ConfigApplyHandler(applier), install, KioskExitHandler(kiosk), failedWipe,
                PolicyApplyHandler({ ResolvedToggles(mapOf(camera.capabilityKey to camera)) }) { it() },
            ),
        )

        /** The batch, then the next check-in. Returns the results that check-in reported, by command id. */
        suspend fun run(): Map<String, CommandResult> {
            coordinator.runOnce()
            api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
            coordinator.runOnce()
            return api.checkInRequests.flatMap { it.results }.associateBy { it.commandId }
        }
    }

    private class Toggle(override val capabilityKey: String) : TogglePolicy {
        var enabled: Boolean? = null
        override fun isSupported() = true
        override fun setEnabled(enabled: Boolean): PolicyOutcome {
            this.enabled = enabled
            return PolicyOutcome.Applied
        }
    }

    private fun waitingDoc(revision: String = "r1", kiosk: Boolean = false, camera: Boolean? = null) =
        ConfigApplyPayload(
            revision = revision,
            policies = listOfNotNull(camera?.let { "camera" to it }).toMap(),
            kiosk = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
                .takeIf { kiosk },
            appPermissions = listOf(ConfigAppPermissions("com.a", mapOf(CAMERA to "grant"))),
        )

    private fun payloadOf(doc: ConfigApplyPayload) =
        ProtocolJson.json.encodeToJsonElement(ConfigApplyPayload.serializer(), doc).jsonObject

    @Test fun `a configuration's waiting rules apply once the batch's install ends, and it reports in sync`() =
        runTest {
            val device = WaitingBatch(this, waitingDoc(kiosk = true), after = emptyList())
            val reported = device.run()

            val detail = checkNotNull(reported["1"]?.detail)
            val outcomes = ProtocolJson.json.decodeFromString(ConfigApplyResult.serializer(), detail).outcomes
            assertEquals(ConfigOutcome.APPLIED, outcomes["appPermissions.com.a.$CAMERA"])
            assertEquals(CommandStatus.DONE, reported["1"]?.status)
            assertEquals("r1", device.config.reportedRevision())
            assertEquals("the kiosk entered once, by the config.apply", 1, device.controller.enters.size)
        }

    @Test fun `a kiosk exit after the install in the batch of a waiting configuration stays exited`() = runTest {
        val device = WaitingBatch(this, waitingDoc(kiosk = true), after = listOf(cmd("3", "kiosk.exit")))
        val reported = device.run()

        assertEquals(CommandStatus.DONE, reported["3"]?.status)
        assertTrue("kiosk.exit ran", device.controller.exited)
        assertNull("the exit reported done stays done: no kiosk saved", device.savedKiosk.load())
        assertEquals("entered once, by the batch's config.apply", 1, device.controller.enters.size)
    }

    @Test fun `a policy change after the install in the batch of a waiting configuration stands`() = runTest {
        val off = CommandEnvelope(
            commandId = "3", issuedAt = "2026-01-01T00:00:00Z", type = "policy.apply",
            payload = buildJsonObject { put("policy", "camera"); put("value", false) },
        )
        val device = WaitingBatch(this, waitingDoc(camera = true), after = listOf(off))
        val reported = device.run()

        assertEquals(CommandStatus.DONE, reported["3"]?.status)
        assertEquals(false, device.camera.enabled)
    }

    @Test fun `a waiting rule whose install failed is reported failed, and the configuration stays out of sync`() =
        runTest {
            val device = WaitingBatch(this, waitingDoc(), after = emptyList(), installFails = true)
            val reported = device.run()

            val detail = checkNotNull(reported["1"]?.detail)
            val outcomes = ProtocolJson.json.decodeFromString(ConfigApplyResult.serializer(), detail).outcomes
            assertEquals(ConfigOutcome.failed("app not installed"), outcomes["appPermissions.com.a.$CAMERA"])
            assertEquals(CommandStatus.FAILED, reported["1"]?.status)
            assertEquals(ConfigStateStore.STALE_REVISION, device.config.reportedRevision())
        }

    @Test fun `a stale mark set later in the batch outlasts the waiting rules' rerun`() = runTest {
        val device = WaitingBatch(this, waitingDoc(), after = listOf(cmd("3", "device.wipe")))
        val reported = device.run()

        assertEquals(CommandStatus.DONE, reported["1"]?.status) // its rules applied
        assertEquals(ConfigStateStore.STALE_REVISION, device.config.reportedRevision())
    }

    @Test fun `a newer configuration later in the batch is not undone by the waiting one`() = runTest {
        val newer = CommandEnvelope(
            commandId = "3", issuedAt = "2026-01-01T00:00:00Z", type = "config.apply",
            payload = payloadOf(ConfigApplyPayload(revision = "r2", policies = mapOf("camera" to false))),
        )
        val device = WaitingBatch(this, waitingDoc(camera = true), after = listOf(newer))
        device.run()

        assertEquals(false, device.camera.enabled)
        assertEquals("r2", device.config.reportedRevision())
    }
}
