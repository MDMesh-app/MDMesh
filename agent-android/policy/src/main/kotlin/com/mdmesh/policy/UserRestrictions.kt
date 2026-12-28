/*
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * The USB restriction pair is based on lockUsbStorage in hmdm-android Utils.java and
 * changed for MDMesh: rewritten in Kotlin as a key lookup; the rest is new.
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 * Modifications Copyright (C) 2026 the MDMesh contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.mdmesh.policy

/**
 * Pure, side-effect-free mapping from a capability key to the
 * [android.os.UserManager] `DISALLOW_*` restriction keys that implement it, plus
 * the minimum SDK at which that restriction set becomes meaningful.
 *
 * Splitting this out of the (DPM-touching) strategies makes the *decision* —
 * which restrictions, and whether this SDK supports them — independently unit
 * testable on the JVM. The strategies just call [forKey] and add/clear the
 * returned set; they hold no policy knowledge themselves.
 *
 * Restriction key strings are duplicated as literals (rather than referencing the
 * `UserManager.DISALLOW_*` constants) so this file carries no Android dependency
 * and runs under a plain JVM test. The values are part of the stable Android API.
 */
object UserRestrictions {

    // String values mirror android.os.UserManager constants exactly.
    const val DISALLOW_BLUETOOTH = "no_bluetooth"
    const val DISALLOW_USB_FILE_TRANSFER = "no_usb_file_transfer"
    const val DISALLOW_MOUNT_PHYSICAL_MEDIA = "no_physical_media"
    const val DISALLOW_FACTORY_RESET = "no_factory_reset"
    const val DISALLOW_SAFE_BOOT = "no_safe_boot"
    const val DISALLOW_CONFIG_LOCATION = "no_config_location"
    const val DISALLOW_CONFIG_WIFI = "no_config_wifi"
    const val DISALLOW_CONFIG_MOBILE_NETWORKS = "no_config_mobile_networks"
    const val DISALLOW_DATA_ROAMING = "no_data_roaming"
    const val DISALLOW_AIRPLANE_MODE = "no_airplane_mode"
    const val DISALLOW_CONFIG_TETHERING = "no_config_tethering"
    const val DISALLOW_OUTGOING_CALLS = "no_outgoing_calls"
    const val DISALLOW_SMS = "no_sms"
    const val DISALLOW_NETWORK_RESET = "no_network_reset"
    const val DISALLOW_BLUETOOTH_SHARING = "no_bluetooth_sharing"
    const val DISALLOW_CONFIG_DATE_TIME = "no_config_date_time"

    /**
     * Blocks adding and removing accounts; accounts already on the device stay. As Android documents, an installed
     * authenticator can still add accounts itself (`AccountManager.addAccountExplicitly`).
     */
    const val DISALLOW_MODIFY_ACCOUNTS = "no_modify_accounts"

    /** `DISALLOW_MODIFY_ACCOUNTS` was added in API 18 (below the module floor). */
    private const val MODIFY_ACCOUNTS_MIN_SDK = 18

    /** Module floor (Android 7.0, API 24). */
    private const val MODULE_FLOOR_MIN_SDK = 24

    /** `DISALLOW_BLUETOOTH_SHARING` was added in API 26 (Android 8.0). */
    private const val BLUETOOTH_SHARING_MIN_SDK = 26

    /** `DISALLOW_AIRPLANE_MODE` and `DISALLOW_CONFIG_DATE_TIME` were added in API 28 (Android 9). */
    private const val API_28_MIN_SDK = 28

    /** API 33. Used by the `wifiRadio` policy (not by [forKey]: it is added only on "off"). */
    const val DISALLOW_CHANGE_WIFI_STATE = "no_change_wifi_state"

    /**
     * API 21. Used by the `usbDebugging` policy (not by [forKey]: it also manages `ADB_ENABLED` / `adb_wifi_enabled`).
     */
    const val DISALLOW_DEBUGGING_FEATURES = "no_debugging_features"

    /**
     * API 14 (per-user; used by `installUnknownSources` on API 24–28 and by the kiosk guard).
     */
    const val DISALLOW_INSTALL_UNKNOWN_SOURCES = "no_install_unknown_sources"

    /**
     * API 29 (device-wide; used by `installUnknownSources` on API 29+ and by the kiosk guard).
     */
    const val DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY = "no_install_unknown_sources_globally"

    /**
     * API 21. Used by the `uninstallApps` policy (not by [forKey]: managed-app uninstalls coordinate via
     * `UninstallAppsHold`).
     */
    const val DISALLOW_UNINSTALL_APPS = "no_uninstall_apps"

