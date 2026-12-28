/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.core.config

import android.content.ComponentName
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.testing.FakeRestrictionAccess
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.UserRestrictions
import com.mdmesh.policy.usbdebugging.UsbDebuggingPolicy
import com.mdmesh.policy.usbdebugging.UsbDebuggingSettings
import com.mdmesh.proto.ConfigApplyPayload
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Integration tests for `usbDebugging` release-on-unmanage behavior through [ConfigApplier]. */
class ConfigApplierUsbDebuggingTest {
    private val home = ComponentName("com.mdmesh.agent", "com.mdmesh.agent.KioskHomeAlias")

    private class InMemoryUsbDebuggingEnv(initialAdb: Int = 0, initialWifi: Int = 0) {
        val globals = mutableMapOf(
            UsbDebuggingPolicy.ADB_ENABLED to initialAdb,
            UsbDebuggingPolicy.ADB_WIFI_ENABLED to initialWifi,
        )
        val writes = mutableListOf<Pair<String, String>>()
        val inner = FakeRestrictionAccess()

        val restrictions: RestrictionAccess = object : RestrictionAccess by inner {
            override fun addRestriction(key: String) {
                inner.addRestriction(key)
                if (key == UserRestrictions.DISALLOW_DEBUGGING_FEATURES) {
                    globals[UsbDebuggingPolicy.ADB_ENABLED] = 0
                    globals[UsbDebuggingPolicy.ADB_WIFI_ENABLED] = 0
                }
            }
        }

        val settings = object : UsbDebuggingSettings {
            override fun getGlobalInt(name: String): Int? = globals[name]
            override fun setGlobalSetting(name: String, value: String) {
                writes += name to value
                globals[name] = value.toInt()
            }
        }
    }

    private fun applier(env: InMemoryUsbDebuggingEnv, sdkInt: Int = 34): ConfigApplier {
        val policy = UsbDebuggingPolicy(env.restrictions, env.settings, sdkInt = sdkInt)
        return ConfigApplier(
            fixedToggles(UsbDebuggingPolicy.CAPABILITY_KEY to policy),
            KioskApplier(FakeController(KioskResult.Ok), InMemoryKioskStateStore(), FakeHome(), home) { false },
            setLocationMode = {},
            store = InMemoryConfigStateStore(),
            setPowerMode = {},
        )
    }

    @Test fun `never-managed device leaves existing ADB enabled untouched`() = runTest {
        val env = InMemoryUsbDebuggingEnv(initialAdb = 1, initialWifi = 1)
        val a = applier(env)

        val result = a.apply(ConfigApplyPayload(revision = "u0", policies = emptyMap()))

        assertTrue(ConfigApplier.succeeded(result))
        assertEquals(1, env.globals[UsbDebuggingPolicy.ADB_ENABLED])
        assertEquals(1, env.globals[UsbDebuggingPolicy.ADB_WIFI_ENABLED])
        assertTrue("never-managed device must not run release writes", env.writes.isEmpty())
    }

    @Test fun `unmanaging after On releases restriction and turns off USB and wireless debugging`() = runTest {
        val env = InMemoryUsbDebuggingEnv(initialAdb = 0, initialWifi = 0)
        val a = applier(env, sdkInt = 34)

        val onResult = a.apply(
            ConfigApplyPayload(
                revision = "u1",
                policies = mapOf("usbDebugging" to true),
            ),
        )
        assertTrue(ConfigApplier.succeeded(onResult))
        assertEquals(1, env.globals[UsbDebuggingPolicy.ADB_ENABLED])

        // Simulate wireless debugging enabled manually during the On window.
        env.globals[UsbDebuggingPolicy.ADB_WIFI_ENABLED] = 1
        env.writes.clear()

        val releaseResult = a.apply(ConfigApplyPayload(revision = "u2", policies = emptyMap()))
        assertTrue(ConfigApplier.succeeded(releaseResult))
        assertFalse(env.inner.holdsRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES))
        assertEquals(0, env.globals[UsbDebuggingPolicy.ADB_ENABLED])
        assertEquals(0, env.globals[UsbDebuggingPolicy.ADB_WIFI_ENABLED])
        assertEquals(
            listOf(
                UsbDebuggingPolicy.ADB_ENABLED to "0",
                UsbDebuggingPolicy.ADB_WIFI_ENABLED to "0",
            ),
            env.writes,
        )
    }

    @Test fun `unmanaging after Block clears restriction and keeps USB and wireless debugging off`() = runTest {
        val env = InMemoryUsbDebuggingEnv(initialAdb = 1, initialWifi = 1)
        val a = applier(env, sdkInt = 34)

        val blockResult = a.apply(
            ConfigApplyPayload(
                revision = "b1",
                policies = mapOf("usbDebugging" to false),
            ),
        )
        assertTrue(ConfigApplier.succeeded(blockResult))
        assertTrue(env.inner.holdsRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES))
        assertTrue("Block must not call setGlobalSetting before restricting", env.writes.isEmpty())

        val releaseResult = a.apply(ConfigApplyPayload(revision = "b2", policies = emptyMap()))
        assertTrue(ConfigApplier.succeeded(releaseResult))
        assertFalse(env.inner.holdsRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES))
        assertEquals(0, env.globals[UsbDebuggingPolicy.ADB_ENABLED])
        assertEquals(0, env.globals[UsbDebuggingPolicy.ADB_WIFI_ENABLED])
        assertEquals(
            listOf(
                UsbDebuggingPolicy.ADB_ENABLED to "0",
                UsbDebuggingPolicy.ADB_WIFI_ENABLED to "0",
            ),
            env.writes,
        )
    }
}
