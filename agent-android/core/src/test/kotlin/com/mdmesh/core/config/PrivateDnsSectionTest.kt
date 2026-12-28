package com.mdmesh.core.config

import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.privatedns.PrivateDnsControl
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.ConfigPrivateDns
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateDnsSectionTest {

    private class FakePrivateDnsControl : PrivateDnsControl {
        val applied = mutableListOf<ConfigPrivateDns>()
        var releaseCount = 0
        var nextApplyOutcome: PolicyOutcome = PolicyOutcome.Applied
        var nextReleaseOutcome: PolicyOutcome = PolicyOutcome.Applied

        override fun isSupported(): Boolean = true

        override fun apply(config: ConfigPrivateDns): PolicyOutcome {
            applied += config
            return nextApplyOutcome
        }

        override fun release(): PolicyOutcome {
            releaseCount++
            return nextReleaseOutcome
        }
    }

    @Test fun `host_not_serving is deferred and non-blocking, and reapplyPrivateDns heals it later`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakePrivateDnsControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, privateDns = control)

        control.nextApplyOutcome = PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING)
        val desired = ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net", lock = true)
        val first = applier.apply(ConfigApplyPayload(revision = "r1", privateDns = desired))
        assertEquals(ConfigOutcome.deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING), first.outcomes["privateDns"])
        assertTrue("deferred must not block saving the document", ConfigApplier.succeeded(first))
        assertEquals("r1", store.load()?.revision)

        // Connectivity returns -> periodic self-heal retries privateDns only.
        control.nextApplyOutcome = PolicyOutcome.Applied
        assertEquals(ConfigOutcome.APPLIED, applier.reapplyPrivateDns())
        assertEquals(listOf(desired, desired), control.applied)
    }

    @Test fun `applies when present, releases when omitted, and reapplyPrivateDns is null when unmanaged`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakePrivateDnsControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, privateDns = control)

        assertNull(applier.reapplyPrivateDns())

        val r0 = applier.apply(ConfigApplyPayload(revision = "r0"))
        assertTrue(ConfigApplier.succeeded(r0))
        assertEquals(0, control.releaseCount)
        assertFalse("privateDns" in r0.outcomes)
        assertNull(applier.reapplyPrivateDns())

        val desired = ConfigPrivateDns(mode = "hostname", host = "dns.google", lock = true)
        val r1 = applier.apply(ConfigApplyPayload(revision = "r1", privateDns = desired))
        assertEquals(ConfigOutcome.APPLIED, r1.outcomes["privateDns"])

        val r2 = applier.apply(ConfigApplyPayload(revision = "r2"))
        assertTrue(ConfigApplier.succeeded(r2))
        assertEquals(1, control.releaseCount)
    }
}
