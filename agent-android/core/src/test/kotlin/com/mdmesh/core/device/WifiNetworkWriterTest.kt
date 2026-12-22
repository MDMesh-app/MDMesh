package com.mdmesh.core.device

import android.app.Application
import android.content.Context
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiConfiguration.KeyMgmt
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Pair
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.proto.WifiNetworkSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Suppress("DEPRECATION") // WifiConfiguration fields and configuredNetworks: what the agent reads too
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WifiNetworkWriterTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private fun writer(owner: Boolean = true) = WifiNetworkWriter(app, isDeviceOwner = { owner })

    private fun saved(id: Int): WifiConfiguration = wifi.configuredNetworks.single { it.networkId == id }

    @Test fun `saves a WPA network with its quoted name and password`() {
        val spec = WifiNetworkSpec(ssid = "Office", security = "wpa", password = "correct horse", hidden = true)
        val id = writer().add(spec)
        val c = saved(id)
        assertEquals("\"Office\"", c.SSID)
        assertEquals("\"correct horse\"", c.preSharedKey)
        assertTrue(c.hiddenSSID)
        assertTrue(c.allowedKeyManagement.get(KeyMgmt.WPA_PSK))
    }

    @Test fun `a 64 hex digit key goes in raw`() {
        val key = "a".repeat(64)
        assertEquals(key, saved(writer().add(WifiNetworkSpec("Hex", "wpa", key))).preSharedKey)
    }

    @Test fun `saves open and WPA3 networks with their security`() {
        fun keyMgmt(id: Int) = saved(id).allowedKeyManagement
        assertTrue(keyMgmt(writer().add(WifiNetworkSpec("Guest", "open"))).get(KeyMgmt.NONE))
        assertTrue(keyMgmt(writer().add(WifiNetworkSpec("Lab", "wpa3", "lab-passphrase"))).get(KeyMgmt.SAE))
    }

    @Test fun `saves a WEP network with its key quoted, or raw when hex`() {
        val ascii = saved(writer().add(WifiNetworkSpec("Old", "wep", "abcde")))
        assertEquals("\"abcde\"", ascii.wepKeys[0])
        assertEquals(0, ascii.wepTxKeyIndex)
        assertNull(ascii.preSharedKey)
        assertEquals("0123456789", saved(writer().add(WifiNetworkSpec("Hex", "wep", "0123456789"))).wepKeys[0])
    }

    private fun nougat() = WifiNetworkWriter(app, isDeviceOwner = { true }, sdkInt = Build.VERSION_CODES.N_MR1)

    @Test fun `before Android 10, an added network is enabled, without joining it now`() {
        val id = nougat().add(WifiNetworkSpec("Office", "wpa", "correct horse"))
        nougat().enable(id)
        assertEquals(Pair(id, false), shadowOf(wifi).lastEnabledNetwork)
    }

    @Test fun `before Android 8, an added network lasts a restart once persisted`() {
        nougat().add(WifiNetworkSpec("Office", "wpa", "correct horse"))
        assertFalse(shadowOf(wifi).wasConfigurationSaved())
        nougat().persist()
        assertTrue(shadowOf(wifi).wasConfigurationSaved())
    }

    @Test fun `before Android 8, a removed network is saved to last a restart`() {
        val id = writer().add(WifiNetworkSpec("Office", "wpa", "correct horse"))
        assertFalse(shadowOf(wifi).wasConfigurationSaved())
        nougat().remove(id)
        assertTrue(shadowOf(wifi).wasConfigurationSaved())
    }

    @Test fun `removes a saved network`() {
        val id = writer().add(WifiNetworkSpec("Office", "wpa", "correct horse"))
        writer().remove(id)
        assertTrue(wifi.configuredNetworks.none { it.networkId == id })
    }

    @Test fun `refuses with the reason`() {
        assertRefused(WifiNetworkWriter.NOT_DEVICE_OWNER) {
            writer(owner = false).add(WifiNetworkSpec("Office", "open"))
        }
        assertRefused("a WPA password must be 8 to 63 characters, or 64 hex digits") {
            writer().add(WifiNetworkSpec("Office", "wpa", "short"))
        }
        assertRefused(WifiNetworkWriter.NOT_DEVICE_OWNER) { writer(owner = false).remove(1) }
    }

    @Test fun `what can't be saved, and why`() {
        fun problem(spec: WifiNetworkSpec, sdk: Int = 35) = WifiNetworkWriter.problem(spec, sdk)
        assertNull(problem(WifiNetworkSpec("Office", "wpa", "12345678")))
        assertNull(problem(WifiNetworkSpec("Office", "wpa", "x".repeat(63))))
        assertNull(problem(WifiNetworkSpec("Guest", "open")))
        assertNull(problem(WifiNetworkSpec("é".repeat(16), "open"))) // 32 bytes
        assertEquals("the network name must be 1 to 32 bytes", problem(WifiNetworkSpec("é".repeat(17), "open")))
        assertEquals("the network name must be 1 to 32 bytes", problem(WifiNetworkSpec("", "open")))
        assertEquals("unsupported security type: eap", problem(WifiNetworkSpec("Corp", "eap")))
        assertNull(problem(WifiNetworkSpec("Old", "wep", "abcdefghijklm"))) // 13 characters
        assertNull(problem(WifiNetworkSpec("Old", "wep", "0123456789abcdef0123456789"))) // 26 hex digits
        assertEquals(
            "a WEP key must be 5 or 13 characters, or 10 or 26 hex digits",
            problem(WifiNetworkSpec("Old", "wep", "12345678")),
        )
        assertEquals(
            "a WEP key must be 5 or 13 characters, or 10 or 26 hex digits",
            problem(WifiNetworkSpec("Old", "wep")),
        )
        assertEquals("an open network takes no password", problem(WifiNetworkSpec("Guest", "open", "secret12")))
        assertEquals(
            "a WPA password must be 8 to 63 characters, or 64 hex digits",
            problem(WifiNetworkSpec("Office", "wpa", "x".repeat(64))),
        )
        assertEquals(
            "a WPA password must be 8 to 63 characters, or 64 hex digits",
            problem(WifiNetworkSpec("Office", "wpa", "pässword")),
        )
        assertEquals("WPA3 needs Android 11 or later", problem(WifiNetworkSpec("Lab", "wpa3", "12345678"), sdk = 29))
        assertEquals(
            "a WPA3 password must be 8 to 63 characters",
            problem(WifiNetworkSpec("Lab", "wpa3", "a".repeat(64))),
        )
    }

    @Test @Config(sdk = [Build.VERSION_CODES.P])
    fun `before Android 11 the security goes in the key management bits`() {
        val spec = WifiNetworkSpec("Office", "wpa", "12345678")
        val bits = WifiNetworkWriter.configurationOf(spec, Build.VERSION_CODES.P).allowedKeyManagement
        assertTrue(bits.get(KeyMgmt.WPA_PSK))
        assertFalse(bits.get(KeyMgmt.NONE))
        val wep = WifiNetworkWriter.configurationOf(WifiNetworkSpec("Old", "wep", "abcde"), Build.VERSION_CODES.P)
        assertTrue(wep.allowedKeyManagement.get(KeyMgmt.NONE))
        assertTrue(wep.allowedAuthAlgorithms.get(WifiConfiguration.AuthAlgorithm.SHARED))
        assertEquals("\"abcde\"", wep.wepKeys[0])
    }

    private fun assertRefused(reason: String, block: () -> Unit) {
        try {
            block()
            fail("expected a refusal")
        } catch (e: IllegalStateException) {
            assertEquals(reason, e.message)
        }
    }
}
