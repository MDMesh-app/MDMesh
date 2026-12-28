package com.mdmesh.core.telemetry

import android.annotation.SuppressLint
import android.net.LinkProperties
import android.net.wifi.ScanResult
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiInfo
import android.telephony.TelephonyManager
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale

/**
 * Pure normalization and wire-token mapping for network telemetry.
 * Matches `proto/vectors/network-telemetry.json`.
 */
object NetworkTelemetry {

    private val MAC_REGEX = Regex("^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")
    private val PLACEHOLDER_MACS = setOf(
        "02:00:00:00:00:00",
        "00:00:00:00:00:00",
        "ff:ff:ff:ff:ff:ff",
    )

    private const val MAX_DNS_SERVERS = 4
    private const val OCTET_MASK = 0xff
    private const val SHIFT_8 = 8
    private const val SHIFT_16 = 16
    private const val SHIFT_24 = 24

    data class LinkDetails(
        val ipv4: String? = null,
        val ipv6: String? = null,
        val gateway: String? = null,
        val dnsServers: List<String>? = null,
    ) {
        fun mergeWith(fallback: LinkDetails): LinkDetails = LinkDetails(
            ipv4 = ipv4 ?: fallback.ipv4,
            ipv6 = ipv6 ?: fallback.ipv6,
            gateway = gateway ?: fallback.gateway,
            dnsServers = dnsServers ?: fallback.dnsServers,
        )
    }

    /**
     * Normalizes a colon-separated MAC to lowercase, dropping malformed, zero, broadcast,
     * and Android sentinel values.
     */
    fun normalizeMac(raw: String?): String? {
        val candidate = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
        return candidate.takeIf { MAC_REGEX.matches(it) && it !in PLACEHOLDER_MACS }
    }

    /** Strips Android's surrounding quotes from a Wi-Fi SSID and drops `<unknown ssid>` or blank values. */
    fun cleanSsid(raw: String?): String? =
        raw?.trim()?.trim('"')?.takeIf { it.isNotEmpty() && !it.equals("<unknown ssid>", ignoreCase = true) }

    /** Formats a little-endian IPv4 int (as returned by `WifiInfo.ipAddress`) to dotted-quad text. */
    fun formatIpv4Int(ip: Int): String? = ip.takeIf { it != 0 }?.let {
        "%d.%d.%d.%d".format(
            Locale.ROOT,
            it and OCTET_MASK,
            (it ushr SHIFT_8) and OCTET_MASK,
            (it ushr SHIFT_16) and OCTET_MASK,
            (it ushr SHIFT_24) and OCTET_MASK,
        )
    }

    @Suppress("DEPRECATION")
    @SuppressLint("InlinedApi")
    fun wifiMacRandomizationName(setting: Int): String? = when (setting) {
        WifiConfiguration.RANDOMIZATION_NONE -> "none"
        WifiConfiguration.RANDOMIZATION_PERSISTENT -> "persistent"
        WifiConfiguration.RANDOMIZATION_NON_PERSISTENT -> "nonPersistent"
        WifiConfiguration.RANDOMIZATION_AUTO -> "auto"
        else -> null
    }

    @SuppressLint("InlinedApi")
    fun wifiStandardName(standard: Int): String? = when (standard) {
        ScanResult.WIFI_STANDARD_LEGACY -> "legacy"
        ScanResult.WIFI_STANDARD_11N -> "11n"
        ScanResult.WIFI_STANDARD_11AC -> "11ac"
        ScanResult.WIFI_STANDARD_11AX -> "11ax"
        ScanResult.WIFI_STANDARD_11BE -> "11be"
        ScanResult.WIFI_STANDARD_11AD -> "11ad"
        else -> null
    }

