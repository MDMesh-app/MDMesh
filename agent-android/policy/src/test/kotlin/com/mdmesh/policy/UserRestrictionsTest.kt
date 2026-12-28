package com.mdmesh.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic tests for [UserRestrictions]: the capability-key -> restriction-set
 * and capability-key -> min-SDK mappings. No Android types involved, so this runs
 * as a plain JVM test (the strategies that *call* these are DPM-bound and excluded
 * from unit tests, per the module's test policy).
 */
class UserRestrictionsTest {

    @Test
    fun `bluetooth maps to the single DISALLOW_BLUETOOTH restriction`() {
        assertEquals(
            setOf(UserRestrictions.DISALLOW_BLUETOOTH),
            UserRestrictions.forKey("bluetooth"),
        )
    }

    @Test
    fun `usbStorage maps to both file-transfer and physical-media restrictions`() {
        assertEquals(
            setOf(
                UserRestrictions.DISALLOW_USB_FILE_TRANSFER,
                UserRestrictions.DISALLOW_MOUNT_PHYSICAL_MEDIA,
            ),
            UserRestrictions.forKey("usbStorage"),
        )
    }

    @Test
    fun `restriction string values mirror the android UserManager constants`() {
        assertEquals("no_bluetooth", UserRestrictions.DISALLOW_BLUETOOTH)
        assertEquals("no_usb_file_transfer", UserRestrictions.DISALLOW_USB_FILE_TRANSFER)
        assertEquals("no_physical_media", UserRestrictions.DISALLOW_MOUNT_PHYSICAL_MEDIA)
        assertEquals("no_factory_reset", UserRestrictions.DISALLOW_FACTORY_RESET)
        assertEquals("no_safe_boot", UserRestrictions.DISALLOW_SAFE_BOOT)
        assertEquals("no_config_location", UserRestrictions.DISALLOW_CONFIG_LOCATION)
        assertEquals("no_modify_accounts", UserRestrictions.DISALLOW_MODIFY_ACCOUNTS)
        assertEquals("no_debugging_features", UserRestrictions.DISALLOW_DEBUGGING_FEATURES)
        assertEquals("no_config_mobile_networks", UserRestrictions.DISALLOW_CONFIG_MOBILE_NETWORKS)
        assertEquals("no_data_roaming", UserRestrictions.DISALLOW_DATA_ROAMING)
        assertEquals("no_airplane_mode", UserRestrictions.DISALLOW_AIRPLANE_MODE)
        assertEquals("no_config_tethering", UserRestrictions.DISALLOW_CONFIG_TETHERING)
        assertEquals("no_outgoing_calls", UserRestrictions.DISALLOW_OUTGOING_CALLS)
        assertEquals("no_sms", UserRestrictions.DISALLOW_SMS)
        assertEquals("no_network_reset", UserRestrictions.DISALLOW_NETWORK_RESET)
        assertEquals("no_bluetooth_sharing", UserRestrictions.DISALLOW_BLUETOOTH_SHARING)
        assertEquals("no_install_unknown_sources", UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES)
        assertEquals("no_install_unknown_sources_globally", UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
        assertEquals("no_uninstall_apps", UserRestrictions.DISALLOW_UNINSTALL_APPS)
        assertEquals("no_config_date_time", UserRestrictions.DISALLOW_CONFIG_DATE_TIME)
    }

    @Test
    fun `cellular and connectivity keys map to their UserManager restrictions and min SDK floors`() {
        val expected = listOf(
            Triple("mobileNetworks", UserRestrictions.DISALLOW_CONFIG_MOBILE_NETWORKS, 24),
            Triple("dataRoaming", UserRestrictions.DISALLOW_DATA_ROAMING, 24),
            Triple("airplaneMode", UserRestrictions.DISALLOW_AIRPLANE_MODE, 28),
            Triple("tethering", UserRestrictions.DISALLOW_CONFIG_TETHERING, 24),
            Triple("outgoingCalls", UserRestrictions.DISALLOW_OUTGOING_CALLS, 24),
            Triple("sms", UserRestrictions.DISALLOW_SMS, 24),
            Triple("networkReset", UserRestrictions.DISALLOW_NETWORK_RESET, 24),
            Triple("bluetoothSharing", UserRestrictions.DISALLOW_BLUETOOTH_SHARING, 26),
            Triple("dateTime", UserRestrictions.DISALLOW_CONFIG_DATE_TIME, 28),
        )
        for ((key, restriction, minSdk) in expected) {
            assertTrue("$key is registered in TOGGLE_KEYS", key in UserRestrictions.TOGGLE_KEYS)
            assertEquals(setOf(restriction), UserRestrictions.forKey(key))
            assertEquals(minSdk, UserRestrictions.minSdkForKey(key))
        }
    }

    @Test
    fun `safeBoot maps to the single DISALLOW_SAFE_BOOT restriction`() {
        assertEquals(
            setOf(UserRestrictions.DISALLOW_SAFE_BOOT),
            UserRestrictions.forKey("safeBoot"),
        )
    }

    @Test
    fun `factoryReset maps to the single DISALLOW_FACTORY_RESET restriction`() {
        assertEquals(
            setOf(UserRestrictions.DISALLOW_FACTORY_RESET),
            UserRestrictions.forKey("factoryReset"),
        )
    }

    @Test
    fun `modifyAccounts maps to the single DISALLOW_MODIFY_ACCOUNTS restriction from API 18`() {
        assertEquals(
            setOf(UserRestrictions.DISALLOW_MODIFY_ACCOUNTS),
            UserRestrictions.forKey("modifyAccounts"),
        )
        assertEquals(18, UserRestrictions.minSdkForKey("modifyAccounts"))
    }

    @Test
    fun `keys not implemented via user restrictions return null`() {
        assertNull(UserRestrictions.forKey("camera"))
        assertNull(UserRestrictions.forKey("screenshots"))
        assertNull(UserRestrictions.forKey("wifi"))
        assertNull(UserRestrictions.forKey("unknown"))
        // The registry's unimplemented FRP row is a different capability: setFactoryResetProtectionPolicy
        // (API 30) and not a user restriction, so it must not be served by this mapping.
        assertNull(UserRestrictions.forKey("factoryResetProtection"))
    }

    @Test
    fun `bluetooth requires API 26 because DISALLOW_BLUETOOTH is honoured from O`() {
        assertEquals(26, UserRestrictions.minSdkForKey("bluetooth"))
    }

    @Test
    fun `usbStorage requires only API 21 so the module floor is sufficient`() {
        val min = UserRestrictions.minSdkForKey("usbStorage")
        assertEquals(21, min)
        // The :policy module's minSdk is 24, so usbStorage is always honourable.
        assertTrue("usbStorage min SDK must be <= module minSdk (24)", min!! <= 24)
    }

    @Test
    fun `factoryReset requires only API 21 so the module floor is sufficient`() {
        val min = UserRestrictions.minSdkForKey("factoryReset")
        assertEquals(21, min)
        assertTrue("factoryReset min SDK must be <= module minSdk (24)", min!! <= 24)
    }

    @Test
    fun `safeBoot requires API 23 so the module floor is sufficient`() {
        val min = UserRestrictions.minSdkForKey("safeBoot")
        assertEquals(23, min)
        assertTrue("safeBoot min SDK must be <= module minSdk (24)", min!! <= 24)
    }

    @Test
    fun `every toggle key has both rows, and no restriction another MDMesh feature writes`() {
        val others = UserRestrictions.forKey("factoryReset")!! + UserRestrictions.forKey("safeBoot")!! +
            UserRestrictions.DISALLOW_CONFIG_LOCATION + UserRestrictions.DISALLOW_CHANGE_WIFI_STATE +
            UserRestrictions.DISALLOW_CONFIG_WIFI + UserRestrictions.DISALLOW_DEBUGGING_FEATURES +
            UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES +
            UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY +
            UserRestrictions.DISALLOW_UNINSTALL_APPS
        for (key in UserRestrictions.TOGGLE_KEYS.keys) {
            val restrictions = requireNotNull(UserRestrictions.forKey(key)) { "$key has no forKey row" }
            requireNotNull(UserRestrictions.minSdkForKey(key)) { "$key has no minSdkForKey row" }
            assertEquals("$key shares a restriction", emptySet<String>(), restrictions intersect others)
        }
    }

    @Test
    fun `min SDK is null for keys this helper does not own`() {
        assertNull(UserRestrictions.minSdkForKey("camera"))
        assertNull(UserRestrictions.minSdkForKey("factoryResetProtection"))
        assertNull(UserRestrictions.minSdkForKey("unknown"))
    }
}
