package com.mdmesh.core.policy

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.testing.FakeRestrictionAccess
import com.mdmesh.policy.CapabilityRegistry
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.wifi.DpmHandle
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [KeyguardPolicyTest.Keyguard::class])
class KeyguardPolicyTest {
    /** Records each call; [refuse] stands for a device with a PIN, pattern or password, where Android says no. */
    @Implements(DevicePolicyManager::class)
    class Keyguard : ShadowDevicePolicyManager() {
        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setKeyguardDisabled(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
            disabled: Boolean,
        ): Boolean {
            calls += disabled
            return !(disabled && refuse)
        }

        companion object {
            val calls = mutableListOf<Boolean>()
            var refuse = false
        }
    }

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(app, "com.mdmesh.agent.admin.AdminReceiver")
    private val handle = DpmHandle(dpm, admin, app.getSystemService(UserManager::class.java))
    private val registry = CapabilityRegistry(handle, FakeRestrictionAccess())

    private fun keyguard() = registry.togglePolicies()["keyguard"]

    @Before fun reset() {
        shadowOf(dpm).setDeviceOwner(admin)
        Keyguard.calls.clear()
        Keyguard.refuse = false
    }

    @Test fun `advertised for a Device Owner`() {
        assertTrue("keyguard" in registry.supportedPolicyKeys())
    }

    @Test fun `false turns the lock screen off and true brings it back`() {
        assertEquals(PolicyOutcome.Applied, keyguard()!!.setEnabled(false))
        assertEquals(PolicyOutcome.Applied, keyguard()!!.setEnabled(true))
        assertEquals(listOf(true, false), Keyguard.calls)
    }

    @Test fun `release lifts it`() {
        assertEquals(PolicyOutcome.Applied, (keyguard() as ReleasablePolicy).release())
        assertEquals(listOf(false), Keyguard.calls)
    }

    @Test fun `a device with a secure lock defers the turn-off with the reason`() {
        Keyguard.refuse = true
        val outcome = keyguard()!!.setEnabled(false)
        assertTrue(outcome is PolicyOutcome.Deferred)
        assertTrue((outcome as PolicyOutcome.Deferred).reason.contains("PIN, pattern or password"))
        assertEquals(PolicyOutcome.Applied, keyguard()!!.setEnabled(true))
    }
}
