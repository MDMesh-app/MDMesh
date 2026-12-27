package com.mdmesh.core.telemetry

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDevicePolicyManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [WifiMacShadowDpm::class])
class IdentityCollectorTest {

    private fun setup(
        deviceOwner: Boolean,
        rawMac: String? = null,
        error: Throwable? = null,
    ): IdentityCollector {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(context, "com.mdmesh.agent.admin.AdminReceiver")
        val shadowDpm = Shadow.extract<WifiMacShadowDpm>(dpm)
        if (deviceOwner) {
            shadowDpm.setDeviceOwner(admin)
        }
        shadowDpm.wifiMac = rawMac
        shadowDpm.wifiMacError = error
        val users = context.getSystemService(UserManager::class.java)
        return IdentityCollector(context, SimIccidCollector(context), DpmHandle(dpm, admin, users))
    }

    @Test
    fun `collects and normalizes factory wifi mac when device owner`() {
        val info = setup(deviceOwner = true, rawMac = "A4:5E:60:C1:22:33").collect()
        assertEquals("a4:5e:60:c1:22:33", info.wifiMac)
    }

    @Test
    fun `drops android sentinel mac address`() {
        val info = setup(deviceOwner = true, rawMac = "02:00:00:00:00:00").collect()
        assertNull(info.wifiMac)
    }

    @Test
    fun `omits wifi mac when device has no wifi or returns null`() {
        val info = setup(deviceOwner = true, rawMac = null).collect()
        assertNull(info.wifiMac)
    }

    @Test
    fun `omits wifi mac when not device owner`() {
        val info = setup(deviceOwner = false, rawMac = "A4:5E:60:C1:22:33").collect()
        assertNull(info.wifiMac)
    }

    @Test
    fun `handles SecurityException from getWifiMacAddress safely`() {
        val info = setup(deviceOwner = true, error = SecurityException("not allowed")).collect()
        assertNull(info.wifiMac)
    }

    @Test
    fun `handles RuntimeException from getWifiMacAddress safely`() {
        val info = setup(deviceOwner = true, error = IllegalStateException("wifi unavailable")).collect()
        assertNull(info.wifiMac)
    }
}

@Implements(DevicePolicyManager::class)
class WifiMacShadowDpm : ShadowDevicePolicyManager() {
    var wifiMac: String? = null
    var wifiMacError: Throwable? = null

    @Implementation
    @Suppress("UnusedParameter")
    fun getWifiMacAddress(admin: ComponentName): String? {
        wifiMacError?.let { throw it }
        return wifiMac
    }
}
