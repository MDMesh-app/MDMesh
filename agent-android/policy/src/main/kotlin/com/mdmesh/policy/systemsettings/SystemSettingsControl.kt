/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.systemsettings

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.ContentResolver
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.DpmHandle
import java.util.TimeZone

/**
 * Capability-abstracted Android system and display settings control (`config.apply.system`, protocol 1.14).
 *
 * `autoTime` and `keepScreenOn` work on API 24+; `screenTimeout`, `timeZone`, `autoBrightness`, and
 * `brightness` require API 28+ (`Build.VERSION_CODES.P`) and return [PolicyOutcome.Unsupported] on API < 28.
 */
interface SystemSettingsControl {
    fun isSupported(): Boolean
    fun applyScreenTimeout(seconds: Int): PolicyOutcome
    fun applyTimeZone(timeZone: String): PolicyOutcome
    fun applyAutoTime(enabled: Boolean): PolicyOutcome
    fun applyAutoBrightness(enabled: Boolean): PolicyOutcome
    fun applyBrightness(percent: Int): PolicyOutcome
    fun applyKeepScreenOn(enabled: Boolean): PolicyOutcome
    fun releaseKeepScreenOn(): PolicyOutcome

    companion object {
        const val CAPABILITY_KEY = "system.settings"
        const val MIN_SCREEN_TIMEOUT_SECONDS = 15
        const val MAX_SCREEN_TIMEOUT_SECONDS = 3600
        const val MIN_BRIGHTNESS_PERCENT = 0
        const val MAX_BRIGHTNESS_PERCENT = 100
        const val MAX_AOSP_BRIGHTNESS = 255
        const val STAY_ON_PLUGGED_IN_ALL = 7

        private const val HALF_PERCENT = 50
        private const val HALF_AOSP = 127

        /** Maps a 0..100 brightness percentage cleanly to AOSP's 0..255 integer scale. */
        fun percentToAospBrightness(percent: Int): Int {
            val clamped = percent.coerceIn(MIN_BRIGHTNESS_PERCENT, MAX_BRIGHTNESS_PERCENT)
            return ((clamped * MAX_AOSP_BRIGHTNESS) + HALF_PERCENT) / MAX_BRIGHTNESS_PERCENT
        }

        /** Maps an AOSP 0..255 brightness integer cleanly back to 0..100 percent. */
        fun aospBrightnessToPercent(aosp: Int): Int {
            val clamped = aosp.coerceIn(0, MAX_AOSP_BRIGHTNESS)
            return ((clamped * MAX_BRIGHTNESS_PERCENT) + HALF_AOSP) / MAX_AOSP_BRIGHTNESS
        }
    }
}

/** Safe fallback for JVM wiring/tests when no platform implementation is supplied. */
object UnsupportedSystemSettingsControl : SystemSettingsControl {
    override fun isSupported(): Boolean = false
    override fun applyScreenTimeout(seconds: Int): PolicyOutcome = PolicyOutcome.Unsupported
    override fun applyTimeZone(timeZone: String): PolicyOutcome = PolicyOutcome.Unsupported
    override fun applyAutoTime(enabled: Boolean): PolicyOutcome = PolicyOutcome.Unsupported
    override fun applyAutoBrightness(enabled: Boolean): PolicyOutcome = PolicyOutcome.Unsupported
    override fun applyBrightness(percent: Int): PolicyOutcome = PolicyOutcome.Unsupported
    override fun applyKeepScreenOn(enabled: Boolean): PolicyOutcome = PolicyOutcome.Unsupported
    override fun releaseKeepScreenOn(): PolicyOutcome = PolicyOutcome.Unsupported
}

