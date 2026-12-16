package com.mdmesh.policy.wifi

import android.os.Build
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.UserRestrictions

/**
 * Wi-Fi strategy for API 30+ (Android 11+).
 *
 * Locks the Wi-Fi settings with the user restriction. [setUserChangesBlocked] sets the
 * configured-networks lockdown ([DevicePolicyManager.setConfiguredNetworksLockdownState]),
 * but nothing calls it. Kept deliberately small; its writes go through [DpmHandle.writes].
 */
internal class ModernWifiPolicy(
    private val handle: DpmHandle,
) : WifiPolicy {

    override val capabilityKey: String = WifiPolicy.CAPABILITY_KEY

    override fun isSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun setEnabled(enabled: Boolean): PolicyOutcome = runCatching {
        // `wifi` locks or unlocks the Wi-Fi settings only (DISALLOW_CONFIG_WIFI); the radio
        // itself is the separate `wifiRadio` policy (WifiRadioPolicy), so a stored wifi=false
        // never turns a device's Wi-Fi off.
        handle.writes.restriction(UserRestrictions.DISALLOW_CONFIG_WIFI, !enabled)
        PolicyOutcome.Applied
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "modern wifi setEnabled failed") }

    override fun setUserChangesBlocked(blocked: Boolean): PolicyOutcome = runCatching {
        handle.writes.networksLockdown(blocked)
        PolicyOutcome.Applied
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "modern wifi lockdown failed") }
}
