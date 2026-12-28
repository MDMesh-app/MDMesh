/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.keyguard

import com.mdmesh.policy.PolicyOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyguardPolicyTest {

    private class FakeControl(
        var deviceOwner: Boolean = true,
        var secure: Boolean = false,
        var acceptWrite: Boolean = true,
        var throwOnWrite: Exception? = null,
        var flipSecureOnDisable: Boolean = false,
    ) : KeyguardControl {
        val writes = mutableListOf<Boolean>()
        override fun isDeviceOwner(): Boolean = deviceOwner
        override fun isDeviceSecure(): Boolean = secure
        override fun setKeyguardDisabled(disabled: Boolean): Boolean {
            throwOnWrite?.let { throw it }
            writes += disabled
            if (disabled && flipSecureOnDisable) {
                secure = true
                return false
            }
            return acceptWrite && !(disabled && secure)
        }
    }

    @Test
    fun `non Device Owner returns null from factory`() {
        assertNull(KeyguardPolicyFactory.create(FakeControl(deviceOwner = false), sdkInt = 31))
        assertNull(KeyguardPolicyFactory.create(null, sdkInt = 31))
    }

    @Test
    fun `disables lock screen when unsecured and re-enables on Allow or release`() {
        val control = FakeControl(secure = false)
        val policy = requireNotNull(KeyguardPolicyFactory.create(control, sdkInt = 28))

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
        assertEquals(listOf(true), control.writes)

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(true))
        assertEquals(listOf(true, false), control.writes)

        assertEquals(PolicyOutcome.Applied, policy.release())
        assertEquals(listOf(true, false, false), control.writes)
    }

    @Test
    fun `returns Deferred not Failed when device has a secure screen lock`() {
        val control = FakeControl(secure = true)
        val policy = requireNotNull(KeyguardPolicyFactory.create(control, sdkInt = 31))

        assertEquals(PolicyOutcome.Deferred(KeyguardPolicy.DEVICE_SECURE), policy.setEnabled(false))
        assertTrue("does not issue a doomed DPM write when already secure", control.writes.isEmpty())

        // Allow and release still succeed cleanly even on a secured device.
        assertEquals(PolicyOutcome.Applied, policy.setEnabled(true))
        assertEquals(listOf(false), control.writes)
    }

    @Test
    fun `race where screen lock is set right before DPM write returns Deferred`() {
        val control = FakeControl(secure = false, flipSecureOnDisable = true)
        val policy = requireNotNull(KeyguardPolicyFactory.create(control, sdkInt = 31))

        assertEquals(PolicyOutcome.Deferred(KeyguardPolicy.DEVICE_SECURE), policy.setEnabled(false))
        assertEquals(listOf(true), control.writes)
    }

    @Test
    fun `refusal on an unsecured device or exception reports Failed`() {
        val refused = FakeControl(secure = false, acceptWrite = false)
        val policy = requireNotNull(KeyguardPolicyFactory.create(refused, sdkInt = 31))
        assertTrue(policy.setEnabled(false) is PolicyOutcome.Failed)
        assertTrue(policy.setEnabled(true) is PolicyOutcome.Failed)

        val throwing = FakeControl(throwOnWrite = SecurityException("no admin"))
        val throwingPolicy = requireNotNull(KeyguardPolicyFactory.create(throwing, sdkInt = 31))
        assertTrue(throwingPolicy.setEnabled(false) is PolicyOutcome.Failed)
    }
}
