package com.mdmesh.policy.organization

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.Build
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDevicePolicyManager

/**
 * Robolectric framework tests exercising [DpmOrganizationControl] and [DpmOrganizationPlatform] across
 * API 25 (Device Owner `setOrganizationName` unsupported) and API 26+ (all four organization fields supported).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [DpmOrganizationPlatformTest.OrganizationDpmShadow::class])
class DpmOrganizationPlatformTest {

    @Implements(DevicePolicyManager::class)
    class OrganizationDpmShadow : ShadowDevicePolicyManager() {
        @Implementation
        override fun setOrganizationName(admin: ComponentName?, title: CharSequence?) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                throw SecurityException("setOrganizationName requires Profile Owner on API 24-25")
            }
            storedOrgName = title?.toString()
        }

        @Implementation
        override fun getOrganizationName(admin: ComponentName?): CharSequence? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                throw SecurityException("getOrganizationName requires Profile Owner on API 24-25")
            }
            return storedOrgName
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setDeviceOwnerLockScreenInfo(admin: ComponentName?, info: CharSequence?) {
            storedLockScreenInfo = info?.toString()
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun getDeviceOwnerLockScreenInfo(): CharSequence? = storedLockScreenInfo

        @Implementation
        override fun setShortSupportMessage(admin: ComponentName?, message: CharSequence?) {
            storedShortSupport = message?.toString()
        }

        @Implementation
        override fun getShortSupportMessage(admin: ComponentName?): CharSequence? = storedShortSupport

        @Implementation
        override fun setLongSupportMessage(admin: ComponentName?, message: CharSequence?) {
            storedLongSupport = message?.toString()
        }

        @Implementation
        override fun getLongSupportMessage(admin: ComponentName?): CharSequence? = storedLongSupport

        companion object {
            var storedOrgName: String? = null
            var storedLockScreenInfo: String? = null
            var storedShortSupport: String? = null
            var storedLongSupport: String? = null
        }
    }

    private lateinit var control: DpmOrganizationControl

    @Before
    fun setUp() {
        OrganizationDpmShadow.storedOrgName = null
        OrganizationDpmShadow.storedLockScreenInfo = null
        OrganizationDpmShadow.storedShortSupport = null
        OrganizationDpmShadow.storedLongSupport = null

        val app = ApplicationProvider.getApplicationContext<Application>()
        val dpm = app.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(app.packageName, "com.mdmesh.agent.admin.AdminReceiver")
        shadowOf(dpm).setDeviceOwner(admin)
        val handle = DpmHandle(
            dpm = dpm,
            admin = admin,
            users = app.getSystemService(UserManager::class.java),
        )
        control = DpmOrganizationControl(handle)
    }

    @Test
    @Config(sdk = [25])
    fun `API 25 returns Unsupported for organization name while applying other fields cleanly`() {
        assertEquals(PolicyOutcome.Unsupported, control.apply(OrganizationField.NAME, "Acme Fleet"))
        assertEquals(PolicyOutcome.Unsupported, control.release(OrganizationField.NAME))
        assertNull(OrganizationDpmShadow.storedOrgName)

        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.LOCK_SCREEN_INFO, "Call IT"))
        assertEquals("Call IT", OrganizationDpmShadow.storedLockScreenInfo)

        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.SHORT_SUPPORT_MESSAGE, "Blocked by IT"))
        assertEquals("Blocked by IT", OrganizationDpmShadow.storedShortSupport)

        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.LONG_SUPPORT_MESSAGE, "Contact help desk"))
        assertEquals("Contact help desk", OrganizationDpmShadow.storedLongSupport)

        assertEquals(PolicyOutcome.Applied, control.release(OrganizationField.LOCK_SCREEN_INFO))
        assertNull(OrganizationDpmShadow.storedLockScreenInfo)
    }

    @Test
    @Config(sdk = [26, 35])
    fun `API 26+ applies reads back and clears organization name and all other fields`() {
        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.NAME, "Acme Fleet"))
        assertEquals("Acme Fleet", OrganizationDpmShadow.storedOrgName)

        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.LOCK_SCREEN_INFO, "Call IT"))
        assertEquals("Call IT", OrganizationDpmShadow.storedLockScreenInfo)

        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.SHORT_SUPPORT_MESSAGE, "Blocked"))
        assertEquals("Blocked", OrganizationDpmShadow.storedShortSupport)

        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.LONG_SUPPORT_MESSAGE, "Long info"))
        assertEquals("Long info", OrganizationDpmShadow.storedLongSupport)

        assertEquals(PolicyOutcome.Applied, control.release(OrganizationField.NAME))
        assertNull(OrganizationDpmShadow.storedOrgName)
    }
}