/** Narrow seam over Android's DevicePolicyManager, Settings, and TimeZone APIs for unit tests. */
@Suppress("TooManyFunctions") // One read/write pair per system-setting primitive keeps the platform seam explicit.
interface SystemSettingsPlatform {
    val sdkInt: Int
    fun isDeviceOwner(): Boolean
    fun setSystemSetting(setting: String, value: String)
    fun readSystemInt(setting: String): Result<Int?>
    fun setGlobalSetting(setting: String, value: String)
    fun readGlobalInt(setting: String): Result<Int?>
    fun setTimeZone(timeZone: String): Boolean
    fun setAutoTimeZone(enabled: Boolean)
    fun readTimeZone(): Result<String?>
    fun setAutoTime(enabled: Boolean)
    fun readAutoTime(): Result<Boolean?>
}

/** Device Owner [SystemSettingsControl] backed by [SystemSettingsPlatform]. */
class DpmSystemSettingsControl(
    private val platform: SystemSettingsPlatform,
    private val availableTimeZones: Set<String> = TimeZone.getAvailableIDs().toSet(),
) : SystemSettingsControl {

    constructor(handle: DpmHandle, contentResolver: ContentResolver) : this(
        DpmSystemSettingsPlatform(handle, contentResolver),
    )

    override fun isSupported(): Boolean =
        platform.sdkInt >= MIN_SDK && platform.isDeviceOwner()

    @Suppress("ReturnCount")
    override fun applyScreenTimeout(seconds: Int): PolicyOutcome {
        if (!supportsApi28()) return PolicyOutcome.Unsupported
        if (seconds !in SystemSettingsControl.MIN_SCREEN_TIMEOUT_SECONDS..
            SystemSettingsControl.MAX_SCREEN_TIMEOUT_SECONDS
        ) {
            return PolicyOutcome.Failed("screenTimeout out of range: $seconds")
        }
        val targetMs = seconds * MS_PER_SECOND
        val writeFailure = writeSafely("failed to set screen timeout") {
            platform.setSystemSetting(SETTING_SCREEN_OFF_TIMEOUT, targetMs.toString())
        }
        if (writeFailure != null) return writeFailure

        val readBack = platform.readSystemInt(SETTING_SCREEN_OFF_TIMEOUT)
        val actual = readBack.getOrNull()
        if (readBack.isSuccess && actual != null && actual != targetMs) {
            return PolicyOutcome.Failed("screen timeout did not match after write")
        }
        return PolicyOutcome.Applied
    }

    @Suppress("ReturnCount")
    override fun applyTimeZone(timeZone: String): PolicyOutcome {
        if (!supportsApi28()) return PolicyOutcome.Unsupported
        if (timeZone.isEmpty() || timeZone !in availableTimeZones) {
            return PolicyOutcome.Failed("invalid timezone: $timeZone")
        }
        var accepted = false
        val writeFailure = writeSafely("failed to set timezone") {
            // AOSP DevicePolicyManager.setTimeZone returns false whenever AUTO_TIME_ZONE is enabled (the default).
            platform.setAutoTimeZone(false)
            accepted = platform.setTimeZone(timeZone)
        }
        if (writeFailure != null) return writeFailure
        if (!accepted) {
            return PolicyOutcome.Failed("device rejected timezone: $timeZone")
        }

        val readBack = platform.readTimeZone()
        val actual = readBack.getOrNull()
        if (readBack.isSuccess && actual != null && !matchesTimeZone(actual, timeZone, availableTimeZones)) {
            return PolicyOutcome.Failed("timezone did not match after write")
        }
        return PolicyOutcome.Applied
    }

    @Suppress("ReturnCount")
    override fun applyAutoTime(enabled: Boolean): PolicyOutcome {
        if (!isSupported()) return PolicyOutcome.Unsupported
        val writeFailure = writeSafely("failed to set automatic time") {
            platform.setAutoTime(enabled)
        }
        if (writeFailure != null) return writeFailure

        val readBack = platform.readAutoTime()
        val actual = readBack.getOrNull()
        if (readBack.isSuccess && actual != null && actual != enabled) {
            return PolicyOutcome.Failed("automatic time did not match after write")
        }
        return PolicyOutcome.Applied
    }

    @Suppress("ReturnCount")
    override fun applyAutoBrightness(enabled: Boolean): PolicyOutcome {
        if (!supportsApi28()) return PolicyOutcome.Unsupported
        val targetMode = if (enabled) BRIGHTNESS_MODE_AUTOMATIC else BRIGHTNESS_MODE_MANUAL
        val writeFailure = writeSafely("failed to set automatic brightness") {
            platform.setSystemSetting(SETTING_SCREEN_BRIGHTNESS_MODE, targetMode.toString())
        }
        if (writeFailure != null) return writeFailure

        val readBack = platform.readSystemInt(SETTING_SCREEN_BRIGHTNESS_MODE)
        val actual = readBack.getOrNull()
        if (readBack.isSuccess && actual != null && actual != targetMode) {
            return PolicyOutcome.Failed("auto-brightness mode did not match after write")
        }
        return PolicyOutcome.Applied
    }

    @Suppress("ReturnCount")
    override fun applyBrightness(percent: Int): PolicyOutcome {
        if (!supportsApi28()) return PolicyOutcome.Unsupported
        if (percent !in SystemSettingsControl.MIN_BRIGHTNESS_PERCENT..SystemSettingsControl.MAX_BRIGHTNESS_PERCENT) {
            return PolicyOutcome.Failed("brightness out of range: $percent")
        }
        val targetAosp = SystemSettingsControl.percentToAospBrightness(percent)
        val writeFailure = writeSafely("failed to set screen brightness") {
            platform.setSystemSetting(SETTING_SCREEN_BRIGHTNESS, targetAosp.toString())
        }
        if (writeFailure != null) return writeFailure

        val readBack = platform.readSystemInt(SETTING_SCREEN_BRIGHTNESS)
        val actual = readBack.getOrNull()
        if (readBack.isSuccess && actual != null && !matchesBrightness(actual, percent, targetAosp)) {
            // When adaptive brightness is active, AutomaticBrightnessController may immediately overwrite
            // SCREEN_BRIGHTNESS from the ambient light sensor; treat the write as applied rather than failing.
            val mode = platform.readSystemInt(SETTING_SCREEN_BRIGHTNESS_MODE).getOrNull()
            if (mode != BRIGHTNESS_MODE_AUTOMATIC) {
                return PolicyOutcome.Failed("screen brightness did not match after write")
            }
        }
        return PolicyOutcome.Applied
    }

    @Suppress("ReturnCount")
    override fun applyKeepScreenOn(enabled: Boolean): PolicyOutcome {
        if (!isSupported()) return PolicyOutcome.Unsupported
        val target = if (enabled) SystemSettingsControl.STAY_ON_PLUGGED_IN_ALL else 0
        val writeFailure = writeSafely("failed to set keep screen on") {
            platform.setGlobalSetting(SETTING_STAY_ON_WHILE_PLUGGED_IN, target.toString())
        }
        if (writeFailure != null) return writeFailure

        val readBack = platform.readGlobalInt(SETTING_STAY_ON_WHILE_PLUGGED_IN)
        val actual = readBack.getOrNull()
        if (readBack.isSuccess && actual != null && actual != target) {
            return PolicyOutcome.Failed("keep screen on did not match after write")
        }
        return PolicyOutcome.Applied
    }

    override fun releaseKeepScreenOn(): PolicyOutcome = applyKeepScreenOn(false)

    private fun supportsApi28(): Boolean = isSupported() && platform.sdkInt >= API_28_MIN_SDK

    companion object {
        const val MIN_SDK = Build.VERSION_CODES.N
        const val API_28_MIN_SDK = Build.VERSION_CODES.P
        const val MS_PER_SECOND = 1000
        const val BRIGHTNESS_MODE_MANUAL = 0
        const val BRIGHTNESS_MODE_AUTOMATIC = 1

        // String values mirror android.provider.Settings constants so JVM unit tests stay Android-free.
        const val SETTING_SCREEN_OFF_TIMEOUT = "screen_off_timeout"
        const val SETTING_SCREEN_BRIGHTNESS_MODE = "screen_brightness_mode"
        const val SETTING_SCREEN_BRIGHTNESS = "screen_brightness"
        const val SETTING_STAY_ON_WHILE_PLUGGED_IN = "stay_on_while_plugged_in"
    }
}

