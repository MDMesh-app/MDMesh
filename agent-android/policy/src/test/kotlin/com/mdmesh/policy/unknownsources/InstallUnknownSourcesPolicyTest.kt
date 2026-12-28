/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.unknownsources

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.UserRestrictions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallUnknownSourcesPolicyTest {

    private class FakeAccess(
        var deviceOwner: Boolean = true,
        val active: MutableSet<String> = mutableSetOf(),
        val sticky: MutableSet<String> = mutableSetOf(),
        var ignoreAdds: Boolean = false,
        var throwOnWrite: Exception? = null,
    ) : RestrictionAccess {
        override fun isDeviceOwner(): Boolean = deviceOwner
        override fun addRestriction(key: String) {
            throwOnWrite?.let { throw it }
            if (!ignoreAdds) active += key
        }
        override fun clearRestriction(key: String) {
            throwOnWrite?.let { throw it }
            active -= key
        }
        override fun holdsRestriction(key: String): Boolean = key in active
        override fun hasRestriction(key: String): Boolean = key in active || key in sticky
    }

    @Test
    fun `API 27 and 28 use per-user DISALLOW_INSTALL_UNKNOWN_SOURCES`() {
        for (sdk in listOf(24, 27, 28)) {
            val access = FakeAccess()
            val policy = requireNotNull(InstallUnknownSourcesPolicyFactory.create(access, sdkInt = sdk))
            assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
            assertTrue(
                "sdk=$sdk sets per-user restriction",
                UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES in access.active,
            )
            assertFalse(
                "sdk=$sdk does not set global restriction",
                UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY in access.active,
            )
            assertEquals(PolicyOutcome.Applied, policy.setEnabled(true))
            assertFalse(UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES in access.active)
        }
    }

    @Test
    fun `API 29 and 31 use DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY`() {
        for (sdk in listOf(29, 31, 35)) {
            val access = FakeAccess()
            val policy = requireNotNull(InstallUnknownSourcesPolicyFactory.create(access, sdkInt = sdk))
            assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
            assertTrue(
                "sdk=$sdk sets global restriction",
                UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY in access.active,
            )
            assertFalse(
                "sdk=$sdk does not set per-user restriction",
                UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES in access.active,
            )
            assertEquals(PolicyOutcome.Applied, policy.release())
            assertFalse(UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY in access.active)
        }
    }

    @Test
    fun `non Device Owner returns null from factory`() {
        assertNull(InstallUnknownSourcesPolicyFactory.create(FakeAccess(deviceOwner = false), sdkInt = 31))
    }

    @Test
    fun `readback mismatch reports Deferred and write exception reports Failed`() {
        val sticky = FakeAccess(sticky = mutableSetOf(UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY))
        val policy = requireNotNull(InstallUnknownSourcesPolicyFactory.create(sticky, sdkInt = 31))
        assertTrue(policy.setEnabled(true) is PolicyOutcome.Deferred)

        val ignored = FakeAccess(ignoreAdds = true)
        val ignoredPolicy = requireNotNull(InstallUnknownSourcesPolicyFactory.create(ignored, sdkInt = 31))
        assertTrue(ignoredPolicy.setEnabled(false) is PolicyOutcome.Deferred)

        val failing = FakeAccess(throwOnWrite = SecurityException("no admin"))
        val failingPolicy = requireNotNull(InstallUnknownSourcesPolicyFactory.create(failing, sdkInt = 31))
        assertTrue(failingPolicy.setEnabled(false) is PolicyOutcome.Failed)
    }

    @Test
    fun `kiosk hold defers Allow and release while still applying Block`() {
        val access = FakeAccess()
        var held = true
        var kept = true
        val remembered = mutableListOf<Boolean>()
        val hold = object : UnknownSourcesKioskHold {
            override fun held(): Boolean = held
            override fun remember(blocked: Boolean): Boolean {
                remembered += blocked
                return kept
            }
        }
        val policy = requireNotNull(InstallUnknownSourcesPolicyFactory.create(access, hold, sdkInt = 31))
        assertNotNull(policy)

        assertEquals(PolicyOutcome.Deferred(KioskHeldInstallUnknownSourcesPolicy.IN_KIOSK), policy.setEnabled(true))
        assertEquals(listOf(false), remembered)

        assertEquals(PolicyOutcome.Deferred(KioskHeldInstallUnknownSourcesPolicy.IN_KIOSK), policy.release())
        assertEquals(listOf(false, false), remembered)

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
        assertTrue(UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY in access.active)
        assertEquals(listOf(false, false, true), remembered)

        // When guard cannot persist the remembered setting, policy fails closed rather than dropping it.
        kept = false
        assertEquals(PolicyOutcome.Failed(KioskHeldInstallUnknownSourcesPolicy.NOT_KEPT), policy.setEnabled(true))

        // Once kiosk ends, Allow applies directly.
        held = false
        kept = true
        assertEquals(PolicyOutcome.Applied, policy.setEnabled(true))
        assertFalse(UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY in access.active)
    }
}
