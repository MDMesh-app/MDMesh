package com.mdmesh.core.config

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.device.WifiNetworkWriter
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.WifiNetworkSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WifiNetworksSectionTest {
    /** Saved networks by `security:ssid`, with their ids. */
    private class FakeNetworks : SavedNetworks {
        val saved = linkedMapOf<String, Int>()
        var canSave = true
        var listable = true
        var onlyConnection: String? = null
        var refuse: String? = null
        var persistFails = false
        var notEnabled: String? = null
        private var nextId = 1

        override fun canSave() = canSave
        override fun save(spec: WifiNetworkSpec): String? {
            check(spec.ssid != refuse) { "Android refused the network" }
            saved.getOrPut("${spec.security}:${spec.ssid}") { nextId++ }
            return WifiNetworkWriter.NOT_ENABLED.takeIf { spec.ssid == notEnabled }
        }
        override fun find(ssid: String, security: String): List<Int>? =
            if (listable) listOfNotNull(saved["$security:$ssid"]) else null
        override fun remove(networkId: Int) {
            check(saved.values.remove(networkId)) { "Android didn't remove the network" }
            persist() // as WifiNetworkWriter does
        }
        override fun isOnlyConnection(ssid: String) = ssid == onlyConnection
        override fun persist() = check(!persistFails) { WifiNetworkWriter.NOT_SAVED }
    }

    private val networks = FakeNetworks()
    private val store = InMemoryConfigStateStore()
    private val wifi = WifiNetworksSection(networks, store, sdkInt = Build.VERSION_CODES.TIRAMISU)

    private val office = WifiNetworkSpec("Office", "wpa", "office-passphrase")
    private val guest = WifiNetworkSpec("Guest", "open")

    /** The section's outcomes for a document with [desired] as its Wi-Fi networks. */
    private fun WifiNetworksSection.applyNetworks(desired: List<WifiNetworkSpec>): Map<String, String> =
        linkedMapOf<String, String>().also {
            apply(SectionRun(ConfigApplyPayload("r", wifiNetworks = desired), emptyList(), emptySet(), it))
        }

    @Test fun `saves the listed networks and records them`() {
        assertEquals(
            mapOf("wifiNetworks.Office" to ConfigOutcome.APPLIED, "wifiNetworks.Guest" to ConfigOutcome.APPLIED),
            wifi.applyNetworks(listOf(office, guest)),
        )
        assertEquals(setOf("wpa:Office", "open:Guest"), networks.saved.keys)
        assertEquals(setOf("wpa:Office", "open:Guest"), store.configWifiNetworks)
    }

    @Test fun `removes a network the configuration saved and no longer lists, never the user's own`() {
        networks.saved["wpa:Home"] = 99 // the user's
        wifi.applyNetworks(listOf(office, guest))
        assertEquals(mapOf("wifiNetworks.Guest" to ConfigOutcome.APPLIED), wifi.applyNetworks(listOf(guest)))
        assertEquals(setOf("wpa:Home", "open:Guest"), networks.saved.keys)
        assertEquals(setOf("open:Guest"), store.configWifiNetworks)
        wifi.applyNetworks(emptyList())
        assertEquals(setOf("wpa:Home"), networks.saved.keys)
        assertTrue(store.configWifiNetworks.isEmpty())
    }

    @Test fun `a changed security saves the new network and removes the old one`() {
        wifi.applyNetworks(listOf(office))
        val r = wifi.applyNetworks(listOf(office.copy(security = "wpa3")))
        assertEquals(mapOf("wifiNetworks.Office" to ConfigOutcome.APPLIED), r)
        assertEquals(setOf("wpa3:Office"), networks.saved.keys)
    }

    @Test fun `a changed security whose old network must wait reports the wait`() {
        wifi.applyNetworks(listOf(office))
        networks.listable = false
        val wpa3 = office.copy(security = "wpa3")
        assertEquals(
            mapOf("wifiNetworks.Office" to ConfigOutcome.deferred(WifiNetworksSection.LOCATION_OFF)),
            wifi.applyNetworks(listOf(wpa3)),
        )
        assertEquals(setOf("wpa:Office", "wpa3:Office"), store.configWifiNetworks)
        networks.listable = true
        assertEquals(mapOf("wifiNetworks.Office" to ConfigOutcome.APPLIED), wifi.applyNetworks(listOf(wpa3)))
        assertEquals(setOf("wpa3:Office"), networks.saved.keys)
    }

    @Test fun `a changed security that doesn't save keeps the old network until it does`() {
        wifi.applyNetworks(listOf(office))
        networks.refuse = "Office"
        val wpa3 = office.copy(security = "wpa3")
        assertEquals(
            mapOf("wifiNetworks.Office" to ConfigOutcome.failed("Android refused the network")),
            wifi.applyNetworks(listOf(wpa3)),
        )
        assertEquals(setOf("wpa:Office"), networks.saved.keys)
        assertEquals(setOf("wpa:Office"), store.configWifiNetworks)
        networks.refuse = null
        assertEquals(mapOf("wifiNetworks.Office" to ConfigOutcome.APPLIED), wifi.applyNetworks(listOf(wpa3)))
        assertEquals(setOf("wpa3:Office"), networks.saved.keys)
        assertEquals(setOf("wpa3:Office"), store.configWifiNetworks)
    }

    @Test fun `a removal waits while Location is off or the network is the only connection, then happens`() {
        wifi.applyNetworks(listOf(office))
        networks.listable = false
        assertEquals(
            ConfigOutcome.deferred(WifiNetworksSection.LOCATION_OFF),
            wifi.applyNetworks(emptyList())["wifiNetworks.Office"],
        )
        networks.listable = true
        networks.onlyConnection = "Office"
        assertEquals(
            ConfigOutcome.deferred(WifiNetworksSection.ONLY_CONNECTION),
            wifi.applyNetworks(emptyList())["wifiNetworks.Office"],
        )
        assertEquals(setOf("wpa:Office"), store.configWifiNetworks)
        networks.onlyConnection = null
        assertEquals(emptyMap<String, String>(), wifi.applyNetworks(emptyList()))
        assertTrue(networks.saved.isEmpty())
        assertTrue(store.configWifiNetworks.isEmpty())
    }

    @Test fun `a network removed by hand is forgotten`() {
        wifi.applyNetworks(listOf(office))
        networks.saved.clear()
        assertEquals(emptyMap<String, String>(), wifi.applyNetworks(emptyList()))
        assertTrue(store.configWifiNetworks.isEmpty())
    }

    @Test fun `a removal Android didn't save is kept until it does`() {
        wifi.applyNetworks(listOf(office))
        networks.persistFails = true
        val failed = ConfigOutcome.failed(WifiNetworkWriter.NOT_SAVED)
        assertEquals(mapOf(WifiNetworksSection.key("Office") to failed), wifi.applyNetworks(emptyList()))
        // Gone from Android's list, but not for good: still recorded, and tried again.
        assertEquals(mapOf(WifiNetworksSection.key("Office") to failed), wifi.applyNetworks(emptyList()))
        assertEquals(setOf("wpa:Office"), store.configWifiNetworks)
        networks.persistFails = false
        assertEquals(emptyMap<String, String>(), wifi.applyNetworks(emptyList()))
        assertTrue(store.configWifiNetworks.isEmpty())
    }

    @Test fun `a network Android didn't save fails, and is still the configuration's to remove`() {
        networks.persistFails = true
        assertEquals(
            mapOf(WifiNetworksSection.key("Office") to ConfigOutcome.failed(WifiNetworkWriter.NOT_SAVED)),
            wifi.applyNetworks(listOf(office)),
        )
        assertEquals(setOf("wpa:Office"), store.configWifiNetworks)
        networks.persistFails = false
        assertEquals(emptyMap<String, String>(), wifi.applyNetworks(emptyList()))
        assertTrue(networks.saved.isEmpty())
        assertTrue(store.configWifiNetworks.isEmpty())
    }

    @Test fun `a network Android didn't enable fails, and is still the configuration's to remove`() {
        networks.notEnabled = "Office"
        assertEquals(
            mapOf(WifiNetworksSection.key("Office") to ConfigOutcome.failed(WifiNetworkWriter.NOT_ENABLED)),
            wifi.applyNetworks(listOf(office)),
        )
        assertEquals(setOf("wpa:Office"), store.configWifiNetworks)
        networks.notEnabled = null
        assertEquals(emptyMap<String, String>(), wifi.applyNetworks(emptyList()))
        assertTrue(networks.saved.isEmpty())
    }

    @Test fun `a refused network fails, WPA3 below Android 11 and a device that can't save are unsupported`() {
        networks.refuse = "Office"
        assertEquals(
            ConfigOutcome.failed("Android refused the network"),
            wifi.applyNetworks(listOf(office))["wifiNetworks.Office"],
        )
        assertTrue(store.configWifiNetworks.isEmpty())
        val old = WifiNetworksSection(networks, store, sdkInt = Build.VERSION_CODES.Q)
        assertEquals(
            ConfigOutcome.UNSUPPORTED,
            old.applyNetworks(listOf(guest.copy(security = "wpa3")))["wifiNetworks.Guest"],
        )
        networks.canSave = false
        assertEquals(mapOf("wifiNetworks.Guest" to ConfigOutcome.UNSUPPORTED), wifi.applyNetworks(listOf(guest)))
    }

    @Suppress("DEPRECATION") // addNetwork and the WifiConfiguration fields: what the agent reads too
    private fun wifiManager(app: Application) = app.getSystemService(Context.WIFI_SERVICE) as WifiManager

    @Suppress("DEPRECATION") // see wifiManager
    @Test fun `on Android, finds a saved network by name and security only while Android lists them`() {
        val app: Application = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val writer = WifiNetworkWriter(app, isDeviceOwner = { true })
        val android = AndroidSavedNetworks(app, writer, isDeviceOwner = { true })
        val id = writer.add(office)
        writer.add(guest)
        writer.add(WifiNetworkSpec("Lab", "wpa3", "lab-passphrase"))
        writer.add(WifiNetworkSpec("Old", "wep", "abcde"))
        // Open, with the WEP ciphers Android allows on every network by default.
        wifiManager(app).addNetwork(
            WifiConfiguration().apply {
                SSID = "\"Cafe\""
                allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                allowedGroupCiphers.set(WifiConfiguration.GroupCipher.WEP40)
                allowedGroupCiphers.set(WifiConfiguration.GroupCipher.WEP104)
            },
        )

        shadowOf(lm).setLocationEnabled(true)
        assertEquals(listOf(id), android.find("Office", "wpa"))
        assertEquals(emptyList<Int>(), android.find("Office", "open"))
        assertEquals(1, android.find("Guest", "open")?.size)
        assertEquals(1, android.find("Lab", "wpa3")?.size)
        assertEquals(1, android.find("Old", "wep")?.size)
        assertEquals(emptyList<Int>(), android.find("Old", "open"))
        assertEquals(1, android.find("Cafe", "open")?.size)
        assertEquals(emptyList<Int>(), android.find("Cafe", "wep"))
        shadowOf(lm).setLocationEnabled(false)
        assertNull(android.find("Office", "wpa"))
        shadowOf(lm).setLocationEnabled(true)
        shadowOf(app).setSystemService(Context.WIFI_SERVICE, null) // no list from Android
        assertNull(android.find("Office", "wpa"))
        assertFalse(AndroidSavedNetworks(app, writer, isDeviceOwner = { false }).canSave())
    }

    @Test fun `on Android, a WEP network the configuration no longer lists is removed`() {
        val app: Application = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager).setLocationEnabled(true)
        val writer = WifiNetworkWriter(app, isDeviceOwner = { true })
        val android = AndroidSavedNetworks(app, writer, isDeviceOwner = { true })
        val section = WifiNetworksSection(android, store, sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val old = WifiNetworkSpec("Old", "wep", "abcde")

        assertEquals(ConfigOutcome.APPLIED, section.applyNetworks(listOf(old))[WifiNetworksSection.key("Old")])
        assertEquals(1, android.find("Old", "wep")?.size)
        section.applyNetworks(emptyList())
        assertEquals(emptyList<Int>(), android.find("Old", "wep"))
        assertTrue(store.configWifiNetworks.isEmpty())
    }
}
