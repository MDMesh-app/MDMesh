package com.mdmesh.proto

import kotlinx.serialization.Serializable

/** Full device census reported on check-in. All sub-objects except [dynamic] are nullable: a
 *  collector that lacks its permission (or fails) contributes null, so the snapshot is always valid. */
@Serializable
data class TelemetrySnapshot(
    val dynamic: DynamicState,
    val hardware: HardwareInfo? = null,
    val identity: IdentityInfo? = null,
    val security: SecurityPosture? = null,
)

@Serializable
data class HardwareInfo(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val device: String,
    val osRelease: String,
    val sdkInt: Int,
    val securityPatch: String?,
    val buildFingerprint: String,
    val abis: List<String>,
    val totalRamBytes: Long,
    val totalStorageBytes: Long,
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val densityDpi: Int,
)

/** Sensitive: identity ATTRIBUTES only — the device identity remains the server-issued id. */
@Serializable
data class IdentityInfo(
    val serial: String? = null,
    val imei: List<String> = emptyList(),
    val imsi: List<String> = emptyList(),
    val iccid: List<String> = emptyList(),
    val phoneNumber: List<String> = emptyList(),
    /** Active subscriptions only; no IMEI-slot linkage guarantee. */
    val simSubscriptions: List<SimSubscriptionInfo> = emptyList(),
    /** Factory/hardware Wi-Fi MAC via DevicePolicyManager.getWifiMacAddress (lowercase colon-separated). */
    val wifiMac: String? = null,
)

@Serializable
data class SimSubscriptionInfo(
    val iccid: String? = null,
    val slotIndex: Int? = null,
    val subscriptionId: Int? = null,
    val embedded: Boolean? = null,
    val carrierName: String? = null,
)

@Serializable
data class DynamicState(
    val batteryPct: Int,
    val batteryHealth: String,
    val batteryTempC: Double,
    val batteryVoltageMv: Int,
    val chargingSource: String, // none | ac | usb | wireless
    val freeStorageBytes: Long,
    val freeRamBytes: Long,
    val networkType: String, // wifi | cellular | ethernet | none
    val wifiSsid: String? = null,
    val wifiBssid: String? = null,
    val ipAddress: String? = null,
    val wifiRssi: Int? = null,
    val wifiLinkSpeedMbps: Int? = null,
    val cellularOperator: String? = null,
    val cellularSignalLevel: Int? = null,
    val roaming: Boolean = false,
    val screenOn: Boolean,
    val locked: Boolean,
    val kioskActive: Boolean,
    val foregroundApp: String? = null,
    val uptimeMs: Long,
    val lastBootAt: Long,
    /** Last-known (or freshly-fixed, in active mode) device location; null without permission/fix. */
    val location: LocationDto? = null,
    /** What a configured kiosk that isn't running waits for: `"setupWizard"`, or absent (protocol 1.13). */
    val kioskWaitsFor: String? = null,
    /** Active Wi-Fi network's randomized MAC (Android 10+; omitted when randomization is `"none"`). */
    val wifiRandomizedMac: String? = null,
    /** Active Wi-Fi network's MAC randomization mode (`none` | `persistent` | `nonPersistent` | `auto`, API 33+). */
    val wifiMacRandomization: String? = null,
    /** Active Wi-Fi channel frequency in MHz (e.g. 2437, 5180, 5955). */
    val wifiFrequencyMhz: Int? = null,
    /** Active Wi-Fi generation (`legacy` | `11n` | `11ac` | `11ax` | `11be` | `11ad`, API 30+). */
    val wifiStandard: String? = null,
    /** Active Wi-Fi security type (`open`, `wep`, `wpa2Psk`, `wpa3Sae`, `eap`, ..., API 31+). */
    val wifiSecurityType: String? = null,
    /** First global (non-link-local) IPv6 address on the active network. */
    val ipv6Address: String? = null,
    /** Default route gateway on the active network (IPv4 preferred, IPv6 fallback). */
    val gateway: String? = null,
    /** Active DNS servers reported by LinkProperties (capped at 4). */
    val dnsServers: List<String>? = null,
    /** `true` when a VPN transport is active on the current network; omitted otherwise. */
    val vpnActive: Boolean? = null,
    /** Cellular data generation (`5G` | `LTE` | `3G` | `2G`) when connected over cellular. */
    val cellularNetworkType: String? = null,
)

/** A device location fix. [capturedAt] is the fix's own timestamp (epoch millis), not report time. */
@Serializable
data class LocationDto(
    val lat: Double,
    val lon: Double,
    val accuracyM: Float? = null,
    val provider: String? = null,
    val capturedAt: Long,
)

@Serializable
data class SecurityPosture(
    val storageEncrypted: Boolean,
    val deviceSecure: Boolean,
    val adbEnabled: Boolean,
    val devOptionsEnabled: Boolean,
    val unknownSourcesAllowed: Boolean,
    val patchAgeDays: Int?,
    val isDeviceOwner: Boolean,
    /** Epoch ms when a pending Android OS system update was first received (API 26+, Device Owner). */
    val pendingSystemUpdateAt: Long? = null,
    /** Whether the pending OS update is a security patch: true/false, or null when unknown/none (API 26+). */
    val pendingSystemUpdateSecurityPatch: Boolean? = null,
    /** Whether the active screen lock satisfies current password policy requirements (API 24+, Device Owner). */
    val passwordCompliant: Boolean? = null,
)
