package com.mdmesh.core.command

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceRebootTest {

    @Test
    fun `without Device Owner nothing runs`() {
        val ran = mutableListOf<String>()
        val reboot = DeviceReboot(isDeviceOwner = { false }, call = { ran += "call" })

        val outcome = reboot.reboot(before = { ran += "before" })

        assertEquals(DeviceReboot.Outcome.NotDeviceOwner, outcome)
        assertTrue(ran.isEmpty())
    }

    @Test
    fun `before runs first, then the call, on the caller's thread`() {
        // Inline on purpose: the command path holds the check-in until the process dies, so no check-in can claim a
        // command mid-shutdown. Any thread or executor fails this.
        val ran = mutableListOf<String>()
        var callThread: Thread? = null
        val outcome = DeviceReboot(isDeviceOwner = { true }, call = {
            ran += "call"
            callThread = Thread.currentThread()
        }).reboot(before = { ran += "before" })

        assertEquals(DeviceReboot.Outcome.Rebooting, outcome)
        assertEquals(listOf("before", "call"), ran)
        assertSame(Thread.currentThread(), callThread)
    }

    @Test
    fun `a call that throws fails with that cause`() {
        val inCall = IllegalStateException("Cannot be called with ongoing call on the device")
        val other = SecurityException("not admin")

        for (cause in listOf(inCall, other)) {
            val outcome = DeviceReboot(isDeviceOwner = { true }, call = { throw cause }).reboot(before = {})
            assertEquals(DeviceReboot.Outcome.Failed(cause), outcome)
        }
    }
}
