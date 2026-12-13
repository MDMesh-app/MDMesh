package com.mdmesh.policy.wifi

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.TogglePolicy

/**
 * Capability-abstracted Wi-Fi control — the one fully worked example of the
 * capability-abstraction layer in this scaffold.
 *
 * Two concrete strategies implement this, branching on `Build.VERSION.SDK_INT`:
 *  - [com.mdmesh.policy.wifi.ModernWifiPolicy] (API 30+) adds
 *    `DISALLOW_CONFIG_WIFI`. Its [setUserChangesBlocked] sets the configured-networks
 *    lockdown, but nothing calls [setUserChangesBlocked], so `wifi` never sets the lockdown.
 *  - [com.mdmesh.policy.wifi.LegacyWifiPolicy] (API 24–29) falls back to the
 *    older user-restriction path.
 *
 * [WifiPolicyFactory] selects the right one once, when Wi-Fi control is first
 * supported (see [com.mdmesh.policy.TogglePolicyResolver]). Feature code only
 * ever sees this interface. A configuration that stops managing the key lifts
 * the lock ([release] is an Allow).
 */
interface WifiPolicy : TogglePolicy, ReleasablePolicy {

    override fun release(): PolicyOutcome = setEnabled(true)

    /**
     * Allow (`true`) or lock (`false`) the Wi-Fi settings. Does not switch the radio: that is the separate
     * `wifiRadio` policy ([WifiRadioPolicy]). (from [TogglePolicy])
     */
    override fun setEnabled(enabled: Boolean): PolicyOutcome

    /** Lock the user out of changing Wi-Fi configuration. */
    fun setUserChangesBlocked(blocked: Boolean): PolicyOutcome

    companion object {
        const val CAPABILITY_KEY = "wifi"
    }
}
