package com.mdmesh.core.policy

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.testing.FakeRestrictionAccess
import com.mdmesh.policy.CapabilityRegistry
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.organization.OrganizationControl
import com.mdmesh.policy.organization.OrganizationField
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies [CapabilityRegistry] advertises the 8 cellular & connectivity [UserRestrictionToggle] keys
 * only when Device Owner is active and the device meets each restriction's minimum Android API level.
 */
@RunWith(RobolectricTestRunner::class)
class CapabilityRegistryTest {

    private fun registry(deviceOwner: Boolean = true): CapabilityRegistry {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val handle = DpmHandle(
            dpm = app.getSystemService(DevicePolicyManager::class.java),
            admin = ComponentName(app.packageName, "com.mdmesh.agent.admin.AdminReceiver"),
            users = app.getSystemService(UserManager::class.java),
        )
        return CapabilityRegistry(handle, FakeRestrictionAccess(deviceOwner = deviceOwner))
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
    @Config(sdk = [35])
    fun `API 35 advertises all 8 cellular and connectivity keys for a Device Owner`() {
        val keys = registry().supportedPolicyKeys().toSet()
        for (key in ALL_8_KEYS) {
            assertTrue("expected $key at API 35", key in keys)
        }
    }

    @Test
    @Config(sdk = [35])
    fun `non Device Owner advertises none of the 8 cellular and connectivity keys`() {
        val keys = registry(deviceOwner = false).supportedPolicyKeys().toSet()
        for (key in ALL_8_KEYS) {
            assertFalse("$key requires Device Owner", key in keys)
        }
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
    }
}