    /**
     * API 29. Used by the `privateDns` policy when `lock == true`.
     */
    const val DISALLOW_CONFIG_PRIVATE_DNS = "no_config_private_dns"

    /**
     * The capability keys that are a [UserRestrictionToggle], with the setting's name for outcome reasons. Their
     * restrictions have no other writer: never one that another policy, the kiosk or the wipe also sets.
     */
    val TOGGLE_KEYS = mapOf(
        "bluetooth" to "Bluetooth",
        "usbStorage" to "USB storage",
        "modifyAccounts" to "Accounts",
        "mobileNetworks" to "Mobile network settings",
        "dataRoaming" to "Data roaming",
        "airplaneMode" to "Airplane mode",
        "tethering" to "Tethering and hotspot",
        "outgoingCalls" to "Outgoing calls",
        "sms" to "SMS",
        "networkReset" to "Network reset",
        "bluetoothSharing" to "Bluetooth sharing",
        "dateTime" to "Date and time",
    )

    private val RESTRICTIONS_BY_KEY = mapOf(
        "bluetooth" to setOf(DISALLOW_BLUETOOTH),
        "usbStorage" to setOf(DISALLOW_USB_FILE_TRANSFER, DISALLOW_MOUNT_PHYSICAL_MEDIA),
        "factoryReset" to setOf(DISALLOW_FACTORY_RESET),
        "safeBoot" to setOf(DISALLOW_SAFE_BOOT),
        "modifyAccounts" to setOf(DISALLOW_MODIFY_ACCOUNTS),
        "mobileNetworks" to setOf(DISALLOW_CONFIG_MOBILE_NETWORKS),
        "dataRoaming" to setOf(DISALLOW_DATA_ROAMING),
        "airplaneMode" to setOf(DISALLOW_AIRPLANE_MODE),
        "tethering" to setOf(DISALLOW_CONFIG_TETHERING),
        "outgoingCalls" to setOf(DISALLOW_OUTGOING_CALLS),
        "sms" to setOf(DISALLOW_SMS),
        "networkReset" to setOf(DISALLOW_NETWORK_RESET),
        "bluetoothSharing" to setOf(DISALLOW_BLUETOOTH_SHARING),
        "dateTime" to setOf(DISALLOW_CONFIG_DATE_TIME),
    )

    /**
     * The set of `DISALLOW_*` restriction keys backing a capability, or `null` if
     * the capability is not implemented via user restrictions.
     */
    fun forKey(capabilityKey: String): Set<String>? = RESTRICTIONS_BY_KEY[capabilityKey]

    /**
     * The minimum SDK (API level) at which the restriction(s) for a capability
     * key are honoured as a Device-Owner user restriction.
     *
     *  - `DISALLOW_BLUETOOTH` was added in API 26 (O).
     *  - The USB-storage restrictions exist from API 21, so the module floor
     *    (API 24) is sufficient.
     *  - `DISALLOW_FACTORY_RESET` exists from API 21, so the module floor is
     *    sufficient. It is only *enforced* on a Device/Profile Owner.
     *  - `DISALLOW_SAFE_BOOT` was added in API 23 (M), below the module floor.
     *    It is device-wide, so only a Device Owner can set it.
     *  - `DISALLOW_MODIFY_ACCOUNTS` exists from API 18, so the module floor is
     *    sufficient.
     *  - `DISALLOW_AIRPLANE_MODE` was added in API 28 (P); `DISALLOW_BLUETOOTH_SHARING`
     *    was added in API 26 (O); the remaining cellular and connectivity restrictions
     *    are supported from the module floor (API 24).
     *
     * Plain `Int` literals (not `Build.VERSION_CODES`) so this stays a pure JVM
     * function, unit-testable without the Android `Build` stub. Returns `null`
     * for keys this helper does not own.
     */
    fun minSdkForKey(capabilityKey: String): Int? = when (capabilityKey) {
        "bluetooth" -> 26
        "usbStorage" -> 21
        "factoryReset" -> 21
        "safeBoot" -> 23
        "modifyAccounts" -> MODIFY_ACCOUNTS_MIN_SDK
        "mobileNetworks", "dataRoaming", "tethering", "outgoingCalls", "sms", "networkReset" -> MODULE_FLOOR_MIN_SDK
        "bluetoothSharing" -> BLUETOOTH_SHARING_MIN_SDK
        "airplaneMode", "dateTime" -> API_28_MIN_SDK
        else -> null
    }
}
