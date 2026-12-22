package com.mdmesh.core.device

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import com.mdmesh.proto.WifiNetworkSpec

/**
 * Saves and removes Wi-Fi networks on the device. `addNetwork` / `removeNetwork` are deprecated in API 29 but the
 * Device Owner is exempt, and may also remove networks the user saved.
 *
 * Every method throws [IllegalStateException] with a reason for the console when it can't do what it was asked.
 */
class WifiNetworkWriter(
    private val context: Context,
    private val isDeviceOwner: () -> Boolean,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) {

    /**
     * Saves [spec] and returns its network id. A saved network with the same name and security is updated. Before
     * Android 10 the device joins it only once [enable]d, and before Android 8 it lasts a restart only once [persist]
     * succeeds.
     */
    @Suppress("DEPRECATION") // see the class doc
    fun add(spec: WifiNetworkSpec): Int {
        val wifi = ownWifi()
        problem(spec, sdkInt)?.let { throw IllegalStateException(it) }
        val id = wifi.addNetwork(configurationOf(spec, sdkInt))
        check(id != -1) { if (spec.security == WEP) WEP_REFUSED else REFUSED }
        return id
    }

    /** Before Android 10 a network added by an app starts disabled: enables [networkId], without joining it now. */
    @Suppress("DEPRECATION") // see the class doc
    fun enable(networkId: Int) {
        if (sdkInt < Build.VERSION_CODES.Q) check(ownWifi().enableNetwork(networkId, false)) { NOT_ENABLED }
    }

    /** Removes the saved network [networkId]. */
    @Suppress("DEPRECATION") // see the class doc
    fun remove(networkId: Int) {
        val wifi = ownWifi()
        check(wifi.removeNetwork(networkId)) { NOT_REMOVED }
        persist()
    }

    /** Makes the saved networks as they are now last a restart: before Android 8 only saveConfiguration does. */
    @Suppress("DEPRECATION") // see the class doc
    fun persist() {
        if (sdkInt < Build.VERSION_CODES.O) check(ownWifi().saveConfiguration()) { NOT_SAVED }
    }

    private fun ownWifi(): WifiManager {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        checkNotNull(wifi) { NO_WIFI }
        check(isDeviceOwner()) { NOT_DEVICE_OWNER }
        return wifi
    }

    companion object {
        const val NO_WIFI = "this device has no Wi-Fi"
        const val NOT_DEVICE_OWNER =
            "MDMesh is not Device Owner: Android lets only the Device Owner change saved networks"
        const val REFUSED = "Android refused the network"
        const val WEP_REFUSED = "Android refused the WEP network: Android 15 and later can have WEP turned off"
        const val NOT_REMOVED = "Android didn't remove the network: it may be gone already"
        const val NOT_ENABLED = "Android didn't enable the network, so the device won't join it"
        const val NOT_SAVED = "Android didn't save the Wi-Fi settings, so the change wouldn't last a restart"

        const val OPEN = "open"
        const val WEP = "wep"
        const val WPA = "wpa"
        const val WPA3 = "wpa3"

        private const val MAX_SSID_BYTES = 32
        private const val MIN_PASSPHRASE = 8
        private const val MAX_PASSPHRASE = 63
        private const val HEX_KEY_LENGTH = 64
        private val PRINTABLE_ASCII = ' '..'~'
        private val HEX_KEY = Regex("[0-9A-Fa-f]{$HEX_KEY_LENGTH}")
        private val WEP_ASCII_LENGTHS = setOf(5, 13) // 64- and 128-bit keys
        private val WEP_HEX_KEY = Regex("[0-9A-Fa-f]{10}|[0-9A-Fa-f]{26}")

        /** Why [spec] can't be saved on Android [sdkInt], or null when it can. */
        fun problem(spec: WifiNetworkSpec, sdkInt: Int): String? = when {
            spec.ssid.isEmpty() || spec.ssid.toByteArray(Charsets.UTF_8).size > MAX_SSID_BYTES ->
                "the network name must be 1 to 32 bytes"
            spec.security !in setOf(OPEN, WEP, WPA, WPA3) -> "unsupported security type: ${spec.security}"
            spec.security == WPA3 && sdkInt < Build.VERSION_CODES.R -> "WPA3 needs Android 11 or later"
            else -> passwordProblem(spec.security, spec.password.orEmpty())
        }

        private fun passwordProblem(security: String, password: String): String? {
            val passphrase = password.length in MIN_PASSPHRASE..MAX_PASSPHRASE && password.all { it in PRINTABLE_ASCII }
            return when {
                security == OPEN -> "an open network takes no password".takeIf { password.isNotEmpty() }
                security == WEP -> "a WEP key must be 5 or 13 characters, or 10 or 26 hex digits".takeIf {
                    !WEP_HEX_KEY.matches(password) &&
                        !(password.length in WEP_ASCII_LENGTHS && password.all { it in PRINTABLE_ASCII })
                }
                security == WPA3 -> "a WPA3 password must be 8 to 63 characters".takeIf { !passphrase }
                passphrase || HEX_KEY.matches(password) -> null
                else -> "a WPA password must be 8 to 63 characters, or 64 hex digits"
            }
        }

        /** The platform form of a [spec] that passed [problem]. */
        @Suppress("DEPRECATION") // the key fields are the only way to set a network's key
        @SuppressLint("NewApi") // sdkInt is Build.VERSION.SDK_INT; only tests pass another
        fun configurationOf(spec: WifiNetworkSpec, sdkInt: Int): WifiConfiguration = WifiConfiguration().apply {
            SSID = quoted(spec.ssid)
            hiddenSSID = spec.hidden
            val password = spec.password.orEmpty()
            when (spec.security) {
                OPEN -> Unit
                WEP -> {
                    wepKeys[0] = if (WEP_HEX_KEY.matches(password)) password else quoted(password)
                    wepTxKeyIndex = 0
                }
                else -> preSharedKey = if (HEX_KEY.matches(password)) password else quoted(password)
            }
            if (sdkInt >= Build.VERSION_CODES.R) {
                setSecurityParams(securityTypeOf(spec.security))
            } else {
                setLegacySecurity(spec.security)
            }
        }

        private fun securityTypeOf(security: String): Int = when (security) {
            OPEN -> WifiConfiguration.SECURITY_TYPE_OPEN
            WEP -> WifiConfiguration.SECURITY_TYPE_WEP
            WPA3 -> WifiConfiguration.SECURITY_TYPE_SAE
            else -> WifiConfiguration.SECURITY_TYPE_PSK
        }

        /** Below Android 11 the security goes in the key-management bits (no WPA3 there). */
        @Suppress("DEPRECATION") // the only way below Android 11
        private fun WifiConfiguration.setLegacySecurity(security: String) {
            when (security) {
                OPEN -> allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                WEP -> {
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                    allowedAuthAlgorithms.set(WifiConfiguration.AuthAlgorithm.OPEN)
                    allowedAuthAlgorithms.set(WifiConfiguration.AuthAlgorithm.SHARED)
                }
                else -> allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
            }
        }

        private fun quoted(s: String) = "\"$s\""
    }
}
