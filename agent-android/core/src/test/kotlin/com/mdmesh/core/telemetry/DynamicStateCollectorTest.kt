package com.mdmesh.core.telemetry

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.UserManager
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.kiosk.AndroidUserSetup
import com.mdmesh.core.location.LocationCollector
import com.mdmesh.core.location.LocationModeStore
import com.mdmesh.core.location.LocationPermissionAccess
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowWifiInfo
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DynamicStateCollectorTest {
    @Test fun batteryPercent() {
        assertEquals(25, DynamicStateCollector.batteryPercent(level = 50, scale = 200))
        assertEquals(-1, DynamicStateCollector.batteryPercent(level = 50, scale = 0))
    }

    @Test fun chargingSourceMapping() {
        assertEquals("ac", DynamicStateCollector.chargingSource(BatteryManager.BATTERY_PLUGGED_AC))
        assertEquals("usb", DynamicStateCollector.chargingSource(BatteryManager.BATTERY_PLUGGED_USB))
        assertEquals("wireless", DynamicStateCollector.chargingSource(BatteryManager.BATTERY_PLUGGED_WIRELESS))
        assertEquals("none", DynamicStateCollector.chargingSource(0))
    }

    @Test fun `kioskWaitsFor names the setup wizard only while no kiosk runs`() {
        assertEquals("setupWizard", DynamicStateCollector.kioskWaitsFor(lockTask = false) { true })
        assertNull(DynamicStateCollector.kioskWaitsFor(lockTask = true) { true })
        assertNull(DynamicStateCollector.kioskWaitsFor(lockTask = false) { false })
        assertNull("a read that fails reports nothing", DynamicStateCollector.kioskWaitsFor(lockTask = false) {
            error("prefs")
        })
    }

    @Test fun `screen pinning reads as kiosk active and locked`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val am = context.getSystemService(ActivityManager::class.java)
        shadowOf(am).setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_PINNED)
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val users = context.getSystemService(UserManager::class.java)
        val access = LocationPermissionAccess(context, DpmHandle(dpm, ComponentName(context, "Admin"), users))
        val collector = DynamicStateCollector(
            context,
            LocationCollector(context, LocationModeStore(context), access),
            AndroidUserSetup(context, bootCount = { 1L }),
        )

        val state = collector.collect()

        assertTrue(state.kioskActive)
        assertTrue(state.locked)
        assertNull(state.kioskWaitsFor)
    }

    private fun makeCollector(context: Context): DynamicStateCollector {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val users = context.getSystemService(UserManager::class.java)
        val access = LocationPermissionAccess(context, DpmHandle(dpm, ComponentName(context, "Admin"), users))
        return DynamicStateCollector(
            context,
            LocationCollector(context, LocationModeStore(context), access),
            AndroidUserSetup(context, bootCount = { 1L }),
        )
    }

    @Test fun `ethernet transport reports ethernet type and link properties`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm.activeNetwork
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        shadowOf(cm).setNetworkCapabilities(network, caps)
        val lp = LinkProperties().apply {
            interfaceName = "eth0"
            setLinkAddresses(
                listOf(
                    testLinkAddress("192.168.10.42", 24),
                    testLinkAddress("fe80::1", 64),
                    testLinkAddress("2001:db8::42", 64),
                ),
            )
            addRoute(testDefaultRoute("0.0.0.0", "192.168.10.1", "eth0"))
            setDnsServers(listOf(InetAddress.getByName("192.168.10.1")))
        }
        shadowOf(cm).setLinkProperties(network, lp)

        val state = makeCollector(context).collect()

        assertEquals("ethernet", state.networkType)
        assertEquals("192.168.10.42", state.ipAddress)
        assertEquals(InetAddress.getByName("2001:db8::42"), InetAddress.getByName(state.ipv6Address))
        assertEquals("192.168.10.1", state.gateway)
        assertEquals(listOf("192.168.10.1"), state.dnsServers)
        assertNull(state.vpnActive)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `wifi reports band, standard, security, vpn, and randomized mac only when randomization is active`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm.activeNetwork
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        shadowOf(cm).setNetworkCapabilities(network, caps)
        val lp = LinkProperties().apply {
            interfaceName = "wlan0"
            setLinkAddresses(listOf(testLinkAddress("10.20.4.51", 24)))
            addRoute(testDefaultRoute("0.0.0.0", "10.20.4.1", "wlan0"))
            setDnsServers(listOf(InetAddress.getByName("10.20.0.10")))
        }
        shadowOf(cm).setLinkProperties(network, lp)

        val wm = context.applicationContext.getSystemService(WifiManager::class.java)
        val persistentCfg = WifiConfiguration().apply {
            SSID = "\"CorpWiFi\""
            setMacRandomizationSetting(WifiConfiguration.RANDOMIZATION_PERSISTENT)
            setTestRandomizedMac("DA:A1:19:44:55:66")
        }
        val netId = wm.addNetwork(persistentCfg)

        val info = WifiInfo.Builder()
            .setSsid("\"CorpWiFi\"".toByteArray())
            .setBssid("7C:2E:BD:11:22:33")
            .setRssi(-54)
            .setNetworkId(netId)
            .setCurrentSecurityType(WifiInfo.SECURITY_TYPE_SAE)
            .build()
        val shadowInfo: ShadowWifiInfo = shadowOf(info)
        shadowInfo.setFrequency(5180)
        shadowInfo.setLinkSpeed(866)
        info.setTestWifiStandard(ScanResult.WIFI_STANDARD_11AX)
        shadowOf(wm).setConnectionInfo(info)

        val persistent = makeCollector(context).collect()
        assertEquals("wifi", persistent.networkType)
        assertEquals("CorpWiFi", persistent.wifiSsid)
        assertEquals("7c:2e:bd:11:22:33", persistent.wifiBssid)
        assertEquals("da:a1:19:44:55:66", persistent.wifiRandomizedMac)
        assertEquals("persistent", persistent.wifiMacRandomization)
        assertEquals(5180, persistent.wifiFrequencyMhz)
        assertEquals("11ax", persistent.wifiStandard)
        assertEquals("wpa3Sae", persistent.wifiSecurityType)
        assertEquals("10.20.4.51", persistent.ipAddress)
        assertEquals("10.20.4.1", persistent.gateway)
        assertEquals(listOf("10.20.0.10"), persistent.dnsServers)
        assertEquals(true, persistent.vpnActive)

        // When randomization is explicitly off, omit wifiRandomizedMac so admins aren't misled.
        persistentCfg.networkId = netId
        persistentCfg.setMacRandomizationSetting(WifiConfiguration.RANDOMIZATION_NONE)
        wm.updateNetwork(persistentCfg)
        val none = makeCollector(context).collect()
        assertEquals("none", none.wifiMacRandomization)
        assertNull(none.wifiRandomizedMac)
    }

    @Test fun `cellular reports generation and link ips`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm.activeNetwork
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        shadowOf(cm).setNetworkCapabilities(network, caps)
        val lp = LinkProperties().apply {
            setLinkAddresses(
                listOf(
                    testLinkAddress("100.64.12.8", 24),
                    testLinkAddress("2607:fb90::1", 64),
                ),
            )
        }
        shadowOf(cm).setLinkProperties(network, lp)
        val tm = context.getSystemService(TelephonyManager::class.java)
        shadowOf(tm).setNetworkOperatorName("T-Mobile")
        shadowOf(tm).setDataNetworkType(TelephonyManager.NETWORK_TYPE_NR)

        val state = makeCollector(context).collect()

        assertEquals("cellular", state.networkType)
        assertEquals("T-Mobile", state.cellularOperator)
        assertEquals("5G", state.cellularNetworkType)
        assertEquals("100.64.12.8", state.ipAddress)
        assertEquals(InetAddress.getByName("2607:fb90::1"), InetAddress.getByName(state.ipv6Address))
    }

    @Test fun `no active network reports none safely with null link fields`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        shadowOf(cm).setDefaultNetworkActive(false)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, null)
        shadowOf(cm).setLinkProperties(cm.activeNetwork, null)

        val state = makeCollector(context).collect()

        assertEquals("none", state.networkType)
        assertNull(state.ipAddress)
        assertNull(state.ipv6Address)
        assertNull(state.gateway)
        assertNull(state.dnsServers)
        assertNull(state.wifiRandomizedMac)
        assertNull(state.wifiMacRandomization)
        assertNull(state.vpnActive)
    }
}
