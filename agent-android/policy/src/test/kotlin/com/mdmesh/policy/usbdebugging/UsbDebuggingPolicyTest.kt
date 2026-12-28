/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.usbdebugging

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.UserRestrictions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbDebuggingPolicyTest {

    /**
     * In-memory model of AOSP debugging enforcement:
     *  - `addRestriction(DISALLOW_DEBUGGING_FEATURES)` zeroes `adb_enabled` and `adb_wifi_enabled` (unless disabled
     *    via [aospZeroesOnRestrict] to test readback-mismatch failure handling).
     *  - `setGlobalSetting(adb_enabled, "1")` is refused while `DISALLOW_DEBUGGING_FEATURES` is active
     *    (`UserRestrictionsUtils.isSettingRestrictedForUser`), unless [blockWrites] forces refusal regardless.
     */
    private class FakeDevice(
        var deviceOwner: Boolean = true,
        val held: MutableSet<String> = mutableSetOf(),
        val elsewhere: MutableSet<String> = mutableSetOf(),
        val globals: MutableMap<String, Int> = mutableMapOf(),
    ) : RestrictionAccess, UsbDebuggingSettings {

        var dropRestriction: Boolean = false
        var stickyRestriction: Boolean = false
        var aospZeroesOnRestrict: Boolean = true
        var blockAdbOnWrite: Boolean = false
        val ignoreOffWrites: MutableSet<String> = mutableSetOf()
        val calls = mutableListOf<String>()

        override fun isDeviceOwner(): Boolean = deviceOwner

        override fun holdsRestriction(key: String): Boolean = key in held

        override fun hasRestriction(key: String): Boolean = key in held || key in elsewhere

        override fun addRestriction(key: String) {
            calls += "addRestriction:$key"
            if (!dropRestriction) {
                held += key
                if (aospZeroesOnRestrict && key == UserRestrictions.DISALLOW_DEBUGGING_FEATURES) {
                    globals[UsbDebuggingPolicy.ADB_ENABLED] = 0
                    if (UsbDebuggingPolicy.ADB_WIFI_ENABLED in globals) {
                        globals[UsbDebuggingPolicy.ADB_WIFI_ENABLED] = 0
                    }
                }
            }
        }

        override fun clearRestriction(key: String) {
            calls += "clearRestriction:$key"
            if (!stickyRestriction) {
                held -= key
            }
        }

        override fun getGlobalInt(name: String): Int? = globals[name]

        override fun setGlobalSetting(name: String, value: String) {
            calls += "setGlobalSetting:$name=$value"
            if (value == "0" && name in ignoreOffWrites) {
                return
            }
            if (name == UsbDebuggingPolicy.ADB_ENABLED && value != "0") {
                if (hasRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES) || blockAdbOnWrite) {
                    // Mirrors AOSP UserRestrictionsUtils.isSettingRestrictedForUser / OEM refusal.
                    return
                }
            }
            globals[name] = value.toInt()
        }
    }

    @Test
    fun `block adds only DISALLOW_DEBUGGING_FEATURES without redundant ADB_ENABLED write and verifies readback`() {
        val device = FakeDevice(
            globals = mutableMapOf(
                UsbDebuggingPolicy.ADB_ENABLED to 1,
                UsbDebuggingPolicy.ADB_WIFI_ENABLED to 1,
            ),
        )
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 34)

        val outcome = policy.setEnabled(false)

        assertEquals(PolicyOutcome.Applied, outcome)
        assertEquals(listOf("addRestriction:${UserRestrictions.DISALLOW_DEBUGGING_FEATURES}"), device.calls)
        assertTrue(device.hasRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES))
        assertEquals(0, device.globals[UsbDebuggingPolicy.ADB_ENABLED])
        assertEquals(0, device.globals[UsbDebuggingPolicy.ADB_WIFI_ENABLED])
    }

    @Test
    fun `block treats absent adb_enabled and adb_wifi_enabled settings as off`() {
        val device = FakeDevice().apply { aospZeroesOnRestrict = false }
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 34)

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
    }

    @Test
    fun `block returns Failed when restriction is not present on readback`() {
        val device = FakeDevice().apply { dropRestriction = true }
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 34)

        val outcome = policy.setEnabled(false)

        assertTrue(outcome is PolicyOutcome.Failed)
        assertTrue((outcome as PolicyOutcome.Failed).reason.contains("DISALLOW_DEBUGGING_FEATURES"))
    }

    @Test
    fun `block returns Failed when adb_enabled stays non-zero on readback`() {
        val device = FakeDevice(
            globals = mutableMapOf(UsbDebuggingPolicy.ADB_ENABLED to 1),
        ).apply { aospZeroesOnRestrict = false }
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 34)

        val outcome = policy.setEnabled(false)

        assertTrue(outcome is PolicyOutcome.Failed)
        assertTrue((outcome as PolicyOutcome.Failed).reason.contains(UsbDebuggingPolicy.ADB_ENABLED))
    }

    @Test
    fun `block on API 30+ returns Failed when adb_wifi_enabled stays non-zero on readback`() {
        val device = FakeDevice(
            globals = mutableMapOf(
                UsbDebuggingPolicy.ADB_ENABLED to 0,
                UsbDebuggingPolicy.ADB_WIFI_ENABLED to 1,
            ),
        ).apply { aospZeroesOnRestrict = false }
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 30)

        val outcome = policy.setEnabled(false)

        assertTrue(outcome is PolicyOutcome.Failed)
        assertTrue((outcome as PolicyOutcome.Failed).reason.contains(UsbDebuggingPolicy.ADB_WIFI_ENABLED))
    }

    @Test
    fun `block below API 30 ignores adb_wifi_enabled`() {
        val device = FakeDevice(
            globals = mutableMapOf(
                UsbDebuggingPolicy.ADB_ENABLED to 0,
                UsbDebuggingPolicy.ADB_WIFI_ENABLED to 1,
            ),
        ).apply { aospZeroesOnRestrict = false }
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 29)

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
    }

    @Test
    fun `on lifts our restriction first and then writes ADB_ENABLED=1 and verifies readback`() {
        val device = FakeDevice(
            held = mutableSetOf(UserRestrictions.DISALLOW_DEBUGGING_FEATURES),
            globals = mutableMapOf(UsbDebuggingPolicy.ADB_ENABLED to 0),
        )
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 34)

        val outcome = policy.setEnabled(true)

        assertEquals(PolicyOutcome.Applied, outcome)
        assertEquals(
            listOf(
                "clearRestriction:${UserRestrictions.DISALLOW_DEBUGGING_FEATURES}",
                "setGlobalSetting:${UsbDebuggingPolicy.ADB_ENABLED}=1",
            ),
            device.calls,
        )
        assertFalse(device.hasRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES))
        assertEquals(1, device.globals[UsbDebuggingPolicy.ADB_ENABLED])
    }

    @Test
    fun `on skips clearing restriction when we did not hold it`() {
        val device = FakeDevice(globals = mutableMapOf(UsbDebuggingPolicy.ADB_ENABLED to 0))
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 34)

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(true))
        assertEquals(listOf("setGlobalSetting:${UsbDebuggingPolicy.ADB_ENABLED}=1"), device.calls)
    }

    @Test
    fun `on returns Failed when readback stays 0 because OEM or external restriction blocked it`() {
        val externalBlocked = FakeDevice(
            elsewhere = mutableSetOf(UserRestrictions.DISALLOW_DEBUGGING_FEATURES),
            globals = mutableMapOf(UsbDebuggingPolicy.ADB_ENABLED to 0),
        )
        val externalOutcome = UsbDebuggingPolicy(externalBlocked, externalBlocked, sdkInt = 34).setEnabled(true)
        assertTrue(externalOutcome is PolicyOutcome.Failed)
        assertTrue((externalOutcome as PolicyOutcome.Failed).reason.contains("DISALLOW_DEBUGGING_FEATURES"))

        val oemBlocked = FakeDevice(
            globals = mutableMapOf(UsbDebuggingPolicy.ADB_ENABLED to 0),
        ).apply { blockAdbOnWrite = true }
        val oemOutcome = UsbDebuggingPolicy(oemBlocked, oemBlocked, sdkInt = 34).setEnabled(true)
        assertTrue(oemOutcome is PolicyOutcome.Failed)
        assertTrue((oemOutcome as PolicyOutcome.Failed).reason.contains(UsbDebuggingPolicy.ADB_ENABLED))
    }

    @Test
    fun `release clears restriction and turns off ADB_ENABLED and API 30+ adb_wifi_enabled`() {
        val device = FakeDevice(
            held = mutableSetOf(UserRestrictions.DISALLOW_DEBUGGING_FEATURES),
            globals = mutableMapOf(
                UsbDebuggingPolicy.ADB_ENABLED to 1,
                UsbDebuggingPolicy.ADB_WIFI_ENABLED to 1,
            ),
        )
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 34)
        assertTrue(ReleasablePolicy::class.java.isAssignableFrom(UsbDebuggingPolicy::class.java))

        assertEquals(PolicyOutcome.Applied, policy.release())
        assertEquals(
            listOf(
                "clearRestriction:${UserRestrictions.DISALLOW_DEBUGGING_FEATURES}",
                "setGlobalSetting:${UsbDebuggingPolicy.ADB_ENABLED}=0",
                "setGlobalSetting:${UsbDebuggingPolicy.ADB_WIFI_ENABLED}=0",
            ),
            device.calls,
        )
        assertFalse(device.hasRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES))
        assertEquals(0, device.globals[UsbDebuggingPolicy.ADB_ENABLED])
        assertEquals(0, device.globals[UsbDebuggingPolicy.ADB_WIFI_ENABLED])
    }

    @Test
    fun `release below API 30 clears restriction and turns off ADB_ENABLED without touching adb_wifi_enabled`() {
        val device = FakeDevice(
            held = mutableSetOf(UserRestrictions.DISALLOW_DEBUGGING_FEATURES),
            globals = mutableMapOf(UsbDebuggingPolicy.ADB_ENABLED to 1),
        )
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 29)

        assertEquals(PolicyOutcome.Applied, policy.release())
        assertEquals(
            listOf(
                "clearRestriction:${UserRestrictions.DISALLOW_DEBUGGING_FEATURES}",
                "setGlobalSetting:${UsbDebuggingPolicy.ADB_ENABLED}=0",
            ),
            device.calls,
        )
    }

    @Test
    fun `release skips clearRestriction when unheld and skips writing settings already off or absent`() {
        val device = FakeDevice(
            elsewhere = mutableSetOf(UserRestrictions.DISALLOW_DEBUGGING_FEATURES),
            globals = mutableMapOf(UsbDebuggingPolicy.ADB_ENABLED to 0),
        )
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 34)

        assertEquals(PolicyOutcome.Applied, policy.release())
        assertTrue("expected no writes when unheld and debugging already off", device.calls.isEmpty())
    }

    @Test
    fun `release fails when adb_enabled stays 1 after write`() {
        val device = FakeDevice(
            globals = mutableMapOf(UsbDebuggingPolicy.ADB_ENABLED to 1),
        ).apply { ignoreOffWrites += UsbDebuggingPolicy.ADB_ENABLED }
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 34)

        val outcome = policy.release()

        assertTrue(outcome is PolicyOutcome.Failed)
        assertTrue((outcome as PolicyOutcome.Failed).reason.contains(UsbDebuggingPolicy.ADB_ENABLED))
    }

    @Test
    fun `release fails on API 30+ when adb_wifi_enabled stays 1 after write`() {
        val device = FakeDevice(
            globals = mutableMapOf(
                UsbDebuggingPolicy.ADB_ENABLED to 0,
                UsbDebuggingPolicy.ADB_WIFI_ENABLED to 1,
            ),
        ).apply { ignoreOffWrites += UsbDebuggingPolicy.ADB_WIFI_ENABLED }
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 30)

        val outcome = policy.release()

        assertTrue(outcome is PolicyOutcome.Failed)
        assertTrue((outcome as PolicyOutcome.Failed).reason.contains(UsbDebuggingPolicy.ADB_WIFI_ENABLED))
    }

    @Test
    fun `release fails when DISALLOW_DEBUGGING_FEATURES remains held after clear`() {
        val device = FakeDevice(
            held = mutableSetOf(UserRestrictions.DISALLOW_DEBUGGING_FEATURES),
            globals = mutableMapOf(UsbDebuggingPolicy.ADB_ENABLED to 0),
        ).apply { stickyRestriction = true }
        val policy = UsbDebuggingPolicy(device, device, sdkInt = 34)

        val outcome = policy.release()

        assertTrue(outcome is PolicyOutcome.Failed)
        assertTrue((outcome as PolicyOutcome.Failed).reason.contains("DISALLOW_DEBUGGING_FEATURES"))
    }

    @Test
    fun `factory requires Device Owner, API 24+, and non-null settings surface`() {
        val device = FakeDevice()
        assertNotNull(UsbDebuggingPolicyFactory.create(device, device, sdkInt = 24))
        assertNull(UsbDebuggingPolicyFactory.create(device, device, sdkInt = 23))
        assertNull(UsbDebuggingPolicyFactory.create(device, null, sdkInt = 34))
        assertNull(UsbDebuggingPolicyFactory.create(FakeDevice(deviceOwner = false), device, sdkInt = 34))
    }
}
