package com.mdmesh.policy.privatedns

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.DpmRestrictionAccess
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.UserRestrictions
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.proto.ConfigPrivateDns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
 * Robolectric verification of [DpmPrivateDnsControl] at API 28 (returns [PolicyOutcome.Unsupported] with zero
 * `NoClassDefFoundError`) and API 29/31 (hostname, `HOST_NOT_SERVING` -> `Deferred`, lock, and release).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [DpmPrivateDnsPlatformTest.PrivateDnsShadow::class])
class DpmPrivateDnsPlatformTest {

    @Implements(DevicePolicyManager::class)
    class PrivateDnsShadow : ShadowDevicePolicyManager() {
        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setGlobalPrivateDnsModeOpportunistic(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
        ): Int {
            if (nextStatus == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
                mode = DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC
                host = null
            }
            return nextStatus
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setGlobalPrivateDnsModeSpecifiedHost(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
            hostName: String,
        ): Int {
            if (nextStatus == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
                mode = DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME
                host = hostName
            }
            return nextStatus
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun getGlobalPrivateDnsMode(@Suppress("UNUSED_PARAMETER") admin: ComponentName?): Int = mode

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun getGlobalPrivateDnsHost(@Suppress("UNUSED_PARAMETER") admin: ComponentName?): String? = host

        companion object {
            var mode: Int = PrivateDnsControl.MODE_OPPORTUNISTIC
            var host: String? = null
            var nextStatus: Int = PrivateDnsControl.SET_NO_ERROR
        }
    }

    private lateinit var dpm: DevicePolicyManager
    private lateinit var users: UserManager
    private lateinit var admin: ComponentName
    private lateinit var control: DpmPrivateDnsControl

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        dpm = app.getSystemService(DevicePolicyManager::class.java)
        users = app.getSystemService(UserManager::class.java)
        admin = ComponentName(app, "com.mdmesh.agent.admin.AdminReceiver")
        shadowOf(dpm).setDeviceOwner(admin)
        PrivateDnsShadow.mode = PrivateDnsControl.MODE_OPPORTUNISTIC
        PrivateDnsShadow.host = null
        PrivateDnsShadow.nextStatus = PrivateDnsControl.SET_NO_ERROR
        val handle = DpmHandle(dpm, admin, users)
        control = DpmPrivateDnsControl(handle, DpmRestrictionAccess(handle, users))
    }

    @Test
    @Config(sdk = [28])
    fun `API 28 returns Unsupported with zero NoClassDefFoundError`() {
        assertFalse(control.isSupported())
        assertEquals(
            PolicyOutcome.Unsupported,
            control.apply(ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net", lock = true)),
        )
        assertEquals(PolicyOutcome.Unsupported, control.release())
    }

    @Test
    @Config(sdk = [29])
    fun `API 29 applies hostname with lock and releases back to opportunistic`() {
        assertEquals(DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR, PrivateDnsControl.SET_NO_ERROR)
        assertEquals(
            DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING,
            PrivateDnsControl.SET_ERROR_HOST_NOT_SERVING,
        )
        assertEquals(
            DevicePolicyManager.PRIVATE_DNS_SET_ERROR_FAILURE_SETTING,
            PrivateDnsControl.SET_ERROR_FAILURE_SETTING,
        )
        assertEquals(DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC, PrivateDnsControl.MODE_OPPORTUNISTIC)
        assertEquals(DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME, PrivateDnsControl.MODE_PROVIDER_HOSTNAME)

        assertTrue(control.isSupported())
        assertEquals(
            PolicyOutcome.Applied,
            control.apply(ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net", lock = true)),
        )
        assertEquals(DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME, PrivateDnsShadow.mode)
        assertEquals("dns.quad9.net", PrivateDnsShadow.host)
        assertTrue(users.hasUserRestriction(UserRestrictions.DISALLOW_CONFIG_PRIVATE_DNS))

        assertEquals(PolicyOutcome.Applied, control.release())
        assertEquals(DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC, PrivateDnsShadow.mode)
        assertFalse(users.hasUserRestriction(UserRestrictions.DISALLOW_CONFIG_PRIVATE_DNS))
    }

    @Test
    @Config(sdk = [31])
    fun `API 31 maps HOST_NOT_SERVING to Deferred host_not_serving`() {
        PrivateDnsShadow.nextStatus = DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING
        assertEquals(
            PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING),
            control.apply(ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net", lock = true)),
        )
        assertFalse(users.hasUserRestriction(UserRestrictions.DISALLOW_CONFIG_PRIVATE_DNS))
    }
}
