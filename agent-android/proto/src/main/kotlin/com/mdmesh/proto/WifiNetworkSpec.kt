package com.mdmesh.proto

import kotlinx.serialization.Serializable

/**
 * A Wi-Fi network for the agent to save on the device (protocol 1.13).
 *
 * @property ssid the network name, as the user sees it (at most 32 bytes as UTF-8).
 * @property security `open`, `wep`, `wpa` (WPA2 personal) or `wpa3` (WPA3 personal, Android 11 or later).
 * @property password the passphrase for `wpa` / `wpa3`: 8 to 63 printable ASCII characters, or 64 hex digits for
 *   `wpa`. The key for `wep`: 5 or 13 printable ASCII characters, or 10 or 26 hex digits. None for `open`.
 * @property hidden the network doesn't broadcast its name, so the device probes for it.
 */
@Serializable
data class WifiNetworkSpec(
    val ssid: String,
    val security: String,
    val password: String? = null,
    val hidden: Boolean = false,
)
