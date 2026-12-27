package com.mdmesh.core.telemetry

import android.net.LinkProperties
import android.net.wifi.ScanResult
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiInfo
import android.telephony.TelephonyManager
import com.mdmesh.core.testing.protoVector
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NetworkTelemetryVectorsTest {

    @Test
    fun `mac normalization matches shared proto vectors`() {
        val vectors = protoVector("network-telemetry.json")
        for (entry in vectors.getValue("macAddresses").jsonArray) {
            val obj = entry.jsonObject
            val input = obj.getValue("in").jsonPrimitive.content
            val expected = obj.getValue("out").takeUnless { it is JsonNull }?.jsonPrimitive?.content
            assertEquals("MAC vector for '$input'", expected, NetworkTelemetry.normalizeMac(input))
        }
        assertNull(NetworkTelemetry.normalizeMac(null))
    }

    @Test
    @Suppress("DEPRECATION")
    fun `wire tokens cover every enum value in shared proto vectors`() {
        val vectors = protoVector("network-telemetry.json")

        val expectedRandomization = vectors.getValue("wifiMacRandomization").jsonArray
            .map { it.jsonPrimitive.content }.toSet()
        val actualRandomization = listOf(
            WifiConfiguration.RANDOMIZATION_NONE,
            WifiConfiguration.RANDOMIZATION_PERSISTENT,
            WifiConfiguration.RANDOMIZATION_NON_PERSISTENT,
            WifiConfiguration.RANDOMIZATION_AUTO,
        ).mapNotNull(NetworkTelemetry::wifiMacRandomizationName).toSet()
        assertEquals(expectedRandomization, actualRandomization)
        assertNull(NetworkTelemetry.wifiMacRandomizationName(-1))

        val expectedStandards = vectors.getValue("wifiStandard").jsonArray
            .map { it.jsonPrimitive.content }.toSet()
        val actualStandards = listOf(
            ScanResult.WIFI_STANDARD_LEGACY,
            ScanResult.WIFI_STANDARD_11N,
            ScanResult.WIFI_STANDARD_11AC,
            ScanResult.WIFI_STANDARD_11AX,
            ScanResult.WIFI_STANDARD_11BE,
            ScanResult.WIFI_STANDARD_11AD,
        ).mapNotNull(NetworkTelemetry::wifiStandardName).toSet()
        assertEquals(expectedStandards, actualStandards)
        assertNull(NetworkTelemetry.wifiStandardName(ScanResult.WIFI_STANDARD_UNKNOWN))

        val expectedSecurity = vectors.getValue("wifiSecurityType").jsonArray
            .map { it.jsonPrimitive.content }.toSet()
        val actualSecurity = listOf(
            WifiInfo.SECURITY_TYPE_OPEN,
            WifiInfo.SECURITY_TYPE_WEP,
            WifiInfo.SECURITY_TYPE_PSK,
            WifiInfo.SECURITY_TYPE_SAE,
            WifiInfo.SECURITY_TYPE_EAP,
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE,
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT,
            WifiInfo.SECURITY_TYPE_OWE,
            WifiInfo.SECURITY_TYPE_DPP,
            WifiInfo.SECURITY_TYPE_WAPI_PSK,
            WifiInfo.SECURITY_TYPE_WAPI_CERT,
            WifiInfo.SECURITY_TYPE_OSEN,
            WifiInfo.SECURITY_TYPE_PASSPOINT_R1_R2,
            WifiInfo.SECURITY_TYPE_PASSPOINT_R3,
        ).mapNotNull(NetworkTelemetry::wifiSecurityTypeName).toSet()
        assertEquals(expectedSecurity, actualSecurity)
        assertNull(NetworkTelemetry.wifiSecurityTypeName(WifiInfo.SECURITY_TYPE_UNKNOWN))

        val expectedCellular = vectors.getValue("cellularNetworkType").jsonArray
            .map { it.jsonPrimitive.content }.toSet()
        val actualCellular = listOf(
            TelephonyManager.NETWORK_TYPE_NR,
            TelephonyManager.NETWORK_TYPE_LTE,
            TelephonyManager.NETWORK_TYPE_HSPAP,
            TelephonyManager.NETWORK_TYPE_EDGE,
        ).mapNotNull(NetworkTelemetry::cellularNetworkTypeName).toSet()
        assertEquals(expectedCellular, actualCellular)
        assertNull(NetworkTelemetry.cellularNetworkTypeName(TelephonyManager.NETWORK_TYPE_UNKNOWN))
    }

    @Test
    fun `extractLinkDetails extracts ipv4, global ipv6, preferred ipv4 gateway, and capped dns`() {
        val lp = LinkProperties().apply {
            interfaceName = "wlan0"
            setLinkAddresses(
                listOf(
                    testLinkAddress("127.0.0.1", 8),
                    testLinkAddress("169.254.1.5", 16),
                    testLinkAddress("10.20.4.51", 24),
                    testLinkAddress("fe80::1234", 64),
                    testLinkAddress("2001:db8::51", 64),
                ),
            )
            addRoute(testDefaultRoute("::", "2001:db8::1", "wlan0"))
            addRoute(testDefaultRoute("0.0.0.0", "10.20.4.1", "wlan0"))
            setDnsServers(
                listOf("10.20.0.10", "10.20.0.11", "10.20.0.10", "1.1.1.1", "8.8.8.8", "9.9.9.9")
                    .map(InetAddress::getByName),
            )
        }

        val details = NetworkTelemetry.extractLinkDetails(lp)

        assertEquals("10.20.4.51", details.ipv4)
        assertEquals(InetAddress.getByName("2001:db8::51"), InetAddress.getByName(details.ipv6))
        assertEquals("10.20.4.1", details.gateway)
        assertEquals(listOf("10.20.0.10", "10.20.0.11", "1.1.1.1", "8.8.8.8"), details.dnsServers)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `selectActiveWifiConfig prefers networkId and falls back to normalized ssid`() {
        val corp = WifiConfiguration().apply {
            networkId = 7
            SSID = "\"CorpWiFi\""
        }
        val guest = WifiConfiguration().apply {
            networkId = 9
            SSID = "\"Guest\""
        }

        assertEquals(
            corp,
            NetworkTelemetry.selectActiveWifiConfig(listOf(guest, corp), networkId = 7, ssid = "Guest"),
        )
        assertEquals(
            corp,
            NetworkTelemetry.selectActiveWifiConfig(listOf(guest, corp), networkId = -1, ssid = "CorpWiFi"),
        )
        assertNull(NetworkTelemetry.selectActiveWifiConfig(listOf(guest, corp), networkId = -1, ssid = null))
    }
}
