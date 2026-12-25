package com.mdmesh.core.command

import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DispatcherIdempotencyTest {

    private val runs = AtomicInteger(0)
    private val dispatcher = CommandDispatcher(
        listOf(
            object : CommandHandler {
                override val type = "x.test"
                override suspend fun handle(command: CommandEnvelope): com.mdmesh.proto.CommandResult {
                    runs.incrementAndGet()
                    return CommandResults.done(command)
                }
            },
        ),
    )

    private fun command(id: String) = CommandEnvelope(commandId = id, issuedAt = "2026-01-01T00:00:00Z", type = "x.test")

    @Test
    fun runsHandlerOncePerCommandId() = runBlocking {
        val first = dispatcher.dispatch(command("42"))
        val second = dispatcher.dispatch(command("42"))

        assertEquals(1, runs.get())
        assertEquals(CommandStatus.DONE, first.status)
        assertEquals(CommandStatus.DONE, second.status)
        assertEquals("duplicate ignored", second.detail)
    }

    /** After a database restore the server's row ids start again; its command ids add the creation time (AgentResource). */
    @Test
    fun runsACommandWhoseRowIdARestoredServerUsedAgain() = runBlocking {
        dispatcher.dispatch(command("2-1796193787000"))
        val afterRestore = dispatcher.dispatch(command("2-1796197387000"))
        assertEquals(2, runs.get())
        assertEquals("the server matches the id as sent", "2-1796197387000", afterRestore.commandId)

        assertEquals("duplicate ignored", dispatcher.dispatch(command("2-1796197387000")).detail)
        assertEquals(2, runs.get())
    }
}
