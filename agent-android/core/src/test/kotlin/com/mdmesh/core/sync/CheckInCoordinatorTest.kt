package com.mdmesh.core.sync

import com.mdmesh.core.command.CommandDispatcher
import com.mdmesh.core.command.CommandHandler
import com.mdmesh.core.command.CommandResults
import com.mdmesh.core.install.InstallIntegrityPolicy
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
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@Suppress("LargeClass") // Existing coordinator lifecycle cases share one realistic test fixture.
class CheckInCoordinatorTest {

    private open class TestHandler : CommandHandler {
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
            dispatcher = CommandDispatcher(listOf(TestHandler(), HangingHandler(), probe, gate)),
            pending = pending,
            stateSource = { null },
            telemetrySource = { null },
            eventSink = eventSink,
            syncStatus = syncStatus,
            installIntegrity = installIntegrity,
            ioDispatcher = ioDispatcher,
            wipeHold = wipeHold,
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
        val backup = FakeBackup()
        val pending = PendingResults(backup)

        coordinator(api, pending).runOnce()

        assertEquals(2, api.checkInRequests.size)
        assertEquals("dev-1", api.checkInRequests.first().deviceId)
        assertEquals("must present the per-device secret as a bearer token", "Bearer sek-1", api.checkInAuth.first())
        assertTrue("first cycle sends no acks", api.checkInRequests.first().results.isEmpty())
        assertTrue("terminal result is acknowledged without pulling more work", api.checkInRequests[1].resultOnly)
        assertEquals(listOf("c1"), api.checkInRequests[1].results.map { it.commandId })
        // The acknowledgement was accepted, so nothing is left for the normal heartbeat.
        val buffered = pending.drain()
        assertTrue(buffered.isEmpty())
    }

