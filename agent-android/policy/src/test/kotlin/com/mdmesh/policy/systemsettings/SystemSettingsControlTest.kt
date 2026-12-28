/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.systemsettings

import com.mdmesh.policy.PolicyOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemSettingsControlTest {

    private class FakePlatform(
        override var sdkInt: Int = 31,
        var deviceOwner: Boolean = true,
    ) : SystemSettingsPlatform {
        val systemSettings = mutableMapOf<String, String>()
        val globalSettings = mutableMapOf<String, String>()
        var timeZone: String? = "UTC"
        var autoTime: Boolean? = false
        var acceptTimeZone = true
        var systemReadOverride: Int? = null
        var globalReadOverride: Int? = null
        var timeZoneReadOverride: String? = null
        var autoTimeReadOverride: Boolean? = null
        var throwOnWrite: RuntimeException? = null

        override fun isDeviceOwner(): Boolean = deviceOwner

        override fun setSystemSetting(setting: String, value: String) {
            throwOnWrite?.let { throw it }
            systemSettings[setting] = value
        }

        override fun readSystemInt(setting: String): Result<Int?> =
            Result.success(systemReadOverride ?: systemSettings[setting]?.toIntOrNull())

        override fun setGlobalSetting(setting: String, value: String) {
            throwOnWrite?.let { throw it }
            globalSettings[setting] = value
        }

        override fun readGlobalInt(setting: String): Result<Int?> =
            Result.success(globalReadOverride ?: globalSettings[setting]?.toIntOrNull())

        override fun setTimeZone(timeZone: String): Boolean {
            throwOnWrite?.let { throw it }
            if (!acceptTimeZone) return false
            this.timeZone = timeZone
            return true
        }

        override fun readTimeZone(): Result<String?> = Result.success(timeZoneReadOverride ?: timeZone)

        override fun setAutoTime(enabled: Boolean) {
            throwOnWrite?.let { throw it }
            autoTime = enabled
        }

        override fun readAutoTime(): Result<Boolean?> = Result.success(autoTimeReadOverride ?: autoTime)
    }

    @Test
    fun `brightness percent round-trips cleanly across every integer 0 to 100`() {
        assertEquals(0, SystemSettingsControl.percentToAospBrightness(0))
        assertEquals(128, SystemSettingsControl.percentToAospBrightness(50))
        assertEquals(255, SystemSettingsControl.percentToAospBrightness(100))

        for (percent in 0..100) {
            val aosp = SystemSettingsControl.percentToAospBrightness(percent)
            assertTrue("aosp $aosp in 0..255", aosp in 0..255)
            assertEquals("round-trip for $percent%", percent, SystemSettingsControl.aospBrightnessToPercent(aosp))
        }
    }

    @Test
    fun `non device owner reports unsupported for everything`() {
        val control = DpmSystemSettingsControl(FakePlatform(sdkInt = 31, deviceOwner = false))
        assertFalse(control.isSupported())
        assertEquals(PolicyOutcome.Unsupported, control.applyScreenTimeout(60))
        assertEquals(PolicyOutcome.Unsupported, control.applyTimeZone("UTC"))
        assertEquals(PolicyOutcome.Unsupported, control.applyAutoTime(true))
        assertEquals(PolicyOutcome.Unsupported, control.applyAutoBrightness(true))
        assertEquals(PolicyOutcome.Unsupported, control.applyBrightness(50))
        assertEquals(PolicyOutcome.Unsupported, control.applyKeepScreenOn(true))
        assertEquals(PolicyOutcome.Unsupported, control.releaseKeepScreenOn())
    }

    @Test
    fun `API 27 supports autoTime and keepScreenOn while API 28+ settings return Unsupported`() {
        val platform = FakePlatform(sdkInt = 27, deviceOwner = true)
        val control = DpmSystemSettingsControl(platform)
        assertTrue(control.isSupported())
        assertEquals(PolicyOutcome.Unsupported, control.applyScreenTimeout(60))
        assertEquals(PolicyOutcome.Unsupported, control.applyTimeZone("UTC"))
        assertEquals(PolicyOutcome.Unsupported, control.applyAutoBrightness(false))
        assertEquals(PolicyOutcome.Unsupported, control.applyBrightness(50))

        assertEquals(PolicyOutcome.Applied, control.applyAutoTime(true))
        assertEquals(true, platform.autoTime)
        assertEquals(PolicyOutcome.Applied, control.applyKeepScreenOn(true))
        assertEquals("7", platform.globalSettings[DpmSystemSettingsControl.SETTING_STAY_ON_WHILE_PLUGGED_IN])
        assertEquals(PolicyOutcome.Applied, control.releaseKeepScreenOn())
        assertEquals("0", platform.globalSettings[DpmSystemSettingsControl.SETTING_STAY_ON_WHILE_PLUGGED_IN])
    }

    @Test
    fun `applies all six settings on API 28+ and verifies readback`() {
        val platform = FakePlatform(sdkInt = 28, deviceOwner = true)
        val control = DpmSystemSettingsControl(platform)

        assertEquals(PolicyOutcome.Applied, control.applyScreenTimeout(120))
        assertEquals("120000", platform.systemSettings[DpmSystemSettingsControl.SETTING_SCREEN_OFF_TIMEOUT])

        assertEquals(PolicyOutcome.Applied, control.applyTimeZone("America/New_York"))
        assertEquals("America/New_York", platform.timeZone)

        assertEquals(PolicyOutcome.Applied, control.applyAutoTime(true))
        assertEquals(true, platform.autoTime)

        assertEquals(PolicyOutcome.Applied, control.applyAutoBrightness(false))
        assertEquals("0", platform.systemSettings[DpmSystemSettingsControl.SETTING_SCREEN_BRIGHTNESS_MODE])

        assertEquals(PolicyOutcome.Applied, control.applyBrightness(80))
        assertEquals("204", platform.systemSettings[DpmSystemSettingsControl.SETTING_SCREEN_BRIGHTNESS])

        assertEquals(PolicyOutcome.Applied, control.applyKeepScreenOn(true))
        assertEquals("7", platform.globalSettings[DpmSystemSettingsControl.SETTING_STAY_ON_WHILE_PLUGGED_IN])
    }

    @Test
    fun `rejects out of range values and invalid timezones before writing`() {
        val platform = FakePlatform(sdkInt = 31)
        val control = DpmSystemSettingsControl(platform)

        assertTrue(control.applyScreenTimeout(14) is PolicyOutcome.Failed)
        assertTrue(control.applyScreenTimeout(3601) is PolicyOutcome.Failed)
        assertTrue(control.applyBrightness(-1) is PolicyOutcome.Failed)
        assertTrue(control.applyBrightness(101) is PolicyOutcome.Failed)
        assertTrue(control.applyTimeZone("") is PolicyOutcome.Failed)
        assertTrue(control.applyTimeZone("Not/A_Zone") is PolicyOutcome.Failed)
        assertTrue(platform.systemSettings.isEmpty())
    }

    @Test
    fun `reports Failed when readback mismatches or platform rejects or throws`() {
        val platform = FakePlatform(sdkInt = 31)
        val control = DpmSystemSettingsControl(platform)

        platform.systemReadOverride = 30000
        assertTrue(control.applyScreenTimeout(120) is PolicyOutcome.Failed)
        assertTrue(control.applyAutoBrightness(true) is PolicyOutcome.Failed)
        assertTrue(control.applyBrightness(80) is PolicyOutcome.Failed)
        platform.systemReadOverride = null

        // Brightness readback accepts a 1-step AOSP rounding difference mapping to the same percent.
        platform.systemReadOverride = 205
        assertEquals(PolicyOutcome.Applied, control.applyBrightness(80))
        platform.systemReadOverride = null

        platform.globalReadOverride = 0
        assertTrue(control.applyKeepScreenOn(true) is PolicyOutcome.Failed)
        platform.globalReadOverride = null

        platform.acceptTimeZone = false
        assertTrue(control.applyTimeZone("UTC") is PolicyOutcome.Failed)
        platform.acceptTimeZone = true

        platform.timeZoneReadOverride = "Europe/London"
        assertTrue(control.applyTimeZone("UTC") is PolicyOutcome.Failed)
        platform.timeZoneReadOverride = null

        platform.autoTimeReadOverride = false
        assertTrue(control.applyAutoTime(true) is PolicyOutcome.Failed)
        platform.autoTimeReadOverride = null

        platform.throwOnWrite = SecurityException("not device owner")
        assertTrue(control.applyScreenTimeout(60) is PolicyOutcome.Failed)
        assertTrue(control.applyKeepScreenOn(true) is PolicyOutcome.Failed)
    }
}
