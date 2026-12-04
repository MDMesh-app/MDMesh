package com.mdmesh.core.command

import com.mdmesh.core.command.handlers.DeviceRebootHandler
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.CommandStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceRebootHandlerTest {

    private val command = CommandEnvelope(
        commandId = "c1",
        issuedAt = "2026-01-01T00:00:00Z",
        type = "device.reboot",
    )

    private val saved = mutableListOf<CommandResult>()

    private fun handler(isDeviceOwner: Boolean = true, call: () -> Unit) =
        DeviceRebootHandler(DeviceReboot(isDeviceOwner = { isDeviceOwner }, call = call), save = { saved += it })

    @Test
    fun `saves done before the reboot call, on the caller's thread, and returns that result`() = runTest {
        var savedAtCall: List<CommandResult>? = null
        var callThread: Thread? = null
        val result = handler {
            savedAtCall = saved.toList()
            callThread = Thread.currentThread()
        }.handle(command)

        val rebooting = saved.single()
        assertEquals(CommandStatus.DONE, rebooting.status)
        assertEquals("rebooting", rebooting.detail)
        assertEquals("on disk before the call", listOf(rebooting), savedAtCall)
        assertSame(rebooting, result)
        assertSame(Thread.currentThread(), callThread)
    }

    @Test
    fun `a refusal during a call replaces done with failed in plain words`() = runTest {
        val result = handler { throw IllegalStateException("Cannot be called with ongoing call on the device") }
            .handle(command)

        assertEquals(listOf(CommandStatus.DONE, CommandStatus.FAILED), saved.map { it.status })
        assertSame(saved.last(), result)
        assertEquals("Android refused to reboot now, for example because a phone call is in progress.", result.detail)
    }

    @Test
    fun `any other failure keeps its own message`() = runTest {
        val result = handler { throw SecurityException("not admin") }.handle(command)

        assertEquals(CommandStatus.FAILED, result.status)
        assertEquals("not admin", result.detail)
        assertSame(saved.last(), result)
    }

    @Test
    fun `without Device Owner it is unsupported and saves nothing`() = runTest {
        var called = false
        val result = handler(isDeviceOwner = false) { called = true }.handle(command)

        assertEquals(CommandStatus.UNSUPPORTED, result.status)
        assertFalse(called)
        assertTrue(saved.isEmpty())
    }
}
