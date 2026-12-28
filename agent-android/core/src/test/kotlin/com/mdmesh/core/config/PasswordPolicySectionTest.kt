package com.mdmesh.core.config

import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.password.PasswordPolicyControl
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.ConfigPasswordPolicy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordPolicySectionTest {

    private class FakePasswordPolicyControl : PasswordPolicyControl {
        val applied = mutableListOf<ConfigPasswordPolicy>()
        var releaseCount = 0
        var nextApplyOutcome: PolicyOutcome = PolicyOutcome.Applied
        var nextReleaseOutcome: PolicyOutcome = PolicyOutcome.Applied

        override fun isSupported(): Boolean = true

        override fun apply(config: ConfigPasswordPolicy): PolicyOutcome {
            applied += config
            return nextApplyOutcome
        }

        override fun release(): PolicyOutcome {
            releaseCount++
            return nextReleaseOutcome
        }
    }

    @Test fun `applies when present, leaves untouched when never managed, and releases when omitted`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakePasswordPolicyControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, passwordPolicy = control)

        // Never managed -> no release call.
        val r0 = applier.apply(ConfigApplyPayload(revision = "r0"))
        assertTrue(ConfigApplier.succeeded(r0))
        assertEquals(0, control.releaseCount)
        assertFalse("passwordPolicy" in r0.outcomes)

        // Managed -> applied.
        val desired = ConfigPasswordPolicy(complexity = "medium", maxTimeToLockSec = 120)
        val r1 = applier.apply(ConfigApplyPayload(revision = "r1", passwordPolicy = desired))
        assertEquals(ConfigOutcome.APPLIED, r1.outcomes["passwordPolicy"])
        assertEquals(listOf(desired), control.applied)
        assertEquals(0, control.releaseCount)

        // Omitted after managed -> released.
        val r2 = applier.apply(ConfigApplyPayload(revision = "r2"))
        assertTrue(ConfigApplier.succeeded(r2))
        assertEquals(1, control.releaseCount)
    }

    @Test fun `failed release stays in unreleased and retries on next document`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakePasswordPolicyControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, passwordPolicy = control)

        applier.apply(ConfigApplyPayload(revision = "r1", passwordPolicy = ConfigPasswordPolicy(complexity = "high")))

        control.nextReleaseOutcome = PolicyOutcome.Failed("dpm busy")
        val failedRelease = applier.apply(ConfigApplyPayload(revision = "r2"))
        assertEquals(ConfigOutcome.failed("dpm busy"), failedRelease.outcomes["passwordPolicy"])
        assertTrue("passwordPolicy" in store.unreleased)

        control.nextReleaseOutcome = PolicyOutcome.Applied
        val retry = applier.apply(ConfigApplyPayload(revision = "r3"))
        assertTrue(ConfigApplier.succeeded(retry))
        assertEquals(2, control.releaseCount)
        assertTrue(store.unreleased.isEmpty())
    }
}
