package com.mdmesh.policy.password

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.proto.ConfigPasswordPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordPolicyControlTest {

    private class FakePlatform(
        override var sdkInt: Int = 34,
        var deviceOwner: Boolean = true,
    ) : PasswordPolicyPlatform {
        var complexity: Int = PasswordPolicyControl.CODE_COMPLEXITY_NONE
        var maxTimeToLockMs: Long = 0L
        val complexityCalls = mutableListOf<Int>()
        val timeoutCalls = mutableListOf<Long>()
        var nextComplexityOutcome: PolicyOutcome = PolicyOutcome.Applied
        var nextTimeoutOutcome: PolicyOutcome = PolicyOutcome.Applied
        var complexityReadOverride: Result<Int>? = null
        var timeoutReadOverride: Result<Long>? = null

        override fun isDeviceOwner(): Boolean = deviceOwner

        override fun setRequiredPasswordComplexity(complexity: Int): PolicyOutcome {
            complexityCalls += complexity
            if (nextComplexityOutcome == PolicyOutcome.Applied) {
                this.complexity = complexity
            }
            return nextComplexityOutcome
        }

        override fun getRequiredPasswordComplexity(): Result<Int> =
            complexityReadOverride ?: Result.success(complexity)

        override fun setMaximumTimeToLock(timeMs: Long): PolicyOutcome {
            timeoutCalls += timeMs
            if (nextTimeoutOutcome == PolicyOutcome.Applied) {
                this.maxTimeToLockMs = timeMs
            }
            return nextTimeoutOutcome
        }

        override fun getMaximumTimeToLock(): Result<Long> =
            timeoutReadOverride ?: Result.success(maxTimeToLockMs)
    }

    @Test fun `supported on API 24+ only when Device Owner`() {
        assertTrue(DpmPasswordPolicyControl(FakePlatform(sdkInt = 24, deviceOwner = true)).isSupported())
        assertTrue(DpmPasswordPolicyControl(FakePlatform(sdkInt = 31, deviceOwner = true)).isSupported())
        assertFalse(DpmPasswordPolicyControl(FakePlatform(sdkInt = 31, deviceOwner = false)).isSupported())
    }

    @Test fun `applies complexity and timeout on API 31+ with readback`() {
        val platform = FakePlatform(sdkInt = 31)
        val control = DpmPasswordPolicyControl(platform)

        assertEquals(
            PolicyOutcome.Applied,
            control.apply(ConfigPasswordPolicy(complexity = "high", maxTimeToLockSec = 120)),
        )
        assertEquals(listOf(PasswordPolicyControl.CODE_COMPLEXITY_HIGH), platform.complexityCalls)
        assertEquals(listOf(120_000L), platform.timeoutCalls)
    }

    @Test fun `API 30 applies maxTimeToLockSec before Unsupported for complexity and preserves timeout failures`() {
        val platform = FakePlatform(sdkInt = 30)
        val control = DpmPasswordPolicyControl(platform)

        assertEquals(
            PolicyOutcome.Unsupported,
            control.apply(ConfigPasswordPolicy(complexity = "medium", maxTimeToLockSec = 60)),
        )
        assertTrue(platform.complexityCalls.isEmpty())
        assertEquals(listOf(60_000L), platform.timeoutCalls)

        platform.timeoutCalls.clear()
        platform.nextTimeoutOutcome = PolicyOutcome.Failed("dpm rejected timeout")
        assertTrue(
            control.apply(ConfigPasswordPolicy(complexity = "medium", maxTimeToLockSec = 60)) is PolicyOutcome.Failed,
        )

        platform.nextTimeoutOutcome = PolicyOutcome.Applied
        platform.timeoutCalls.clear()
        assertEquals(
            PolicyOutcome.Applied,
            control.apply(ConfigPasswordPolicy(maxTimeToLockSec = 90)),
        )
        assertTrue(platform.complexityCalls.isEmpty())
        assertEquals(listOf(90_000L), platform.timeoutCalls)
    }

    @Test fun `unknown complexity returns Unsupported and invalid timeout returns Failed`() {
        val control = DpmPasswordPolicyControl(FakePlatform(sdkInt = 33))
        assertEquals(PolicyOutcome.Unsupported, control.apply(ConfigPasswordPolicy(complexity = "futureTier")))
        assertTrue(control.apply(ConfigPasswordPolicy(maxTimeToLockSec = 14)) is PolicyOutcome.Failed)
        assertTrue(control.apply(ConfigPasswordPolicy(maxTimeToLockSec = 86_401)) is PolicyOutcome.Failed)
    }

    @Test fun `readback mismatch fails both complexity and timeout`() {
        val platform = FakePlatform(sdkInt = 33)
        val control = DpmPasswordPolicyControl(platform)

        platform.complexityReadOverride = Result.success(PasswordPolicyControl.CODE_COMPLEXITY_LOW)
        assertTrue(control.apply(ConfigPasswordPolicy(complexity = "high")) is PolicyOutcome.Failed)

        platform.complexityReadOverride = null
        platform.timeoutReadOverride = Result.success(0L)
        assertTrue(control.apply(ConfigPasswordPolicy(maxTimeToLockSec = 60)) is PolicyOutcome.Failed)
    }

    @Test fun `release resets complexity to none on API 31+ and timeout to zero`() {
        val api31 = FakePlatform(sdkInt = 31)
        val control31 = DpmPasswordPolicyControl(api31)
        control31.apply(ConfigPasswordPolicy(complexity = "medium", maxTimeToLockSec = 300))
        api31.complexityCalls.clear()
        api31.timeoutCalls.clear()

        assertEquals(PolicyOutcome.Applied, control31.release())
        assertEquals(listOf(PasswordPolicyControl.CODE_COMPLEXITY_NONE), api31.complexityCalls)
        assertEquals(listOf(0L), api31.timeoutCalls)

        val api30 = FakePlatform(sdkInt = 30)
        val control30 = DpmPasswordPolicyControl(api30)
        control30.apply(ConfigPasswordPolicy(maxTimeToLockSec = 300))
        api30.timeoutCalls.clear()

        assertEquals(PolicyOutcome.Applied, control30.release())
        assertTrue(api30.complexityCalls.isEmpty())
        assertEquals(listOf(0L), api30.timeoutCalls)
    }
}
