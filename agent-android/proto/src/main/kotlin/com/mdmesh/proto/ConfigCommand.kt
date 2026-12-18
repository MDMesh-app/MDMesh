package com.mdmesh.proto

import kotlinx.serialization.Serializable

/**
 * Payload of `config.apply` (proto/payloads/config-apply.schema.json): the server-computed desired state of the
 * device's configuration. Every field defaults so a newer server can add keys freely.
 *
 * @property revision sha256 of the canonical document; reported back as `appliedConfigRevision` once applied.
 * @property policies only the keys the configuration manages (true = allowed/enabled).
 * @property kiosk present = ensure kiosk with this payload; absent = the configuration does not assert kiosk
 *   (exit only if the previously applied configuration did — see ConfigApplier).
 * @property location capture cadence (`passive`, `active`, or `off` since 1.4), see [DeviceAction.LOCATION_MODE].
 * @property wifiNetworks (1.13) null = not managed; empty = remove every network the agent added. Passwords are in
 *   it: never log the document ([ConfigWifiNetwork.toString] leaves them out).
 * @property connectivity (1.5) present = set the live-connection mode (`adaptive` or `alwaysOn`), the same modes as
 *   [DeviceAction.POWER_MODE]; absent = not managed, the device keeps its mode.
 */
@Serializable
data class ConfigApplyPayload(
    val revision: String = "",
    val configurationId: Int? = null,
    val policies: Map<String, Boolean> = emptyMap(),
    val kiosk: KioskApplyPayload? = null,
    val location: ConfigLocation? = null,
    val connectivity: ConfigConnectivity? = null,
    /** Null = server does not manage app permissions; empty = deliberately release all earlier overrides. */
    val appPermissions: List<ConfigAppPermissions>? = null,
    val wifiNetworks: List<ConfigWifiNetwork>? = null,
)

@Serializable
data class ConfigWifiNetwork(
    val ssid: String,
    /** `open`, `wpa2` (WPA or WPA2 personal) or `wpa3`. */
    val security: String,
    val password: String? = null,
    val hidden: Boolean = false,
) {
    override fun toString() = "ConfigWifiNetwork(ssid=$ssid, security=$security)"

    companion object {
        const val OPEN = "open"
        const val WPA2 = "wpa2"
        const val WPA3 = "wpa3"
    }
}

@Serializable
data class ConfigLocation(val mode: String = DeviceAction.LOCATION_PASSIVE)

@Serializable
data class ConfigConnectivity(val mode: String = DeviceAction.POWER_ADAPTIVE)

@Serializable
data class ConfigAppPermissions(
    val packageName: String,
    /** Exact Android runtime permission names mapped to `grant` or `deny`. */
    val permissions: Map<String, String> = emptyMap(),
)

/** JSON-encoded into `CommandResult.detail` (proto/payloads/config-apply-result.schema.json). */
@Serializable
data class ConfigApplyResult(
    val revision: String,
    /** keys: `policies.<key>`, `kiosk`, `location`, `connectivity` → [ConfigOutcome] strings. */
    val outcomes: Map<String, String>,
)

object ConfigOutcome {
    const val APPLIED = "applied"
    const val UNSUPPORTED = "unsupported"
    fun failed(reason: String): String = "failed: $reason"

    /** 1.4: deliberately not applied now (e.g. Wi-Fi off while Wi-Fi is the only network); does not block. */
    fun deferred(reason: String): String = "deferred: $reason"
    fun isFailed(outcome: String): Boolean = outcome.startsWith("failed")
    fun isDeferred(outcome: String): Boolean = outcome.startsWith("deferred")
}
