package com.mdmesh.policy.password

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.proto.ConfigPasswordPolicy
import org.junit.Assert.assertEquals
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
 * Robolectric verification of [DpmPasswordPolicyControl] across API 30 (no `setRequiredPasswordComplexity`) and
 * API 31+ (`setRequiredPasswordComplexity` + `setMaximumTimeToLock` with readback and release).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [DpmPasswordPolicyPlatformTest.PasswordComplexityShadow::class])
class DpmPasswordPolicyPlatformTest {

    @Implements(DevicePolicyManager::class)
    class PasswordComplexityShadow : ShadowDevicePolicyManager() {
        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setRequiredPasswordComplexity(complexity: Int) {
            storedComplexity = complexity
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun getRequiredPasswordComplexity(): Int = storedComplexity

        companion object {
            var storedComplexity: Int = DevicePolicyManager.PASSWORD_COMPLEXITY_NONE
        }
    }

    private lateinit var dpm: DevicePolicyManager
    private lateinit var admin: ComponentName
    private lateinit var control: DpmPasswordPolicyControl

    @Before fun setUp() {
        PasswordComplexityShadow.storedComplexity = DevicePolicyManager.PASSWORD_COMPLEXITY_NONE
        val app = ApplicationProvider.getApplicationContext<Application>()
        dpm = app.getSystemService(DevicePolicyManager::class.java)
        val users = app.getSystemService(UserManager::class.java)
        admin = ComponentName(app, "com.mdmesh.agent.admin.AdminReceiver")
        shadowOf(dpm).setDeviceOwner(admin)
        control = DpmPasswordPolicyControl(DpmHandle(dpm, admin, users))
    }

    @Test
    @Config(sdk = [30])
    fun `API 30 applies maxTimeToLockSec before returning Unsupported for complexity`() {
        assertTrue(control.isSupported())
        assertEquals(
            PolicyOutcome.Unsupported,
            control.apply(ConfigPasswordPolicy(complexity = "medium", maxTimeToLockSec = 60)),
        )
        assertEquals(60_000L, dpm.getMaximumTimeToLock(admin))

        assertEquals(
            PolicyOutcome.Applied,
            control.apply(ConfigPasswordPolicy(maxTimeToLockSec = 90)),
        )
        assertEquals(90_000L, dpm.getMaximumTimeToLock(admin))

        assertEquals(PolicyOutcome.Applied, control.release())
        assertEquals(0L, dpm.getMaximumTimeToLock(admin))
    }

    @Test
    @Config(sdk = [31])
    fun `API 31 applies complexity and maxTimeToLockSec with readback and resets on release`() {
        assertEquals(DevicePolicyManager.PASSWORD_COMPLEXITY_NONE, PasswordPolicyControl.CODE_COMPLEXITY_NONE)
        assertEquals(DevicePolicyManager.PASSWORD_COMPLEXITY_LOW, PasswordPolicyControl.CODE_COMPLEXITY_LOW)
        assertEquals(DevicePolicyManager.PASSWORD_COMPLEXITY_MEDIUM, PasswordPolicyControl.CODE_COMPLEXITY_MEDIUM)
        assertEquals(DevicePolicyManager.PASSWORD_COMPLEXITY_HIGH, PasswordPolicyControl.CODE_COMPLEXITY_HIGH)

        assertTrue(control.isSupported())
        assertEquals(
            PolicyOutcome.Applied,
            control.apply(ConfigPasswordPolicy(complexity = "high", maxTimeToLockSec = 180)),
        )
        assertEquals(DevicePolicyManager.PASSWORD_COMPLEXITY_HIGH, dpm.requiredPasswordComplexity)
        assertEquals(180_000L, dpm.getMaximumTimeToLock(admin))

        assertEquals(PolicyOutcome.Applied, control.release())
        assertEquals(DevicePolicyManager.PASSWORD_COMPLEXITY_NONE, dpm.requiredPasswordComplexity)
        assertEquals(0L, dpm.getMaximumTimeToLock(admin))
    }
}
