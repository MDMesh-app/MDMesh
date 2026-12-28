/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.uninstallapps

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.UserRestrictions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UninstallAppsPolicyTest {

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
    fun `blocks and allows via DISALLOW_UNINSTALL_APPS and releases cleanly`() {
        val access = FakeAccess()
        val policy = requireNotNull(UninstallAppsPolicyFactory.create(access, sdkInt = 28))

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
        assertTrue(UserRestrictions.DISALLOW_UNINSTALL_APPS in access.active)

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(true))
        assertFalse(UserRestrictions.DISALLOW_UNINSTALL_APPS in access.active)

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
        assertEquals(PolicyOutcome.Applied, policy.release())
        assertFalse(UserRestrictions.DISALLOW_UNINSTALL_APPS in access.active)
    }

    @Test
    fun `non Device Owner returns null from factory`() {
        assertNull(UninstallAppsPolicyFactory.create(FakeAccess(deviceOwner = false), sdkInt = 31))
    }

    @Test
    fun `readback mismatch reports Deferred and write exception reports Failed`() {
        val sticky = FakeAccess(sticky = mutableSetOf(UserRestrictions.DISALLOW_UNINSTALL_APPS))
        val policy = requireNotNull(UninstallAppsPolicyFactory.create(sticky, sdkInt = 31))
        assertTrue(policy.setEnabled(true) is PolicyOutcome.Deferred)

        val ignored = FakeAccess(ignoreAdds = true)
        val ignoredPolicy = requireNotNull(UninstallAppsPolicyFactory.create(ignored, sdkInt = 31))
        assertTrue(ignoredPolicy.setEnabled(false) is PolicyOutcome.Deferred)

        val failing = FakeAccess(throwOnWrite = IllegalStateException("boom"))
        val failingPolicy = requireNotNull(UninstallAppsPolicyFactory.create(failing, sdkInt = 31))
        assertTrue(failingPolicy.setEnabled(false) is PolicyOutcome.Failed)
    }

    @Test
    fun `UninstallAppsHold defers Block while held and preserves wasBlocked on release`() {
        val store = InMemoryUninstallAppsHoldStore()
        val hold = UninstallAppsHold(store, bootId = { 7L }, nowMs = { 1_000L })
        val access = FakeAccess()
        val policy = requireNotNull(UninstallAppsPolicyFactory.create(access, hold, sdkInt = 31))

        assertFalse(hold.held)
        hold.hold(wasBlocked = true)
        assertTrue(hold.held)
        assertNotNull(store.saved)
        assertEquals(true, store.saved?.wasBlocked)

        // While held, Block is deferred without touching DISALLOW_UNINSTALL_APPS.
        assertEquals(PolicyOutcome.Deferred(HeldUninstallAppsPolicy.UNINSTALLING), policy.setEnabled(false))
        assertFalse(UserRestrictions.DISALLOW_UNINSTALL_APPS in access.active)

        val released = hold.release()
        assertTrue(released.ended)
        assertTrue(released.wasDeferred)
        assertTrue(released.wasBlocked)
        assertFalse(hold.held)
        assertNull(store.saved)

        // Once released, Block applies cleanly.
        assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
        assertTrue(UserRestrictions.DISALLOW_UNINSTALL_APPS in access.active)
    }

    @Test
    fun `Allow and release while held clear wasBlocked and deferredWhileHeld in memory and on disk`() {
        val store = InMemoryUninstallAppsHoldStore()
        val hold = UninstallAppsHold(store, bootId = { 7L }, nowMs = { 1_000L })
        val access = FakeAccess()
        val policy = requireNotNull(UninstallAppsPolicyFactory.create(access, hold, sdkInt = 31))

        hold.hold(wasBlocked = true)
        assertEquals(PolicyOutcome.Deferred(HeldUninstallAppsPolicy.UNINSTALLING), policy.setEnabled(false))
        assertEquals(PolicyOutcome.Applied, policy.release())
        assertEquals(false, store.saved?.wasBlocked)

        val released = hold.release()
        assertTrue(released.ended)
        assertFalse("release while held cleared deferred flag", released.wasDeferred)
        assertFalse("release while held cleared wasBlocked", released.wasBlocked)

        // Also verify setEnabled(true) clears a pending stale hold from a crashed process.
        val crashedHold = UninstallAppsHold(store, bootId = { 7L }, nowMs = { 2_000L })
        crashedHold.hold(wasBlocked = true)
        val afterRestart = UninstallAppsHold(store, bootId = { 7L }, nowMs = { 3_000L })
        val restartedPolicy = requireNotNull(UninstallAppsPolicyFactory.create(access, afterRestart, sdkInt = 31))
        assertEquals(PolicyOutcome.Applied, restartedPolicy.setEnabled(true))
        assertEquals(false, store.saved?.wasBlocked)
        assertEquals(false, afterRestart.consumeStaleHold()?.wasBlocked)
    }

    @Test
    fun `process restart finds stale hold on disk and consumes it once`() {
        val store = InMemoryUninstallAppsHoldStore()
        var boot = 3L
        var now = 5_000L

        // Process 1 starts an uninstall and crashes before calling release().
        val process1 = UninstallAppsHold(store, bootId = { boot }, nowMs = { now })
        process1.hold(wasBlocked = true)
        // Active process cannot consume its own in-flight hold.
        assertNull(process1.consumeStaleHold())

        // Process 2 starts on the same boot: sees persisted hold as held and can consume it as stale.
        val process2 = UninstallAppsHold(store, bootId = { boot }, nowMs = { now + 2_000L })
        assertTrue(process2.held)
        val stale = process2.consumeStaleHold()
        assertNotNull(stale)
        assertEquals(true, stale?.wasBlocked)
        assertFalse(process2.held)
        assertNull(store.saved)
        assertNull(process2.consumeStaleHold())

        // After a reboot (boot count increments), stale hold is also consumable even though held() stops blocking.
        val beforeReboot = UninstallAppsHold(store, bootId = { boot }, nowMs = { now })
        beforeReboot.hold(wasBlocked = true)
        boot = 4L
        val afterReboot = UninstallAppsHold(store, bootId = { boot }, nowMs = { 500L })
        val rebootStale = afterReboot.consumeStaleHold()
        assertNotNull(rebootStale)
        assertEquals(true, rebootStale?.wasBlocked)
    }

    @Test
    fun `stale hold expires automatically after MAX_HOLD_MS`() {
        val store = InMemoryUninstallAppsHoldStore()
        var now = 10_000L
        val process1 = UninstallAppsHold(store, bootId = { 1L }, nowMs = { now })
        process1.hold(wasBlocked = true)

        val process2 = UninstallAppsHold(store, bootId = { 1L }, nowMs = { now })
        assertTrue(process2.held)
        now += UninstallAppsHold.MAX_HOLD_MS
        assertFalse(process2.held)
        assertNull(store.saved)
    }
}
