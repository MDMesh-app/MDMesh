package com.mdmesh.policy.wifi

import android.content.Context
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import com.mdmesh.policy.PolicyOutcome

/** The Wi-Fi networks a configuration keeps on the device (`config.apply.wifiNetworks`). Never throws. */
interface WifiNetworks {
    /** Adds the network, or updates it in place when the device has one with that name. */
    fun set(ssid: String, security: String, password: String?, hidden: Boolean): PolicyOutcome

    /** Whether the device has a network with this name. */
    fun isConfigured(ssid: String): Boolean

    /** Removes it. Deferred while the device is connected to it: that would cut it off. A missing one is applied. */
    fun remove(ssid: String): PolicyOutcome

    companion object {
        const val CAPABILITY_KEY = "wifiNetworks"
        const val IN_USE = "connected to it, removed once the device is on another network"
    }
}

object UnsupportedWifiNetworks : WifiNetworks {
    override fun set(ssid: String, security: String, password: String?, hidden: Boolean): PolicyOutcome =
        PolicyOutcome.Unsupported
    override fun isConfigured(ssid: String) = false
    override fun remove(ssid: String): PolicyOutcome = PolicyOutcome.Unsupported
}

/**
 * Device Owner only: `WifiManager.addNetwork`, `updateNetwork` and `removeNetwork` are deprecated, and a no-op for
 * other apps from API 29, but a Device Owner keeps them. `addNetworkSuggestions` is not used: it only suggests a
 * network to the system, which a locked-down device may never join. The configured-networks list is read by name; its
 * passwords are never returned, so a changed one can't be told from the list.
 */
@Suppress("DEPRECATION") // see above
class DeviceOwnerWifiNetworks(context: Context, private val handle: DpmHandle) : WifiNetworks {
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private fun deviceOwner() = handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    private fun find(ssid: String): WifiConfiguration? =
        wifi.configuredNetworks.orEmpty().firstOrNull { it.SSID == "\"$ssid\"" }

    override fun isConfigured(ssid: String) = runCatching { find(ssid) != null }.getOrDefault(false)

    @Suppress("ReturnCount")
    override fun set(ssid: String, security: String, password: String?, hidden: Boolean): PolicyOutcome {
        if (!deviceOwner()) return PolicyOutcome.Unsupported
        val config = WifiConfiguration().apply {
            SSID = "\"$ssid\""
            hiddenSSID = hidden
            when (security) {
                "open" -> allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                "wpa2" -> preSharedKey = "\"$password\""
                "wpa3" -> {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return PolicyOutcome.Unsupported
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.SAE)
                    preSharedKey = "\"$password\""
                }
                else -> return PolicyOutcome.Unsupported
            }
        }
        return runCatching {
            val existing = find(ssid)
            val id = if (existing != null) wifi.updateNetwork(config.apply { networkId = existing.networkId })
            else wifi.addNetwork(config)
            // addNetwork leaves it disabled; enabling it (without forcing a connection) lets the device join it.
            if (id == -1 || !wifi.enableNetwork(id, false)) PolicyOutcome.Failed("Android rejected the network")
            else PolicyOutcome.Applied
        }.getOrElse { PolicyOutcome.Failed(it.message ?: "Wi-Fi network failed") }
    }

    @Suppress("ReturnCount")
    override fun remove(ssid: String): PolicyOutcome {
        if (!deviceOwner()) return PolicyOutcome.Unsupported
        return runCatching {
            val existing = find(ssid) ?: return PolicyOutcome.Applied
            when {
                wifi.connectionInfo?.networkId == existing.networkId ->
                    PolicyOutcome.Deferred(WifiNetworks.IN_USE)
                wifi.removeNetwork(existing.networkId) -> PolicyOutcome.Applied
                else -> PolicyOutcome.Failed("Android rejected the removal")
            }
        }.getOrElse { PolicyOutcome.Failed(it.message ?: "Wi-Fi network failed") }
    }
}
