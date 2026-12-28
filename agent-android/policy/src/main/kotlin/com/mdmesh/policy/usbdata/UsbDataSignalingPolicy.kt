/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.usbdata

import android.os.Build
import androidx.annotation.RequiresApi
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.policy.wifi.DpmHandle

/**
 * Platform surface for `usbDataSignaling` so [UsbDataSignalingPolicy] runs in plain JVM tests without Android stubs.
 */
interface UsbDataSignalingControl {
    fun isDeviceOwner(): Boolean
    fun canBeDisabled(): Boolean
    fun isEnabled(): Boolean
    fun setEnabled(enabled: Boolean)
}

/**
 * [UsbDataSignalingControl] backed by [DevicePolicyManager] and [com.mdmesh.devicepolicy.DpmWrites].
 * All API 31+ DPM calls are isolated behind `@RequiresApi(Build.VERSION_CODES.S)` helpers.
 */
class DpmUsbDataSignalingControl(
    private val handle: DpmHandle,
) : UsbDataSignalingControl {
    override fun isDeviceOwner(): Boolean = handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun canBeDisabled(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canBeDisabledApi31()

    override fun isEnabled(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) isEnabledApi31() else true

    override fun setEnabled(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setEnabledApi31(enabled)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun canBeDisabledApi31(): Boolean = handle.dpm.canUsbDataSignalingBeDisabled()

    @RequiresApi(Build.VERSION_CODES.S)
    private fun isEnabledApi31(): Boolean = handle.dpm.isUsbDataSignalingEnabled()

    @RequiresApi(Build.VERSION_CODES.S)
    private fun setEnabledApi31(enabled: Boolean) {
        handle.writes.usbDataSignalingEnabled(enabled)
    }
}

/**
 * `usbDataSignaling`: disables or re-enables wired USB data signaling (API 31+ with USB HAL 1.3).
 *
 *  - **Block (`false`)**: calls `DpmWrites.usbDataSignalingEnabled(false)` and verifies readback via
 *    `isUsbDataSignalingEnabled() == false`. Charging continues; wired file transfer, ADB, and USB peripherals stop.
 *  - **Allow (`true`)**: calls `DpmWrites.usbDataSignalingEnabled(true)` and verifies readback.
 *  - **Release (`Not managed` / absent)**: if USB data signaling is currently disabled, re-enables it and verifies
 *    readback.
 *  - On API < 31 or when `canUsbDataSignalingBeDisabled()` is false, reports [PolicyOutcome.Unsupported] (and is
 *    omitted from `capabilities.policy`).
 */
class UsbDataSignalingPolicy(
    private val control: UsbDataSignalingControl,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : TogglePolicy, ReleasablePolicy {

    override val capabilityKey: String = CAPABILITY_KEY

    /** Not wrapped: a throw reaches [com.mdmesh.policy.TogglePolicyResolver] as a probe error (fail closed). */
    override fun isSupported(): Boolean =
        sdkInt >= MIN_SDK && control.isDeviceOwner() && control.canBeDisabled()

    override fun setEnabled(enabled: Boolean): PolicyOutcome = runCatching {
        if (sdkInt < MIN_SDK || !control.isDeviceOwner() || !control.canBeDisabled()) {
            return@runCatching PolicyOutcome.Unsupported
        }
        control.setEnabled(enabled)
        val actual = control.isEnabled()
        if (actual == enabled) {
            PolicyOutcome.Applied
        } else {
            val wanted = if (enabled) "enabled" else "disabled"
            PolicyOutcome.Failed("USB data signaling did not become $wanted (isUsbDataSignalingEnabled=$actual)")
        }
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "usbDataSignaling setEnabled failed") }

    override fun release(): PolicyOutcome = runCatching {
        if (sdkInt < MIN_SDK || !control.isDeviceOwner() || !control.canBeDisabled()) {
            return@runCatching PolicyOutcome.Unsupported
        }
        if (!control.isEnabled()) {
            control.setEnabled(true)
        }
        val actual = control.isEnabled()
        if (actual) {
            PolicyOutcome.Applied
        } else {
            PolicyOutcome.Failed("USB data signaling stayed disabled after release (isUsbDataSignalingEnabled=false)")
        }
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "usbDataSignaling release failed") }

    companion object {
        const val CAPABILITY_KEY = "usbDataSignaling"
        const val MIN_SDK = 31
    }
}

/** Selects [UsbDataSignalingPolicy] on API 31+ Device Owners whose USB HAL supports disabling signaling. */
object UsbDataSignalingPolicyFactory {
    fun create(
        control: UsbDataSignalingControl?,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): UsbDataSignalingPolicy? {
        control ?: return null
        return UsbDataSignalingPolicy(control, sdkInt).takeIf { it.isSupported() }
    }
}
