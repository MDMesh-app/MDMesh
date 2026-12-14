package com.mdmesh.core.command

import android.os.DeadSystemException
import android.os.RemoteException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) // the real android.os exceptions
@Config(sdk = [35])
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
        val notAdmin = SecurityException("not admin")
        val binder = RuntimeException(RemoteException("binder reply failed")) // rethrowFromSystemServer, not a death
        val other = RuntimeException("unexpected")

        for (cause in listOf(inCall, notAdmin, binder, other)) {
            val outcome = DeviceReboot(isDeviceOwner = { true }, call = { throw cause }).reboot(before = {})
            assertEquals(DeviceReboot.Outcome.Failed(cause), outcome)
        }
    }

    @Test
    fun `system_server dying during the call keeps the reboot`() {
        // What DevicePolicyManager.reboot throws then (RemoteException.rethrowFromSystemServer): up to API 32 a
        // RuntimeException(DeadSystemException), from 33 the hidden DeadSystemRuntimeException.
        val api32 = RuntimeException(DeadSystemException())
        val api33 = Class.forName("android.os.DeadSystemRuntimeException").getDeclaredConstructor().newInstance()

        for (cause in listOf(api32, api33 as RuntimeException)) {
            val outcome = DeviceReboot(isDeviceOwner = { true }, call = { throw cause }).reboot(before = {})
            assertEquals(DeviceReboot.Outcome.Rebooting, outcome)
        }
    }
}
