package com.mdmesh.core.command

import com.mdmesh.policy.factoryreset.FactoryResetWipeHold
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.CommandStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommandDispatcherTest {

    private fun envelope(
        type: String,
        ttlSeconds: Int? = null,
        issuedAt: String = "2026-01-01T00:00:00Z",
    ) = CommandEnvelope(
        commandId = "cmd-1",
        issuedAt = issuedAt,
        ttlSeconds = ttlSeconds,
        type = type,
    )

    private class EchoHandler(override val type: String) : CommandHandler {
        override suspend fun handle(command: CommandEnvelope): CommandResult =
            CommandResults.done(command)
    }

    @Test
    fun `unknown command type returns unsupported`() = runTest {
        val dispatcher = CommandDispatcher(handlers = emptyList())

        val result = dispatcher.dispatch(envelope("totally.unknown"))

        assertEquals(CommandStatus.UNSUPPORTED, result.status)
        assertEquals("cmd-1", result.commandId)
    }

    @Test
    fun `known command type is routed to its handler`() = runTest {
        val dispatcher = CommandDispatcher(handlers = listOf(EchoHandler("config.sync")))

        val result = dispatcher.dispatch(envelope("config.sync"))

        assertEquals(CommandStatus.DONE, result.status)
    }

    @Test
    fun `expired command returns expired`() = runTest {
        // issued at epoch 0, ttl 60s, but "now" is far in the future.
        val dispatcher = CommandDispatcher(
            handlers = listOf(EchoHandler("config.sync")),
            nowEpochSeconds = { 10_000_000_000L },
        )

        val result = dispatcher.dispatch(
            envelope("config.sync", ttlSeconds = 60, issuedAt = "1970-01-01T00:00:00Z"),
        )

        assertEquals(CommandStatus.EXPIRED, result.status)
    }

    @Test
    fun `non-expired ISO-8601 issuedAt dispatches normally`() = runTest {
        val dispatcher = CommandDispatcher(
            handlers = listOf(EchoHandler("device.lock")),
            nowEpochSeconds = { 1_704_067_230L }, // 30s after 2024-01-01T00:00:00Z
        )

        val result = dispatcher.dispatch(
            envelope("device.lock", ttlSeconds = 60, issuedAt = "2024-01-01T00:00:00Z"),
        )

        assertEquals(CommandStatus.DONE, result.status)
    }

    @Test
    fun `legacy numeric epoch-millis issuedAt is honored for expiry`() = runTest {
        val issuedMs = "1704067200000" // 2024-01-01T00:00:00Z
        val fresh = CommandDispatcher(
            handlers = listOf(EchoHandler("device.lock")),
            nowEpochSeconds = { 1_704_067_260L }, // exactly ttl (60s) -> not expired
        )
        val stale = CommandDispatcher(
            handlers = listOf(EchoHandler("device.lock")),
            nowEpochSeconds = { 1_704_067_261L }, // 61s > 60s -> expired
        )

        assertEquals(
            CommandStatus.DONE,
            fresh.dispatch(envelope("device.lock", ttlSeconds = 60, issuedAt = issuedMs)).status,
        )
        assertEquals(
            CommandStatus.EXPIRED,
            stale.dispatch(envelope("device.lock", ttlSeconds = 60, issuedAt = issuedMs)).status,
        )
    }

    @Test
    fun `malformed issuedAt fails open without throwing`() = runTest {
        val dispatcher = CommandDispatcher(
            handlers = listOf(EchoHandler("device.lock")),
            nowEpochSeconds = { 10_000_000_000L },
        )

        assertEquals(
            CommandStatus.DONE,
            dispatcher.dispatch(envelope("device.lock", ttlSeconds = 60, issuedAt = "not-a-date").copy(commandId = "m1")).status,
        )
        assertEquals(
            CommandStatus.DONE,
            dispatcher.dispatch(envelope("device.lock", ttlSeconds = 60, issuedAt = "   ").copy(commandId = "m2")).status,
        )
    }

    /** #222: only the configuration and another wipe run after an accepted wipe; the rest is reported not run. */
    @Test
    fun `runs no other command after a wipe is accepted and reports it not run, not failed`() = runTest {
        var wiping = false
        val ran = mutableListOf<String>()
        val wipe = object : CommandHandler {
            override val type = "device.wipe"
            override suspend fun handle(command: CommandEnvelope): CommandResult {
                wiping = true // as DeviceWipeHandler sets the hold just before the wipe call returns
                return CommandResults.done(command)
            }
        }
        val enter = object : CommandHandler {
            override val type = "kiosk.enter"
            override suspend fun handle(command: CommandEnvelope): CommandResult {
                ran += command.commandId
                return CommandResults.done(command)
            }
        }
        val dispatcher = CommandDispatcher(listOf(wipe, enter), wiping = { wiping })

        val wiped = dispatcher.dispatch(envelope("device.wipe").copy(commandId = "w"))
        val skipped = dispatcher.dispatch(envelope("kiosk.enter").copy(commandId = "k"))

        assertEquals(CommandStatus.DONE, wiped.status)
        assertEquals(CommandStatus.EXPIRED, skipped.status)
        assertEquals(CommandDispatcher.NOT_RUN_WIPING, skipped.detail)
        assertEquals(emptyList<String>(), ran)
    }

    /**
     * PR #227 review: the configuration still applies during the hold (the factory reset policy defers Block itself,
     * and the document is saved for the expiry's re-apply), and a repeat wipe of a lost device isn't refused.
     */
    @Test
    fun `config apply, policy apply and a repeat wipe still run during the hold`() = runTest {
        val types = listOf("config.apply", "policy.apply", "device.wipe")
        val dispatcher = CommandDispatcher(types.map(::EchoHandler), wiping = { true })

        val results = types.map { dispatcher.dispatch(envelope(it).copy(commandId = it)) }

        assertEquals(types.map { CommandStatus.DONE }, results.map { it.status })
    }

    /** A wipe that hasn't rebooted the device within the bound isn't coming: commands run again. */
    @Test
    fun `runs commands again once the wipe hold expires`() = runTest {
        var nowMs = 0L
        var expired = 0
        val hold = FactoryResetWipeHold(nowMs = { nowMs }, onExpired = { expired++ })
        val dispatcher = CommandDispatcher(listOf(EchoHandler("device.lock")), wiping = { hold.held })
        hold.hold()

        nowMs = FactoryResetWipeHold.MAX_HOLD_MS - 1
        val within = dispatcher.dispatch(envelope("device.lock").copy(commandId = "a"))
        nowMs = FactoryResetWipeHold.MAX_HOLD_MS
        val after = dispatcher.dispatch(envelope("device.lock").copy(commandId = "b"))

        assertEquals(CommandStatus.EXPIRED, within.status)
        assertEquals(CommandStatus.DONE, after.status)
        assertEquals(1, expired)
    }

    @Test
    fun `handler exception becomes failed`() = runTest {
        val throwing = object : CommandHandler {
            override val type = "boom"
            override suspend fun handle(command: CommandEnvelope): CommandResult =
                throw IllegalStateException("kaboom")
        }
        val dispatcher = CommandDispatcher(handlers = listOf(throwing))

        val result = dispatcher.dispatch(envelope("boom"))

        assertEquals(CommandStatus.FAILED, result.status)
        assertEquals("kaboom", result.detail)
    }

    /** A config.apply cancelled while it waits for the lock applied nothing: not "failed", nor "duplicate" later. */
    @Test
    fun `a cancelled handler is not reported and runs again when fetched again`() = runTest {
        var runs = 0
        val lock = CompletableDeferred<Unit>()
        val waiting = object : CommandHandler {
            override val type = "config.apply"
            override suspend fun handle(command: CommandEnvelope): CommandResult {
                runs++
                lock.await()
                return CommandResults.done(command)
            }
        }
        val dispatcher = CommandDispatcher(listOf(waiting))
        var cancelled: CommandResult? = null
        val checkIn = launch { cancelled = dispatcher.dispatch(envelope("config.apply")) }
        advanceUntilIdle()
        checkIn.cancel()
        advanceUntilIdle()
        lock.complete(Unit)

        val again = dispatcher.dispatch(envelope("config.apply"))

        assertNull(cancelled)
        assertEquals(CommandStatus.DONE, again.status)
        assertEquals(2, runs)
    }

    /** A handler's own timeout ends its command as failed: it is not a cancellation of the check-in. */
    @Test
    fun `a timeout inside a handler is that command's failure`() = runTest {
        val timingOut = object : CommandHandler {
            override val type = "slow"
            override suspend fun handle(command: CommandEnvelope): CommandResult =
                withTimeout(10) { awaitCancellation() }
        }
        val dispatcher = CommandDispatcher(listOf(timingOut))

        val result = dispatcher.dispatch(envelope("slow"))

        assertEquals(CommandStatus.FAILED, result.status)
    }

    /** The same in the rerun at the end of the batch: its failure is reported in place of the first result. */
    @Test
    fun `a timeout inside a rerun is that command's failure`() = runTest {
        val timingOut = object : CommandHandler {
            override val type = "config.apply"
            override suspend fun handle(command: CommandEnvelope): CommandResult = CommandResults.done(command)
            override suspend fun rerun(command: CommandEnvelope): CommandResult =
                withTimeout(10) { awaitCancellation() }
        }
        val dispatcher = CommandDispatcher(listOf(timingOut))
        dispatcher.dispatch(envelope("config.apply"))

        val result = dispatcher.rerun(envelope("config.apply"))

        assertEquals(CommandStatus.FAILED, result?.status)
    }
}
