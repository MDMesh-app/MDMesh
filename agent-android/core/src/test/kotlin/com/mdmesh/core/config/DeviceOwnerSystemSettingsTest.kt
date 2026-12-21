package com.mdmesh.core.config

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.DeviceOwnerSystemSettings
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The `system` section needs Android 9: every write, `auto` too, is unsupported below it. */
@RunWith(RobolectricTestRunner::class)
class DeviceOwnerSystemSettingsTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(context, "Admin")
    private val settings =
        DeviceOwnerSystemSettings(DpmHandle(dpm, admin, context.getSystemService(UserManager::class.java)))

    @Test @Config(sdk = [26])
    fun `below Android 9 nothing is supported`() {
        shadowOf(dpm).setDeviceOwner(admin)
        assertEquals(PolicyOutcome.Unsupported, settings.setAutoTimeZone())
        assertEquals(PolicyOutcome.Unsupported, settings.setTimeZone("Europe/Oslo"))
        assertEquals(PolicyOutcome.Unsupported, settings.setScreenTimeout(600))
    }

    @Test @Config(sdk = [28])
    fun `on Android 9 a Device Owner turns automatic time zone on`() {
        assertEquals("without Device Owner", PolicyOutcome.Unsupported, settings.setAutoTimeZone())
        shadowOf(dpm).setDeviceOwner(admin)
        assertEquals(PolicyOutcome.Applied, settings.setAutoTimeZone())
    }
}