private fun matchesBrightness(actualAosp: Int, desiredPercent: Int, targetAosp: Int): Boolean =
    actualAosp == targetAosp || SystemSettingsControl.aospBrightnessToPercent(actualAosp) == desiredPercent

private fun matchesTimeZone(actual: String, desired: String, availableTimeZones: Set<String>): Boolean =
    actual == desired || (
        actual in availableTimeZones &&
            desired in availableTimeZones &&
            TimeZone.getTimeZone(actual).hasSameRules(TimeZone.getTimeZone(desired))
        )

private inline fun writeSafely(fallbackMessage: String, write: () -> Unit): PolicyOutcome.Failed? =
    try {
        write()
        null
    } catch (e: SecurityException) {
        PolicyOutcome.Failed(e.message ?: fallbackMessage)
    } catch (e: IllegalArgumentException) {
        PolicyOutcome.Failed(e.message ?: fallbackMessage)
    }

/**
 * Android Device Owner platform implementation routing all DPM writes through [com.mdmesh.devicepolicy.DpmWrites].
 *
 * API 30+ `DevicePolicyManager.getAutoTimeEnabled` is isolated in [Api30AutoTimeReader] so API 24–29 runtimes never
 * resolve missing framework methods; API 28+/30+ setters are isolated inside `DpmWrites`.
 */
