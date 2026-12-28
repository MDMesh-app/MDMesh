/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.usbdebugging

import android.content.ContentResolver
import android.os.Build
import android.provider.Settings
import com.mdmesh.devicepolicy.DpmWrites
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.policy.UserRestrictions

/** Platform surface [UsbDebuggingPolicy] needs so its AOSP ordering and readback logic run in plain JVM tests. */
interface UsbDebuggingSettings {
    /** Reads a `Settings.Global` integer setting, or `null` when absent. */
    fun getGlobalInt(name: String): Int?

    /** Writes a `Settings.Global` setting via [DpmWrites.globalSetting]. */
    fun setGlobalSetting(name: String, value: String)
}

/** [UsbDebuggingSettings] backed by Android's [ContentResolver] and [DpmWrites]. */
class AndroidUsbDebuggingSettings(
    private val resolver: ContentResolver,
    private val writes: DpmWrites,
) : UsbDebuggingSettings {
    override fun getGlobalInt(name: String): Int? = try {
        Settings.Global.getInt(resolver, name)
    } catch (_: Settings.SettingNotFoundException) {
        null
    }

    override fun setGlobalSetting(name: String, value: String) {
        writes.globalSetting(name, value)
    }
}

/**
 * `usbDebugging`: controls Android USB debugging (protocol 1.14). Device Owner only, API 24+.
 *
 *  - **Block (`false`)**: adds ONLY `DISALLOW_DEBUGGING_FEATURES` (`no_debugging_features`). AOSP
 *    `applyUserRestriction` already zeroes `Settings.Global.ADB_ENABLED` and `adb_wifi_enabled`. Reads back the
 *    restriction, `adb_enabled == 0`, and (API 30+) `adb_wifi_enabled == 0` (treating absent as 0); returns
 *    [PolicyOutcome.Failed] on any mismatch.
 *  - **On (`true`)**: lifts our `DISALLOW_DEBUGGING_FEATURES` restriction first (AOSP
 *    `UserRestrictionsUtils.isSettingRestrictedForUser` refuses any non-"0" `ADB_ENABLED` write while the
 *    restriction is active), then writes `ADB_ENABLED = "1"` and verifies `adb_enabled == 1`.
 *  - **Release (`Not managed` / absent)**: clears our `DISALLOW_DEBUGGING_FEATURES` restriction, writes
 *    `ADB_ENABLED = "0"`, and on API 30+ writes `adb_wifi_enabled = "0"` so wireless debugging enabled during an
 *    `On` window never survives release. Devices never managed by `usbDebugging` never run [release].
 */
class UsbDebuggingPolicy(
    private val restrictions: RestrictionAccess,
    private val settings: UsbDebuggingSettings,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : TogglePolicy, ReleasablePolicy {

    override val capabilityKey: String = CAPABILITY_KEY

    /** Not wrapped: a throw reaches [com.mdmesh.policy.TogglePolicyResolver] as a probe error (fail closed). */
    override fun isSupported(): Boolean = sdkInt >= MIN_SDK && restrictions.isDeviceOwner()

    override fun setEnabled(enabled: Boolean): PolicyOutcome = runCatching {
        if (enabled) turnOn() else block()
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "usbDebugging setEnabled failed") }

    override fun release(): PolicyOutcome = runCatching {
        releaseInternal()
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "usbDebugging release failed") }

    private fun releaseInternal(): PolicyOutcome {
        if (holdsDebuggingRestriction()) {
            restrictions.clearRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES)
        }
        clearGlobalIfOn(ADB_ENABLED)
        if (sdkInt >= ADB_WIFI_MIN_SDK) {
            clearGlobalIfOn(ADB_WIFI_ENABLED)
        }
        if (restrictions.holdsRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES)) {
            return PolicyOutcome.Failed("Android did not clear DISALLOW_DEBUGGING_FEATURES")
        }
        return verifyDebuggingOff("releasing")
    }

    private fun block(): PolicyOutcome {
        restrictions.addRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES)
        if (!restrictions.hasRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES)) {
            return PolicyOutcome.Failed("Android did not record DISALLOW_DEBUGGING_FEATURES")
        }
        return verifyDebuggingOff("blocking")
    }

    private fun turnOn(): PolicyOutcome {
        if (holdsDebuggingRestriction()) {
            restrictions.clearRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES)
        }
        settings.setGlobalSetting(ADB_ENABLED, VALUE_ON)
        val adb = settings.getGlobalInt(ADB_ENABLED)
        return when {
            adb == 1 -> PolicyOutcome.Applied
            restrictions.hasRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES) ->
                PolicyOutcome.Failed("USB debugging could not be enabled: DISALLOW_DEBUGGING_FEATURES is still active")
            else -> PolicyOutcome.Failed("USB debugging did not turn on ($ADB_ENABLED=${adb ?: "unset"})")
        }
    }

    private fun holdsDebuggingRestriction(): Boolean =
        runCatching { restrictions.holdsRestriction(UserRestrictions.DISALLOW_DEBUGGING_FEATURES) }
            .getOrDefault(true)

    private fun clearGlobalIfOn(name: String) {
        if ((settings.getGlobalInt(name) ?: 0) != 0) {
            settings.setGlobalSetting(name, VALUE_OFF)
        }
    }

    private fun verifyDebuggingOff(action: String): PolicyOutcome {
        val adb = settings.getGlobalInt(ADB_ENABLED) ?: 0
        val adbWifi = if (sdkInt >= ADB_WIFI_MIN_SDK) settings.getGlobalInt(ADB_WIFI_ENABLED) ?: 0 else 0
        return when {
            adb != 0 -> PolicyOutcome.Failed("USB debugging stayed on after $action ($ADB_ENABLED=$adb)")
            adbWifi != 0 ->
                PolicyOutcome.Failed("Wireless debugging stayed on after $action ($ADB_WIFI_ENABLED=$adbWifi)")
            else -> PolicyOutcome.Applied
        }
    }

    companion object {
        const val CAPABILITY_KEY = "usbDebugging"
        const val ADB_ENABLED = "adb_enabled"
        const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
        const val MIN_SDK = 24
        const val ADB_WIFI_MIN_SDK = 30
        private const val VALUE_OFF = "0"
        private const val VALUE_ON = "1"
    }
}

/** Selects [UsbDebuggingPolicy] when the agent is Device Owner on API 24+; null otherwise (never advertised). */
object UsbDebuggingPolicyFactory {
    fun create(
        restrictions: RestrictionAccess,
        settings: UsbDebuggingSettings?,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): UsbDebuggingPolicy? {
        settings ?: return null
        return UsbDebuggingPolicy(restrictions, settings, sdkInt).takeIf { it.isSupported() }
    }
}
