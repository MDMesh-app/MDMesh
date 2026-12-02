package com.mdmesh.agent.provisioning

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** enroll.json for adb enrollment (#196): the QR content as is, or a flat object with the same two keys. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FileProvisioningTest {

    @Test fun `the enrollment QR content is read from its admin extras`() {
        val qr = """
            {
              "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": "com.mdmesh.agent/.admin.AdminReceiver",
              "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": "https://x.example/agent.apk",
              "android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED": true,
              "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE": {
                "com.mdmesh.SERVER_URL": "https://mdm.example.com",
                "com.mdmesh.ENROLL_TOKEN": "tok123"
              }
            }
        """.trimIndent()
        assertEquals(FileProvisioning.Values("https://mdm.example.com", "tok123"), FileProvisioning.parse(qr))
    }

    @Test fun `a flat object with the same keys is read`() {
        val flat = """{"com.mdmesh.SERVER_URL": " https://mdm.example.com ", "com.mdmesh.ENROLL_TOKEN": "tok123"}"""
        assertEquals(FileProvisioning.Values("https://mdm.example.com", "tok123"), FileProvisioning.parse(flat))
    }

    @Test fun `either key alone is enough`() {
        assertEquals(
            FileProvisioning.Values(null, "tok123"),
            FileProvisioning.parse("""{"com.mdmesh.ENROLL_TOKEN": "tok123"}"""),
        )
    }

    @Test fun `not JSON, or JSON naming neither key, is nothing`() {
        assertNull(FileProvisioning.parse("not json"))
        assertNull(FileProvisioning.parse("""{"server": "https://mdm.example.com"}"""))
        assertNull(FileProvisioning.parse("""{"com.mdmesh.SERVER_URL": "", "com.mdmesh.ENROLL_TOKEN": "  "}"""))
    }

    @Test fun `a server address that isn't one makes the file unusable, so no token is saved for it`() {
        assertNull(FileProvisioning.parse("""{"com.mdmesh.SERVER_URL": "not a url", "com.mdmesh.ENROLL_TOKEN": "t"}"""))
        assertEquals(
            FileProvisioning.Values("mdm.example.com", "t"),
            FileProvisioning.parse("""{"com.mdmesh.SERVER_URL": "mdm.example.com", "com.mdmesh.ENROLL_TOKEN": "t"}"""),
        )
    }

    @Test fun `a server address that can't be written stops the import, one that can goes on`() {
        var stored: String? = null
        FileProvisioning.storeServer("https://mdm.example.com") { stored = it; true }
        assertEquals("https://mdm.example.com", stored)
        try {
            FileProvisioning.storeServer("https://mdm.example.com") { false }
            fail("expected IOException: the file must be kept for the next start")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("could not be stored"))
        }
    }

    @Test fun `the QR's Wi-Fi is read from the top level`() {
        val qr = """
            {
              "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE": {"com.mdmesh.ENROLL_TOKEN": "tok123"},
              "android.app.extra.PROVISIONING_WIFI_SSID": "Office",
              "android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE": "WPA",
              "android.app.extra.PROVISIONING_WIFI_PASSWORD": "long-enough-1"
            }
        """.trimIndent()
        assertEquals(
            ProvisioningWifi("Office", "WPA", "long-enough-1", hidden = false),
            FileProvisioning.parse(qr)?.wifi,
        )
    }

    @Test fun `a flat file carries the same Wi-Fi keys, and the security type defaults from the password`() {
        val open = """{"com.mdmesh.ENROLL_TOKEN": "t", "android.app.extra.PROVISIONING_WIFI_SSID": "Guest"}"""
        assertEquals(ProvisioningWifi("Guest", "NONE", null, hidden = false), FileProvisioning.parse(open)?.wifi)
        val hidden = """
            {
              "com.mdmesh.ENROLL_TOKEN": "t",
              "android.app.extra.PROVISIONING_WIFI_SSID": "Lab",
              "android.app.extra.PROVISIONING_WIFI_PASSWORD": "secret-pass",
              "android.app.extra.PROVISIONING_WIFI_HIDDEN": true
            }
        """.trimIndent()
        assertEquals(ProvisioningWifi("Lab", "WPA", "secret-pass", hidden = true), FileProvisioning.parse(hidden)?.wifi)
    }

    @Test fun `the network name is kept as written, spaces included`() {
        val padded = """{"com.mdmesh.ENROLL_TOKEN": "t", "android.app.extra.PROVISIONING_WIFI_SSID": " Office "}"""
        assertEquals(" Office ", FileProvisioning.parse(padded)?.wifi?.ssid)
        val blank = """{"com.mdmesh.ENROLL_TOKEN": "t", "android.app.extra.PROVISIONING_WIFI_SSID": "   "}"""
        assertNull(FileProvisioning.parse(blank)?.wifi)
    }

    @Test fun `no network name is no Wi-Fi`() {
        assertNull(FileProvisioning.parse("""{"com.mdmesh.ENROLL_TOKEN": "t"}""")?.wifi)
    }

    @Test fun `EAP, and a secured network without a password, are not joined`() {
        assertFalse(ProvisioningWifi("Corp", "EAP", "x", hidden = false).joinable)
        assertFalse(ProvisioningWifi("Office", "WPA", null, hidden = false).joinable)
        assertTrue(ProvisioningWifi("Guest", "NONE", null, hidden = false).joinable)
    }

    @Suppress("DEPRECATION")
    @Test fun `a WPA network is saved with its passphrase quoted, a hex PSK as is`() {
        val config = ProvisioningWifi.configurationOf(ProvisioningWifi("Office", "WPA", "long-enough-1", hidden = true))
        assertEquals("\"Office\"", config.SSID)
        assertEquals("\"long-enough-1\"", config.preSharedKey)
        assertTrue(config.allowedKeyManagement.get(android.net.wifi.WifiConfiguration.KeyMgmt.WPA_PSK))
        assertTrue(config.hiddenSSID)
        val hex = "a".repeat(64)
        assertEquals(hex, ProvisioningWifi.wpaKey(hex))
    }

    @Test fun `a WEP key in hex stays as is, an ASCII one is quoted`() {
        assertEquals("0123456789", ProvisioningWifi.wepKey("0123456789"))
        assertEquals("\"abcde\"", ProvisioningWifi.wepKey("abcde"))
    }
}