    @Test
    fun `bounded delivery immediately reports its result and pulls the next response`() = runTest {
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK",
                data = AgentCheckInResponse(commands = listOf(command("c1")), moreCommands = true),
            )
        }
        val probe = object : TestHandler() {
            override suspend fun handle(command: CommandEnvelope): CommandResult {
                api.checkInResponse = ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
                return CommandResults.done(command)
            }
        }
        val coordinator = CheckInCoordinator(
            api = api,
            enrollment = EnrollmentManager(api, FakeIdentity(initialId = "dev-1", initialSecret = "sek-1"),
                FakeTokenProvider("t"), FakeCapabilitySource(), object : com.mdmesh.core.telemetry.EventSink {
                    override fun record(type: String, detail: String?) = Unit
                    override fun drain(max: Int) = emptyList<com.mdmesh.proto.TelemetryEventDto>()
                    override fun restore(events: List<com.mdmesh.proto.TelemetryEventDto>) = Unit
                }),
            identity = FakeIdentity(initialId = "dev-1", initialSecret = "sek-1"),
            capabilitySource = FakeCapabilitySource(), dispatcher = CommandDispatcher(listOf(probe)),
            pending = PendingResults(), stateSource = { null }, telemetrySource = { null },
            eventSink = object : com.mdmesh.core.telemetry.EventSink {
                override fun record(type: String, detail: String?) = Unit
                override fun drain(max: Int) = emptyList<com.mdmesh.proto.TelemetryEventDto>()
                override fun restore(events: List<com.mdmesh.proto.TelemetryEventDto>) = Unit
            }, installIntegrity = InstallIntegrityPolicy(), ioDispatcher = StandardTestDispatcher(testScheduler),
        )

        coordinator.runOnce()

        assertEquals(2, api.checkInRequests.size)
        assertEquals(listOf("c1"), api.checkInRequests[1].results.map { it.commandId })
    }

    @Test
    fun `bounded delivery ends with one result-only acknowledgement after the final command`() = runTest {
        val api = FakeMdmApi()
        api.checkInResponder = {
            when (api.checkInRequests.size) {
                1 -> ResponseEnvelope(status = "OK", data = AgentCheckInResponse(
                    commands = listOf(command("c1")), moreCommands = true,
                ))
                2 -> ResponseEnvelope(status = "OK", data = AgentCheckInResponse(
                    commands = listOf(command("c2")), moreCommands = false,
                ))
                3 -> ResponseEnvelope(status = "OK", data = AgentCheckInResponse())
                else -> error("unexpected check-in")
            }
        }
        val backup = FakeBackup()
        val pending = PendingResults(backup)

        coordinator(api, pending).runOnce()

        assertEquals(3, api.checkInRequests.size)
        assertFalse(api.checkInRequests[0].resultOnly)
        assertEquals(listOf("c1"), api.checkInRequests[1].results.map { it.commandId })
        assertFalse(api.checkInRequests[1].resultOnly)
        assertEquals(listOf("c2"), api.checkInRequests[2].results.map { it.commandId })
        assertTrue(api.checkInRequests[2].resultOnly)
        assertTrue(pending.drain().isEmpty())
    }

    @Test
    fun `a failed result-only acknowledgement keeps the terminal result for retry`() = runTest {
        val api = FakeMdmApi().apply {
            checkInResponse = ResponseEnvelope(
                status = "OK", data = AgentCheckInResponse(commands = listOf(command("c1"))),
            )
        }
        val backup = FakeBackup()
        val pending = PendingResults(backup)
        // The first result-only request reaches no server; its pending result must survive.
        api.checkInResponder = { request ->
            if (request.resultOnly) throw IOException("temporary network loss")
            api.checkInResponse
        }

        runCatching { coordinator(api, pending).runOnce() }
        assertEquals(listOf("c1"), PendingResults(backup).drain().map { it.commandId })

        api.checkInResponder = null
        coordinator(api, pending).runOnce()
        assertEquals(listOf("c1"), api.checkInRequests.last().results.map { it.commandId })
        assertTrue(pending.drain().isEmpty())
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
                data = AgentCheckInResponse(
                    commands = listOf(command("c").copy(type = "test.thread")),
                    moreCommands = true,
                ),
            )
        }
        val probe = object : ThreadProbeHandler() {
            var next = 0
            override suspend fun handle(command: CommandEnvelope): CommandResult {
                // A new command id each time: the dispatcher never runs the same command twice.
                api.checkInResponse = ResponseEnvelope(
                    status = "OK", data = AgentCheckInResponse(
                        commands = listOf(command("c${++next}").copy(type = "test.thread")), moreCommands = true,
                    ),
                )
                waiters += async { coordinator.runOrHandOff() }
                repeat(5) { kotlinx.coroutines.yield() } // let it start, switch dispatchers and be turned away
                return CommandResults.done(command)
            }
        }
        coordinator = coordinator(api, PendingResults(), probe = probe)
        coordinator.runOnce()
        testScheduler.advanceUntilIdle()

        assertEquals("one cycle, at most three command cycles, and one final acknowledgement",
            1 + CheckInCoordinator.MAX_TRAILING_CYCLES + 1,
            api.checkInRequests.size)
        assertTrue("the final bounded cycle is result-only", api.checkInRequests.last().resultOnly)
        assertTrue("every waiter returned", waiters.all { it.isCompleted })
    }

    @Test
    fun `a legacy server cannot extend a final result-only acknowledgement`() = runTest {
        val api = FakeMdmApi()
        var next = 0
        api.checkInResponder = {
            ResponseEnvelope(
                status = "OK",
                // Deliberately ignore resultOnly as a pre-1.13 server would, and always offer another command.
                data = AgentCheckInResponse(commands = listOf(command("c${next++}")), moreCommands = true),
            )
        }

        coordinator(api, PendingResults()).runOnce()

        assertEquals(1 + CheckInCoordinator.MAX_TRAILING_CYCLES + 1, api.checkInRequests.size)
        assertTrue("the final bounded cycle acknowledges only", api.checkInRequests.last().resultOnly)
        assertTrue(api.checkInRequests.dropLast(1).none { it.resultOnly })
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
}