    @SuppressLint("InlinedApi")
    @Suppress("CyclomaticComplexMethod")
    fun wifiSecurityTypeName(securityType: Int): String? = when (securityType) {
        WifiInfo.SECURITY_TYPE_OPEN -> "open"
        WifiInfo.SECURITY_TYPE_WEP -> "wep"
        WifiInfo.SECURITY_TYPE_PSK -> "wpa2Psk"
        WifiInfo.SECURITY_TYPE_SAE -> "wpa3Sae"
        WifiInfo.SECURITY_TYPE_EAP -> "eap"
        WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE -> "wpa3Enterprise"
        WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT -> "wpa3Enterprise192"
        WifiInfo.SECURITY_TYPE_OWE -> "owe"
        WifiInfo.SECURITY_TYPE_DPP -> "dpp"
        WifiInfo.SECURITY_TYPE_WAPI_PSK -> "wapiPsk"
        WifiInfo.SECURITY_TYPE_WAPI_CERT -> "wapiCert"
        WifiInfo.SECURITY_TYPE_OSEN -> "osen"
        WifiInfo.SECURITY_TYPE_PASSPOINT_R1_R2,
        WifiInfo.SECURITY_TYPE_PASSPOINT_R3,
        -> "passpoint"
        else -> null
    }

    @Suppress("DEPRECATION")
    @SuppressLint("InlinedApi")
    fun cellularNetworkTypeName(networkType: Int): String? = when (networkType) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G"
        TelephonyManager.NETWORK_TYPE_LTE,
        TelephonyManager.NETWORK_TYPE_IWLAN,
        -> "LTE"
        TelephonyManager.NETWORK_TYPE_UMTS,
        TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A,
        TelephonyManager.NETWORK_TYPE_HSDPA,
        TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_EVDO_B,
        TelephonyManager.NETWORK_TYPE_EHRPD,
        TelephonyManager.NETWORK_TYPE_HSPAP,
        TelephonyManager.NETWORK_TYPE_TD_SCDMA,
        -> "3G"
        TelephonyManager.NETWORK_TYPE_GPRS,
        TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT,
        TelephonyManager.NETWORK_TYPE_IDEN,
        TelephonyManager.NETWORK_TYPE_GSM,
        -> "2G"
        else -> null
    }

    /** Extracts IPv4, global IPv6, default gateway (IPv4 preferred), and up to 4 DNS servers from [LinkProperties]. */
    fun extractLinkDetails(linkProperties: LinkProperties?): LinkDetails {
        if (linkProperties == null) return LinkDetails()
        val addresses = linkProperties.linkAddresses.mapNotNull { it.address }
        val ipv4 = addresses.filterIsInstance<Inet4Address>().filterNot { it.isLoopbackAddress }
            .let { list -> list.firstOrNull { !it.isLinkLocalAddress } ?: list.firstOrNull() }
            ?.let(::hostText)
        val ipv6 = addresses.filterIsInstance<Inet6Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.let(::hostText)
        val gateways = linkProperties.routes
            .filter { it.isDefaultRoute }
            .mapNotNull { it.gateway }
            .filterNot { it.isAnyLocalAddress }
        val gateway = (gateways.firstOrNull { it is Inet4Address } ?: gateways.firstOrNull())?.let(::hostText)
        val dns = linkProperties.dnsServers
            .mapNotNull(::hostText)
            .distinct()
            .take(MAX_DNS_SERVERS)
            .takeIf { it.isNotEmpty() }
        return LinkDetails(ipv4 = ipv4, ipv6 = ipv6, gateway = gateway, dnsServers = dns)
    }

    /** Matches the active [WifiConfiguration] by `networkId` first, then by normalized SSID. */
    @Suppress("DEPRECATION")
    fun selectActiveWifiConfig(
        configs: List<WifiConfiguration>,
        networkId: Int,
        ssid: String?,
    ): WifiConfiguration? =
        configs.firstOrNull { networkId != -1 && it.networkId == networkId }
            ?: ssid?.let { target -> configs.firstOrNull { cleanSsid(it.SSID) == target } }

    private fun hostText(address: InetAddress): String? =
        address.hostAddress?.substringBefore('%')?.takeIf { it.isNotBlank() }
}
