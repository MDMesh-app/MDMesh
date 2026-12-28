package com.mdmesh.core.config

import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.systemupdate.SystemUpdateControl
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigFreezePeriod
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.ConfigSystemUpdate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemUpdateSectionTest {

    private class FakeControl : SystemUpdateControl {
        val applied = mutableListOf<ConfigSystemUpdate>()
        var releases = 0
        var applyOutcome: PolicyOutcome = PolicyOutcome.Applied
        var releaseOutcome: PolicyOutcome = PolicyOutcome.Applied

        override fun isSupported(): Boolean = true

        override fun apply(config: ConfigSystemUpdate): PolicyOutcome {
            applied += config
            return applyOutcome
        }

        override fun release(): PolicyOutcome {
            releases++
            return releaseOutcome
        }
    }

    @Test
    fun `unmanaged device is left untouched and never released`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakeControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, systemUpdate = control)

        val result = applier.apply(ConfigApplyPayload(revision = "r1"))
        assertTrue(ConfigApplier.succeeded(result))
        assertTrue(control.applied.isEmpty())
        assertEquals(0, control.releases)
        assertEquals(emptyMap<String, String>(), result.outcomes)
    }

    @Test
    fun `applies managed systemUpdate and releases only when transitioning managed to unmanaged`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakeControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, systemUpdate = control)

        val desired = ConfigSystemUpdate(
            policy = "windowed",
            windowStart = 120,
            windowEnd = 300,
            freezePeriods = listOf(ConfigFreezePeriod("11-20", "12-31")),
        )
        val r1 = applier.apply(ConfigApplyPayload(revision = "r1", systemUpdate = desired))
        assertEquals(mapOf("systemUpdate" to ConfigOutcome.APPLIED), r1.outcomes)
        assertEquals(listOf(desired), control.applied)
        assertEquals(0, control.releases)

        val r2 = applier.apply(ConfigApplyPayload(revision = "r2", systemUpdate = null))
        assertTrue(ConfigApplier.succeeded(r2))
        assertEquals(1, control.releases)
        assertEquals(emptyMap<String, String>(), r2.outcomes)

        // Staying unmanaged does not release again.
        val r3 = applier.apply(ConfigApplyPayload(revision = "r3", systemUpdate = null))
        assertTrue(ConfigApplier.succeeded(r3))
        assertEquals(1, control.releases)
    }

    @Test
    fun `failed release stays in unreleased and retries on the next document`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakeControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, systemUpdate = control)

        applier.apply(ConfigApplyPayload(revision = "r1", systemUpdate = ConfigSystemUpdate("automatic")))
        control.releaseOutcome = PolicyOutcome.Failed("binder timeout")

        val r2 = applier.apply(ConfigApplyPayload(revision = "r2", systemUpdate = null))
        assertFalse(ConfigApplier.succeeded(r2))
        assertEquals(ConfigOutcome.failed("binder timeout"), r2.outcomes["systemUpdate"])
        assertEquals(setOf("systemUpdate"), store.unreleased)

        control.releaseOutcome = PolicyOutcome.Applied
        val r3 = applier.apply(ConfigApplyPayload(revision = "r3", systemUpdate = null))
        assertTrue(ConfigApplier.succeeded(r3))
        assertEquals(2, control.releases)
        assertEquals(emptySet<String>(), store.unreleased)
    }

    @Test
    fun `unsupported outcome does not block saving the revision`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakeControl().apply { applyOutcome = PolicyOutcome.Unsupported }
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, systemUpdate = control)

        val r = applier.apply(ConfigApplyPayload(revision = "r1", systemUpdate = ConfigSystemUpdate("postpone")))
        assertTrue(ConfigApplier.succeeded(r))
        assertEquals(ConfigOutcome.UNSUPPORTED, r.outcomes["systemUpdate"])
        assertEquals("r1", store.revision())
    }
}
