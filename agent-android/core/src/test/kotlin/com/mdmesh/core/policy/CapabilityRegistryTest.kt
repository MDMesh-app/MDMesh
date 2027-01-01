package com.mdmesh.core.policy

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.testing.FakeRestrictionAccess
import com.mdmesh.policy.CapabilityRegistry
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.keyguard.KeyguardControl
import com.mdmesh.policy.keyguard.KeyguardPolicy
import com.mdmesh.policy.organization.OrganizationControl
import com.mdmesh.policy.organization.OrganizationField
import com.mdmesh.policy.password.PasswordPolicyControl
import com.mdmesh.policy.privatedns.PrivateDnsControl
import com.mdmesh.policy.uninstallapps.UninstallAppsPolicy
import com.mdmesh.policy.unknownsources.InstallUnknownSourcesPolicy
import com.mdmesh.policy.usbdata.UsbDataSignalingControl
import com.mdmesh.policy.usbdata.UsbDataSignalingPolicy
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Verifies [CapabilityRegistry] advertises policy keys only when Device Owner is active and the device meets each
 * policy's minimum Android API level and hardware capability requirements.
 */
@RunWith(RobolectricTestRunner::class)
class CapabilityRegistryTest {

    private fun registry(
        deviceOwner: Boolean = true,
        usbDataHalSupported: Boolean = true,
    ): CapabilityRegistry {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dpm = app.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(app.packageName, "com.mdmesh.agent.admin.AdminReceiver")
        if (deviceOwner) {
            shadowOf(dpm).setDeviceOwner(admin)
        }
        val handle = DpmHandle(
            dpm = dpm,
            admin = admin,
            users = app.getSystemService(UserManager::class.java),
        )
        val usbDataControl = object : UsbDataSignalingControl {
            override fun isDeviceOwner() = deviceOwner
            override fun canBeDisabled() = usbDataHalSupported
            override fun isEnabled() = true
            override fun setEnabled(enabled: Boolean) = Unit
        }
        val keyguardControl = object : KeyguardControl {
            override fun isDeviceOwner() = deviceOwner
            override fun isDeviceSecure() = false
            override fun setKeyguardDisabled(disabled: Boolean) = true
        }
        return CapabilityRegistry(
            handle,
            FakeRestrictionAccess(deviceOwner = deviceOwner),
            usbDataSignalingControl = usbDataControl,
            keyguardControl = keyguardControl,
        )
    }

    @Test
    @Config(sdk = [24])
    fun `API 24 advertises the 6 floor keys and omits bluetoothSharing and airplaneMode`() {
        val keys = registry().supportedPolicyKeys().toSet()
        for (key in API_24_KEYS) {
            assertTrue("expected $key at API 24", key in keys)
        }
        assertFalse("bluetoothSharing requires API 26", "bluetoothSharing" in keys)
        assertFalse("airplaneMode requires API 28", "airplaneMode" in keys)
    }

    @Test
    @Config(sdk = [26])
    fun `API 26 advertises bluetoothSharing and still omits airplaneMode`() {
        val keys = registry().supportedPolicyKeys().toSet()
        for (key in API_24_KEYS + "bluetoothSharing") {
            assertTrue("expected $key at API 26", key in keys)
        }
        assertFalse("airplaneMode requires API 28", "airplaneMode" in keys)
    }

    @Test
    @Config(sdk = [27])
    fun `API 27 advertises floor lockdown keys and omits usbDataSignaling`() {
        val keys = registry().supportedPolicyKeys().toSet()
        for (key in LOCKDOWN_FLOOR_KEYS) {
            assertTrue("expected $key at API 27", key in keys)
        }
        assertFalse("usbDataSignaling requires API 31", UsbDataSignalingPolicy.CAPABILITY_KEY in keys)
    }

    @Test
    @Config(sdk = [28])
    fun `API 28 advertises floor lockdown keys and omits usbDataSignaling`() {
        val reg = registry()
        val keys = reg.supportedPolicyKeys().toSet()
        for (key in LOCKDOWN_FLOOR_KEYS) {
            assertTrue("expected $key at API 28", key in keys)
        }
        assertTrue("password policy works on API 24+", PasswordPolicyControl.CAPABILITY_KEY in keys)
        assertFalse("usbDataSignaling requires API 31", UsbDataSignalingPolicy.CAPABILITY_KEY in keys)
        assertFalse("privateDns requires API 29", PrivateDnsControl.CAPABILITY_KEY in reg.supportedNetworkKeys())
    }

