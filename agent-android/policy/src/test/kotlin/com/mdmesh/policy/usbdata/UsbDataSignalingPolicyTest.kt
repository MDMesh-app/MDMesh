/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.usbdata

import com.mdmesh.policy.PolicyOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbDataSignalingPolicyTest {

    private class FakeControl(
        var deviceOwner: Boolean = true,
        var halSupported: Boolean = true,
        var currentEnabled: Boolean = true,
        var ignoreWrites: Boolean = false,
        var throwOnWrite: Exception? = null,
    ) : UsbDataSignalingControl {
        val writes = mutableListOf<Boolean>()
        override fun isDeviceOwner(): Boolean = deviceOwner
        override fun canBeDisabled(): Boolean = halSupported
        override fun isEnabled(): Boolean = currentEnabled
        override fun setEnabled(enabled: Boolean) {
            throwOnWrite?.let { throw it }
            writes += enabled
            if (!ignoreWrites) currentEnabled = enabled
        }
    }

    @Test
    fun `unsupported below API 31 or when HAL cannot disable USB data signaling`() {
        assertNull(UsbDataSignalingPolicyFactory.create(FakeControl(), sdkInt = 28))
        assertNull(UsbDataSignalingPolicyFactory.create(FakeControl(), sdkInt = 30))
        assertNull(UsbDataSignalingPolicyFactory.create(FakeControl(halSupported = false), sdkInt = 31))
        assertNull(UsbDataSignalingPolicyFactory.create(FakeControl(deviceOwner = false), sdkInt = 31))

        // Direct setEnabled / release on an unsupported device still returns Unsupported rather than crashing.
        val api30 = UsbDataSignalingPolicy(FakeControl(), sdkInt = 30)
        assertEquals(PolicyOutcome.Unsupported, api30.setEnabled(false))
        assertEquals(PolicyOutcome.Unsupported, api30.release())

        val noHal = UsbDataSignalingPolicy(FakeControl(halSupported = false), sdkInt = 31)
        assertEquals(PolicyOutcome.Unsupported, noHal.setEnabled(false))
        assertEquals(PolicyOutcome.Unsupported, noHal.release())
    }

    @Test
    fun `disables and re-enables on API 31+ with readback verification`() {
        val control = FakeControl()
        val policy = requireNotNull(UsbDataSignalingPolicyFactory.create(control, sdkInt = 31))

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
        assertFalse(control.currentEnabled)
        assertEquals(listOf(false), control.writes)

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(true))
        assertTrue(control.currentEnabled)
        assertEquals(listOf(false, true), control.writes)
    }

    @Test
    fun `release re-enables only when disabled and verifies readback`() {
        val control = FakeControl(currentEnabled = false)
        val policy = requireNotNull(UsbDataSignalingPolicyFactory.create(control, sdkInt = 31))

        assertEquals(PolicyOutcome.Applied, policy.release())
        assertTrue(control.currentEnabled)
        assertEquals(listOf(true), control.writes)

        // Already enabled: no redundant write.
        assertEquals(PolicyOutcome.Applied, policy.release())
        assertEquals(listOf(true), control.writes)
    }

    @Test
    fun `readback mismatch or write exception reports Failed`() {
        val stuck = FakeControl(currentEnabled = true, ignoreWrites = true)
        val policy = requireNotNull(UsbDataSignalingPolicyFactory.create(stuck, sdkInt = 31))
        assertTrue(policy.setEnabled(false) is PolicyOutcome.Failed)

        val stuckDisabled = FakeControl(currentEnabled = false, ignoreWrites = true)
        val releasePolicy = requireNotNull(UsbDataSignalingPolicyFactory.create(stuckDisabled, sdkInt = 31))
        assertTrue(releasePolicy.release() is PolicyOutcome.Failed)

        val throwing = FakeControl(throwOnWrite = IllegalStateException("HAL error"))
        val throwingPolicy = requireNotNull(UsbDataSignalingPolicyFactory.create(throwing, sdkInt = 31))
        assertTrue(throwingPolicy.setEnabled(false) is PolicyOutcome.Failed)
    }
}
