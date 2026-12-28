/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.systemsettings

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.proto.ConfigSystemSettings
import java.io.File
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemSettingsControlTest {

    private val strictJson: Json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = false
    }

    private class FakePlatform(
        override var sdkInt: Int = 31,
        var deviceOwner: Boolean = true,
    ) : SystemSettingsPlatform {
        val systemSettings = mutableMapOf<String, String>()
        val globalSettings = mutableMapOf<String, String>()
        val callLog = mutableListOf<String>()
        var timeZone: String? = "UTC"
        var autoTime: Boolean? = false
        var autoTimeZoneEnabled: Boolean = true
        var acceptTimeZone = true
        var requireAutoTimeZoneOff = false
        var systemReadOverride: Int? = null
        val systemReadOverrides = mutableMapOf<String, Int>()
        var globalReadOverride: Int? = null
        var timeZoneReadOverride: String? = null
        var autoTimeReadOverride: Boolean? = null
        var throwOnWrite: RuntimeException? = null

        override fun isDeviceOwner(): Boolean = deviceOwner

        override fun setSystemSetting(setting: String, value: String) {
            throwOnWrite?.let { throw it }
            callLog += "system:$setting=$value"
            systemSettings[setting] = value
        }

        override fun readSystemInt(setting: String): Result<Int?> = Result.success(
            systemReadOverrides[setting] ?: systemReadOverride ?: systemSettings[setting]?.toIntOrNull(),
        )

        override fun setGlobalSetting(setting: String, value: String) {
            throwOnWrite?.let { throw it }
            callLog += "global:$setting=$value"
            globalSettings[setting] = value
        }

        override fun readGlobalInt(setting: String): Result<Int?> =
            Result.success(globalReadOverride ?: globalSettings[setting]?.toIntOrNull())

        override fun setAutoTimeZone(enabled: Boolean) {
            throwOnWrite?.let { throw it }
            callLog += "autoTimeZone:$enabled"
            autoTimeZoneEnabled = enabled
        }

        override fun setTimeZone(timeZone: String): Boolean {
            throwOnWrite?.let { throw it }
            callLog += "timeZone:$timeZone"
            val allowed = acceptTimeZone && (!requireAutoTimeZoneOff || !autoTimeZoneEnabled)
            if (allowed) {
                this.timeZone = timeZone
            }
            return allowed
        }

        override fun readTimeZone(): Result<String?> = Result.success(timeZoneReadOverride ?: timeZone)

        override fun setAutoTime(enabled: Boolean) {
            throwOnWrite?.let { throw it }
            callLog += "autoTime:$enabled"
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
    fun `applies all six settings on API 28+ and disables autoTimeZone before setTimeZone`() {
        val platform = FakePlatform(sdkInt = 28, deviceOwner = true).apply {
            requireAutoTimeZoneOff = true
        }
        val control = DpmSystemSettingsControl(platform)

        assertEquals(PolicyOutcome.Applied, control.applyScreenTimeout(120))
        assertEquals("120000", platform.systemSettings[DpmSystemSettingsControl.SETTING_SCREEN_OFF_TIMEOUT])

        platform.callLog.clear()
        assertEquals(PolicyOutcome.Applied, control.applyTimeZone("America/New_York"))
        assertEquals("America/New_York", platform.timeZone)
        assertFalse(platform.autoTimeZoneEnabled)
        assertEquals(listOf("autoTimeZone:false", "timeZone:America/New_York"), platform.callLog)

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
    fun `applyTimeZone accepts canonical IANA aliases on readback while rejecting invalid or mismatched zones`() {
        val platform = FakePlatform(sdkInt = 31)
        val control = DpmSystemSettingsControl(platform)

        platform.timeZoneReadOverride = "America/New_York"
        assertEquals(PolicyOutcome.Applied, control.applyTimeZone("US/Eastern"))

        platform.timeZoneReadOverride = "UTC"
        assertEquals(PolicyOutcome.Applied, control.applyTimeZone("Etc/GMT+0"))

        // Unrecognized readback IDs must never silently match GMT/UTC via TimeZone.getTimeZone fallback.
        platform.timeZoneReadOverride = "Not/A_Zone"
        assertTrue(control.applyTimeZone("UTC") is PolicyOutcome.Failed)

        // Genuinely mismatched zones still fail readback verification.
        platform.timeZoneReadOverride = "Asia/Tokyo"
        assertTrue(control.applyTimeZone("America/New_York") is PolicyOutcome.Failed)
    }

    @Test
    fun `applyBrightness tolerates ambient overwrite when adaptive brightness is active but fails in manual mode`() {
        val platform = FakePlatform(sdkInt = 31)
        val control = DpmSystemSettingsControl(platform)

        // Adaptive brightness active: AutomaticBrightnessController overrides SCREEN_BRIGHTNESS -> Applied.
        platform.systemReadOverrides[DpmSystemSettingsControl.SETTING_SCREEN_BRIGHTNESS_MODE] =
            DpmSystemSettingsControl.BRIGHTNESS_MODE_AUTOMATIC
        platform.systemReadOverrides[DpmSystemSettingsControl.SETTING_SCREEN_BRIGHTNESS] = 42
        assertEquals(PolicyOutcome.Applied, control.applyBrightness(80))

        // Manual brightness active: mismatch still fails readback verification.
        platform.systemReadOverrides[DpmSystemSettingsControl.SETTING_SCREEN_BRIGHTNESS_MODE] =
            DpmSystemSettingsControl.BRIGHTNESS_MODE_MANUAL
        assertTrue(control.applyBrightness(80) is PolicyOutcome.Failed)

        // Unset mode: mismatch still fails readback verification.
        platform.systemReadOverrides.remove(DpmSystemSettingsControl.SETTING_SCREEN_BRIGHTNESS_MODE)
        assertTrue(control.applyBrightness(80) is PolicyOutcome.Failed)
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
        assertTrue(control.applyTimeZone("utc") is PolicyOutcome.Failed)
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

    @Test
    fun `matches proto vectors system-settings json across valid and invalid cases`() {
        val vectors = loadVectors()
        val valid = vectors["valid"]!!.jsonArray
        assertTrue(valid.isNotEmpty())
        for (entry in valid) {
            val obj = entry.jsonObject
            val name = obj["name"]!!.jsonPrimitive.content
            val raw = obj["input"]!!.toString()
            val decoded = strictJson.decodeFromString(ConfigSystemSettings.serializer(), raw)
            val outcomes = applyAll(DpmSystemSettingsControl(FakePlatform(sdkInt = 31)), decoded)
            assertTrue("$name: every present setting must apply", outcomes.all { it == PolicyOutcome.Applied })
        }

        val invalid = vectors["invalid"]!!.jsonArray
        assertTrue(invalid.isNotEmpty())
        for (entry in invalid) {
            val obj = entry.jsonObject
            val name = obj["name"]!!.jsonPrimitive.content
            val raw = obj["input"]!!.toString()
            val rejected = try {
                val decoded = strictJson.decodeFromString(ConfigSystemSettings.serializer(), raw)
                val outcomes = applyAll(DpmSystemSettingsControl(FakePlatform(sdkInt = 31)), decoded)
                outcomes.any { it is PolicyOutcome.Failed }
            } catch (_: SerializationException) {
                true
            } catch (_: IllegalArgumentException) {
                true
            }
            assertTrue("$name: expected rejection", rejected)
        }
    }
}

private fun loadVectors(): JsonObject {
    val path = "proto/vectors/system-settings.json"
    val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, path).isFile }
    return Json.parseToJsonElement(File(root, path).readText()).jsonObject
}

private fun applyAll(control: SystemSettingsControl, settings: ConfigSystemSettings): List<PolicyOutcome> =
    buildList {
        settings.screenTimeout?.let { add(control.applyScreenTimeout(it)) }
        settings.timeZone?.let { add(control.applyTimeZone(it)) }
        settings.autoTime?.let { add(control.applyAutoTime(it)) }
        settings.autoBrightness?.let { add(control.applyAutoBrightness(it)) }
        settings.brightness?.let { add(control.applyBrightness(it)) }
        settings.keepScreenOn?.let { add(control.applyKeepScreenOn(it)) }
    }
