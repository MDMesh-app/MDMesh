/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.core.config

import android.content.ComponentName
import android.content.Context
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.command.handlers.AppUninstallHandler
import com.mdmesh.core.install.InstallOutcome
import com.mdmesh.core.install.UninstallAppsHoldHealer
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeGuardDevice
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskGuard
import com.mdmesh.core.kiosk.LoggedRecords
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.testing.FakeRestrictionAccess
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.kiosk.OverlayReads
import com.mdmesh.policy.UserRestrictions
import com.mdmesh.policy.keyguard.KeyguardControl
import com.mdmesh.policy.keyguard.KeyguardPolicy
import com.mdmesh.policy.keyguard.KeyguardPolicyFactory
import com.mdmesh.policy.uninstallapps.SharedPrefsUninstallAppsHoldStore
import com.mdmesh.policy.uninstallapps.UninstallAppsHold
import com.mdmesh.policy.uninstallapps.UninstallAppsPolicy
import com.mdmesh.policy.uninstallapps.UninstallAppsPolicyFactory
import com.mdmesh.policy.unknownsources.InstallUnknownSourcesPolicy
import com.mdmesh.policy.unknownsources.InstallUnknownSourcesPolicyFactory
import com.mdmesh.policy.usbdata.UsbDataSignalingControl
import com.mdmesh.policy.usbdata.UsbDataSignalingPolicy
import com.mdmesh.policy.usbdata.UsbDataSignalingPolicyFactory
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandStatus
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfigApplierAppHardwareLockdownTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun uninstallCmd(pkg: String) = CommandEnvelope(
        commandId = "u1",
        issuedAt = "2026-01-01T00:00:00Z",
        type = "app.uninstall",
        payload = buildJsonObject { put("packageName", JsonPrimitive(pkg)) },
    )

    private fun plainKiosk() = KioskApplier(
        FakeController(KioskResult.Ok),
        InMemoryKioskStateStore(),
        FakeHome(),
        ComponentName("com.mdmesh.agent", "b"),
    ) { false }

    private fun kioskGuardRig(
        d: FakeGuardDevice,
        store: InMemoryConfigStateStore,
        isLocked: () -> Boolean,
    ): ConfigApplier {
        val guard = KioskGuard(
            d,
            LoggedRecords(d),
            "com.mdmesh.agent",
            overlays = OverlayReads.None,
            installUnknownSourcesSetting = {
                (store.delivered ?: store.load())?.policies?.get(InstallUnknownSourcesPolicy.CAPABILITY_KEY)
            },
            onUnknownSourcesReleased = store::markStale,
            isLockTaskActive = isLocked,
        )
        val kiosk = KioskApplier(
            FakeController(KioskResult.Ok),
            InMemoryKioskStateStore(),
            FakeHome(),
            ComponentName("com.mdmesh.agent", "b"),
            guard = guard,
            isLockTaskActive = isLocked,
        )
        val policy = requireNotNull(
            InstallUnknownSourcesPolicyFactory.create(
                FakeRestrictionAccess(true),
                guard.unknownSourcesHold,
                sdkInt = 31,
            ),
        )
        return ConfigApplier(
            fixedToggles(InstallUnknownSourcesPolicy.CAPABILITY_KEY to policy),
            kiosk,
            {},
            store,
            setPowerMode = {},
        )
    }

    @Test
    fun `kiosk armed defers installUnknownSources Allow and marks store stale on disarm`() = runTest {
        val d = FakeGuardDevice(apps = mutableMapOf("com.a" to emptyList()))
        val store = InMemoryConfigStateStore()
        var locked = false
        val applier = kioskGuardRig(d, store) { locked }

        val kioskPayload = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val enterResult = applier.apply(
            ConfigApplyPayload(
                revision = "r1",
                policies = mapOf(InstallUnknownSourcesPolicy.CAPABILITY_KEY to true),
                kiosk = kioskPayload,
            ),
        )
        locked = true
        assertTrue(
            "entering kiosk with installUnknownSources=true reports deferred",
            enterResult.outcomes["policies.installUnknownSources"].orEmpty().startsWith("deferred"),
        )
        assertTrue(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES in d.restrictions)

        val marksBefore = store.staleMarks
        locked = false
        val exitResult = applier.apply(
            ConfigApplyPayload(
                revision = "r2",
                policies = mapOf(InstallUnknownSourcesPolicy.CAPABILITY_KEY to true),
                kiosk = null,
            ),
        )
        assertEquals(ConfigOutcome.APPLIED, exitResult.outcomes["policies.installUnknownSources"])
        assertFalse(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES in d.restrictions)
        assertTrue("disarm released deferred hold and marked store stale", store.staleMarks > marksBefore)
    }

    @Test
    fun `AppUninstallHandler lifts DISALLOW_UNINSTALL_APPS without holding ConfigApplier mutex and restores after`() =
        runTest {
            val store = InMemoryConfigStateStore()
            val restrictions = FakeRestrictionAccess(deviceOwner = true)
            val holdStore = SharedPrefsUninstallAppsHoldStore(context)
            val hold = UninstallAppsHold(holdStore, bootId = { 1L }, nowMs = { 10_000L })
            val policy = requireNotNull(UninstallAppsPolicyFactory.create(restrictions, hold, sdkInt = 31))
            val applier = ConfigApplier(
                fixedToggles(UninstallAppsPolicy.CAPABILITY_KEY to policy),
                plainKiosk(),
                {},
                store,
                setPowerMode = {},
            )

            val r1 = applier.apply(
                ConfigApplyPayload(revision = "r1", policies = mapOf(UninstallAppsPolicy.CAPABILITY_KEY to false)),
            )
            assertEquals(ConfigOutcome.APPLIED, r1.outcomes["policies.uninstallApps"])
            assertTrue(restrictions.hasRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS))

            val uninstallStarted = CompletableDeferred<Unit>()
            val allowUninstallFinish = CompletableDeferred<Unit>()
            val handler = AppUninstallHandler(
                uninstall = {
                    assertFalse(restrictions.hasRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS))
                    uninstallStarted.complete(Unit)
                    allowUninstallFinish.await()
                    InstallOutcome.Success
                },
                hold = hold,
                restrictions = restrictions,
                configuredUninstallApps = {
                    (store.delivered ?: store.load())?.policies?.get(UninstallAppsPolicy.CAPABILITY_KEY)
                },
                markConfigStale = store::markStale,
                exclusive = { block -> applier.exclusive(block) },
            )

            val uninstallJob = async { handler.handle(uninstallCmd("com.target.app")) }
            uninstallStarted.await()

            // Concurrent config.apply proves ConfigApplier.mutex is NOT held during uninstall.
            val marksBefore = store.staleMarks
            val midApply = applier.apply(
                ConfigApplyPayload(revision = "r2", policies = mapOf(UninstallAppsPolicy.CAPABILITY_KEY to false)),
            )
            assertTrue(midApply.outcomes["policies.uninstallApps"].orEmpty().startsWith("deferred"))
            assertFalse(restrictions.hasRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS))

            allowUninstallFinish.complete(Unit)
            assertEquals(CommandStatus.DONE, uninstallJob.await().status)
            assertTrue(restrictions.hasRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS))
            assertNull(holdStore.saved)
            assertTrue(store.staleMarks > marksBefore)
        }

    @Test
    fun `AppUninstallHandler restores DISALLOW_UNINSTALL_APPS even when uninstall throws`() = runTest {
        val restrictions = FakeRestrictionAccess(deviceOwner = true)
        restrictions.addRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS)
        val holdStore = SharedPrefsUninstallAppsHoldStore(context)
        val hold = UninstallAppsHold(holdStore, bootId = { 1L }, nowMs = { 10_000L })
        val handler = AppUninstallHandler(
            uninstall = { error("PackageInstaller exploded") },
            hold = hold,
            restrictions = restrictions,
            configuredUninstallApps = { false },
        )

        val thrown = runCatching { handler.handle(uninstallCmd("com.target.app")) }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
        assertTrue(
            "DISALLOW_UNINSTALL_APPS restored in finally",
            restrictions.hasRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS),
        )
        assertNull("persisted hold cleared after failure", holdStore.saved)
    }

    @Test
    fun `UninstallAppsHoldHealer restores DISALLOW_UNINSTALL_APPS after simulated process death`() = runTest {
        val restrictions = FakeRestrictionAccess(deviceOwner = true)
        val holdStore = SharedPrefsUninstallAppsHoldStore(context)

        // Process 1 started uninstall, persisted hold, lifted restriction, and died before releasing.
        val deadProcessHold = UninstallAppsHold(holdStore, bootId = { 5L }, nowMs = { 20_000L })
        deadProcessHold.hold(wasBlocked = true)
        restrictions.clearRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS)

        // Process 2 boots with a fresh UninstallAppsHold backed by the same SharedPreferences store.
        val restartedHold = UninstallAppsHold(holdStore, bootId = { 5L }, nowMs = { 25_000L })
        val store = InMemoryConfigStateStore()
        val healer = UninstallAppsHoldHealer(
            hold = restartedHold,
            restrictions = restrictions,
            configuredUninstallApps = { false },
            markConfigStale = store::markStale,
        )

        assertTrue("stale hold detected and healed", healer.healIfStale())
        assertTrue(
            "DISALLOW_UNINSTALL_APPS restored by startup healer",
            restrictions.hasRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS),
        )
        assertNull("persisted hold cleared", holdStore.saved)
        assertEquals(1L, store.staleMarks)
        assertFalse("second call is a no-op", healer.healIfStale())
    }

    @Test
    fun `keyguard defers when secure without blocking save and usbDataSignaling applies and releases`() = runTest {
        val store = InMemoryConfigStateStore()
        val kiosk = plainKiosk()
            var usbEnabled = true
            val usbControl = object : UsbDataSignalingControl {
                override fun isDeviceOwner() = true
                override fun canBeDisabled() = true
                override fun isEnabled() = usbEnabled
                override fun setEnabled(enabled: Boolean) { usbEnabled = enabled }
            }
            var deviceSecure = true
            val keyguardWrites = mutableListOf<Boolean>()
            val keyguardControl = object : KeyguardControl {
                override fun isDeviceOwner() = true
                override fun isDeviceSecure() = deviceSecure
                override fun setKeyguardDisabled(disabled: Boolean): Boolean {
                    keyguardWrites += disabled
                    return !(disabled && deviceSecure)
                }
            }
            val usbPolicy = requireNotNull(UsbDataSignalingPolicyFactory.create(usbControl, sdkInt = 31))
            val keyguardPolicy = requireNotNull(KeyguardPolicyFactory.create(keyguardControl, sdkInt = 31))
            val applier = ConfigApplier(
                fixedToggles(
                    UsbDataSignalingPolicy.CAPABILITY_KEY to usbPolicy,
                    KeyguardPolicy.CAPABILITY_KEY to keyguardPolicy,
                ),
                kiosk,
                {},
                store,
                setPowerMode = {},
            )

            val r1 = applier.apply(
                ConfigApplyPayload(
                    revision = "r1",
                    policies = mapOf(
                        UsbDataSignalingPolicy.CAPABILITY_KEY to false,
                        KeyguardPolicy.CAPABILITY_KEY to false,
                    ),
                ),
            )
            assertEquals(ConfigOutcome.APPLIED, r1.outcomes["policies.usbDataSignaling"])
            assertFalse(usbEnabled)
            assertTrue(
                "keyguard is deferred when device has a secure lock",
                r1.outcomes["policies.keyguard"].orEmpty().startsWith("deferred"),
            )
            assertEquals("deferred outcome does not block saving revision", "r1", store.load()?.revision)

            // Unlock / remove secure lock and re-apply.
            deviceSecure = false
            val r2 = applier.apply(
                ConfigApplyPayload(
                    revision = "r2",
                    policies = mapOf(KeyguardPolicy.CAPABILITY_KEY to false),
                ),
            )
            assertEquals(ConfigOutcome.APPLIED, r2.outcomes["policies.keyguard"])
            assertTrue("usbDataSignaling released back to enabled when unmanaged", usbEnabled)
            assertEquals(listOf(true), keyguardWrites)

            // Release keyguard back to unmanaged -> setKeyguardDisabled(false).
            val r3 = applier.apply(ConfigApplyPayload(revision = "r3", policies = emptyMap()))
            assertTrue(ConfigApplier.succeeded(r3))
            assertEquals(listOf(true, false), keyguardWrites)
        }
}