internal class DpmSystemSettingsPlatform(
    private val handle: DpmHandle,
    private val contentResolver: ContentResolver,
    private val clearTimeZoneCache: () -> Unit = { TimeZone.setDefault(null) },
) : SystemSettingsPlatform {

    override val sdkInt: Int get() = Build.VERSION.SDK_INT

    override fun isDeviceOwner(): Boolean =
        handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun setSystemSetting(setting: String, value: String) {
        handle.writes.systemSetting(setting, value)
    }

    override fun readSystemInt(setting: String): Result<Int?> = runCatching {
        Settings.System.getString(contentResolver, setting)?.toIntOrNull()
    }

    override fun setGlobalSetting(setting: String, value: String) {
        handle.writes.globalSetting(setting, value)
    }

    override fun readGlobalInt(setting: String): Result<Int?> = runCatching {
        Settings.Global.getString(contentResolver, setting)?.toIntOrNull()
    }

    override fun setTimeZone(timeZone: String): Boolean =
        handle.writes.timeZone(timeZone)

    override fun setAutoTimeZone(enabled: Boolean) {
        handle.writes.autoTimeZone(enabled)
    }

    override fun readTimeZone(): Result<String?> = runCatching {
        // Clear libcore's static defaultTimeZone cache so synchronous readback reflects dpm.setTimeZone().
        clearTimeZoneCache()
        TimeZone.getDefault().id
    }

    override fun setAutoTime(enabled: Boolean) {
        handle.writes.autoTime(enabled)
    }

    override fun readAutoTime(): Result<Boolean?> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Api30AutoTimeReader.getAutoTimeEnabled(handle.dpm, handle.admin)
        } else {
            @Suppress("DEPRECATION")
            Settings.Global.getString(contentResolver, Settings.Global.AUTO_TIME)?.toIntOrNull()?.let { it != 0 }
        }
    }
}

/** Isolated API 30+ reader so API 24–29 runtimes never verify against `DevicePolicyManager.getAutoTimeEnabled`. */
@RequiresApi(Build.VERSION_CODES.R)
private object Api30AutoTimeReader {
    fun getAutoTimeEnabled(dpm: DevicePolicyManager, admin: ComponentName): Boolean = dpm.getAutoTimeEnabled(admin)
}
