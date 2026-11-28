// WifiConfiguration and WifiManager.addNetwork are deprecated for ordinary apps, not for a Device Owner (see join).
@file:Suppress("DEPRECATION")

package com.mdmesh.agent.provisioning

import android.content.Context
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.util.Log

/**
 * The Wi-Fi an enrollment QR can carry (`android.app.extra.PROVISIONING_WIFI_*`), joined by the agent itself on the
 * adb path ([FileProvisioning]), where no setup wizard reads those keys. Same values as the QR: SSID without quotes,
 * security `WPA`, `WEP` or `NONE` (EAP needs certificates, which an enroll.json can't carry), the password in clear.
 */
internal data class ProvisioningWifi(
    val ssid: String,
    val security: String,
    val password: String?,
    val hidden: Boolean,
) {
    /** What [join] can set up: EAP, an unknown type, or a secured network without a password is left out. */
    val joinable: Boolean
        get() = when (security) {
            NONE -> true
            WPA, WEP -> !password.isNullOrEmpty()
            else -> false
        }

    override fun toString(): String = "ProvisioningWifi(ssid=$ssid, security=$security, hidden=$hidden)"

    companion object {
        const val KEY_SSID = "android.app.extra.PROVISIONING_WIFI_SSID"
        const val KEY_SECURITY = "android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE"
        const val KEY_PASSWORD = "android.app.extra.PROVISIONING_WIFI_PASSWORD"
        const val KEY_HIDDEN = "android.app.extra.PROVISIONING_WIFI_HIDDEN"

        const val WPA = "WPA"
        const val WEP = "WEP"
        const val NONE = "NONE"

        private const val TAG = "ProvisioningWifi"
        private const val NO_NETWORK = -1
        private val HEX = Regex("^[0-9A-Fa-f]+$")
        private const val PSK_HEX_LENGTH = 64
        private val WEP_HEX_LENGTHS = setOf(10, 26, 58)

        /** A WPA passphrase, or a 64-digit hex PSK as is. */
        internal fun wpaKey(password: String): String =
            if (password.length == PSK_HEX_LENGTH && HEX.matches(password)) password else "\"$password\""

        /** A WEP key: 10, 26 or 58 hex digits as is, anything else (5, 13 or 29 characters) as ASCII. */
        internal fun wepKey(password: String): String =
            if (password.length in WEP_HEX_LENGTHS && HEX.matches(password)) password else "\"$password\""

        /** The network as Android stores it. */
        internal fun configurationOf(wifi: ProvisioningWifi): WifiConfiguration = WifiConfiguration().apply {
            SSID = "\"${wifi.ssid}\""
            hiddenSSID = wifi.hidden
            when (wifi.security) {
                WPA -> {
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
                    preSharedKey = wpaKey(wifi.password.orEmpty())
                }
                WEP -> {
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                    allowedAuthAlgorithms.set(WifiConfiguration.AuthAlgorithm.OPEN)
                    allowedAuthAlgorithms.set(WifiConfiguration.AuthAlgorithm.SHARED)
                    wepKeys[0] = wepKey(wifi.password.orEmpty())
                    wepTxKeyIndex = 0
                }
                else -> allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
            }
        }

        /**
         * Turns Wi-Fi on, saves the network and connects to it. Android 10+ refuses addNetwork, enableNetwork and
         * setWifiEnabled to ordinary apps, but not to the Device Owner, which this runs as. True when it was saved.
         */
        fun join(context: Context, wifi: ProvisioningWifi): Boolean {
            if (!wifi.joinable) {
                Log.w(TAG, "Wi-Fi ${wifi.ssid} not joined: security ${wifi.security} without what it needs")
                return false
            }
            val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val id = manager?.let {
                if (!it.isWifiEnabled) it.setWifiEnabled(true)
                it.addNetwork(configurationOf(wifi))
            } ?: NO_NETWORK
            if (id == NO_NETWORK) {
                Log.w(TAG, "Wi-Fi ${wifi.ssid} could not be saved")
            } else {
                manager?.enableNetwork(id, true)
                manager?.reconnect()
                Log.i(TAG, "Wi-Fi ${wifi.ssid} saved and connecting")
            }
            return id != NO_NETWORK
        }
    }
}
