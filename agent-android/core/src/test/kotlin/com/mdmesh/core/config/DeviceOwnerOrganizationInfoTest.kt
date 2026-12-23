package com.mdmesh.core.config

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.DeviceOwnerOrganizationInfo
import com.mdmesh.policy.OrganizationInfo
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Android lets a Device Owner set the organization name from Android 8; the two texts work from Android 7. */
@RunWith(RobolectricTestRunner::class)
class DeviceOwnerOrganizationInfoTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(context, "Admin")
    private val organization =
        DeviceOwnerOrganizationInfo(DpmHandle(dpm, admin, context.getSystemService(UserManager::class.java)))

    @Before fun deviceOwner() {
        shadowOf(dpm).setDeviceOwner(admin)
    }

    @Test @Config(sdk = [24])
    fun `below Android 8 only the name is unsupported`() {
        assertEquals(PolicyOutcome.Unsupported, organization.set(OrganizationInfo.NAME, "Example Corp"))
        assertEquals(PolicyOutcome.Applied, organization.set(OrganizationInfo.SUPPORT_MESSAGE, "Call IT"))
        assertEquals(PolicyOutcome.Applied, organization.set(OrganizationInfo.LOCK_SCREEN_INFO, "Call IT"))
    }

    @Test @Config(sdk = [26])
    fun `on Android 8 the name is set`() {
        assertEquals(PolicyOutcome.Applied, organization.set(OrganizationInfo.NAME, "Example Corp"))
    }
}