    @Test
    @Config(sdk = [29])
    fun `API 29 advertises floor lockdown keys and privateDns and omits usbDataSignaling`() {
        val reg = registry()
        val keys = reg.supportedPolicyKeys().toSet()
        for (key in LOCKDOWN_FLOOR_KEYS) {
            assertTrue("expected $key at API 29", key in keys)
        }
        assertTrue("password policy works on API 24+", PasswordPolicyControl.CAPABILITY_KEY in keys)
        assertTrue("privateDns is supported at API 29+", PrivateDnsControl.CAPABILITY_KEY in reg.supportedNetworkKeys())
        assertFalse("usbDataSignaling requires API 31", UsbDataSignalingPolicy.CAPABILITY_KEY in keys)
    }

    @Test
    @Config(sdk = [31])
    fun `API 31 advertises usbDataSignaling only when USB HAL supports disabling`() {
        val supportedKeys = registry(usbDataHalSupported = true).supportedPolicyKeys().toSet()
        for (key in LOCKDOWN_FLOOR_KEYS + UsbDataSignalingPolicy.CAPABILITY_KEY) {
            assertTrue("expected $key at API 31", key in supportedKeys)
        }

        val noHalKeys = registry(usbDataHalSupported = false).supportedPolicyKeys().toSet()
        assertFalse(
            "usbDataSignaling requires USB HAL 1.3",
            UsbDataSignalingPolicy.CAPABILITY_KEY in noHalKeys,
        )
    }

    @Test
    @Config(sdk = [35])
    fun `API 35 advertises all 8 cellular and connectivity keys and all 4 lockdown keys for a Device Owner`() {
        val keys = registry().supportedPolicyKeys().toSet()
        for (key in ALL_8_KEYS + LOCKDOWN_FLOOR_KEYS + UsbDataSignalingPolicy.CAPABILITY_KEY) {
            assertTrue("expected $key at API 35", key in keys)
        }
    }

    @Test
    @Config(sdk = [35])
    fun `non Device Owner advertises none of the cellular or lockdown keys`() {
        val reg = registry(deviceOwner = false)
        val keys = reg.supportedPolicyKeys().toSet()
        for (key in ALL_8_KEYS + LOCKDOWN_FLOOR_KEYS + UsbDataSignalingPolicy.CAPABILITY_KEY +
            PasswordPolicyControl.CAPABILITY_KEY
        ) {
            assertFalse("$key requires Device Owner", key in keys)
        }
        assertFalse("privateDns requires Device Owner", PrivateDnsControl.CAPABILITY_KEY in reg.supportedNetworkKeys())
    }

    @Test
    @Config(sdk = [35])
    fun `advertises organization in supportedDeviceKeys only when supported`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val handle = DpmHandle(
            dpm = app.getSystemService(DevicePolicyManager::class.java),
            admin = ComponentName(app.packageName, "com.mdmesh.agent.admin.AdminReceiver"),
            users = app.getSystemService(UserManager::class.java),
        )
        var supported = false
        val control = object : OrganizationControl {
            override fun isSupported(): Boolean = supported
            override fun apply(field: OrganizationField, value: String): PolicyOutcome = PolicyOutcome.Applied
            override fun release(field: OrganizationField): PolicyOutcome = PolicyOutcome.Applied
        }
        val reg = CapabilityRegistry(handle, FakeRestrictionAccess(deviceOwner = true), organization = control)
        assertFalse("organization" in reg.supportedDeviceKeys())
        supported = true
        assertTrue("organization" in reg.supportedDeviceKeys())
    }

    private companion object {
        val API_24_KEYS = listOf("mobileNetworks", "dataRoaming", "tethering", "outgoingCalls", "sms", "networkReset")
        val ALL_8_KEYS = API_24_KEYS + listOf("bluetoothSharing", "airplaneMode")
        val LOCKDOWN_FLOOR_KEYS = listOf(
            InstallUnknownSourcesPolicy.CAPABILITY_KEY,
            UninstallAppsPolicy.CAPABILITY_KEY,
            KeyguardPolicy.CAPABILITY_KEY,
        )
    }
}
