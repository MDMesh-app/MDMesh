package com.mdmesh.core.config

import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.reportedRevision
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.privatedns.PrivateDnsControl
import com.mdmesh.policy.wifi.ScheduleSelfHealContext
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

        val healChecks = mutableListOf<Triple<ConfigPrivateDns, Long?, ScheduleSelfHealContext?>>()
        var nextHeal = false

        override fun selfHeal(
            managed: ConfigPrivateDns,
            lastCheckInOkMs: Long?,
            schedule: ScheduleSelfHealContext?,
        ): Boolean {
            healChecks += Triple(managed, lastCheckInOkMs, schedule)
            return nextHeal
        }
    }

    private class RecordingRetryScheduler : PrivateDnsRetryScheduler {
        var scheduled = false
        var scheduleCalls = 0
        var cancelCalls = 0
        var recoveredCalls = 0

        override fun schedule() {
            scheduled = true
            scheduleCalls++
        }

        override fun cancel() {
            scheduled = false
            cancelCalls++
        }

        override fun onRecovered() {
            recoveredCalls++
        }
    }

    @Test fun `host_not_serving schedules retry and reapplyPrivateDns cancels, marks stale, and nudges recovery`() =
        runTest {
            val store = InMemoryConfigStateStore()
            val control = FakePrivateDnsControl()
            val retry = RecordingRetryScheduler()
            val applier = ConfigApplier(
                fixedToggles(),
                noKiosk(),
                {},
                store,
                privateDns = control,
                privateDnsRetry = retry,
            )

            control.nextApplyOutcome = PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING)
            val desired = ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net", lock = true)
            val first = applier.apply(ConfigApplyPayload(revision = "r1", privateDns = desired))
            assertEquals(
                ConfigOutcome.deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING),
                first.outcomes["privateDns"],
            )
            assertTrue("deferred must not block saving the document", ConfigApplier.succeeded(first))
            assertEquals("r1", store.load()?.revision)
            assertTrue("periodic retry must be scheduled on Deferred(host_not_serving)", retry.scheduled)
            assertEquals(1, retry.scheduleCalls)
            assertEquals(0, retry.recoveredCalls)

            // Still unreachable -> keeps periodic retry scheduled, does not mark stale or report recovery.
            assertEquals(
                ConfigOutcome.deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING),
                applier.reapplyPrivateDns(),
            )
            assertTrue(retry.scheduled)
            assertEquals("r1", store.reportedRevision())
            assertEquals(0, retry.recoveredCalls)

            // Connectivity returns -> periodic self-heal converges, cancels retry, marks stale, and nudges check-in.
            control.nextApplyOutcome = PolicyOutcome.Applied
            assertEquals(ConfigOutcome.APPLIED, applier.reapplyPrivateDns())
            assertEquals(listOf(desired, desired, desired), control.applied)
            assertFalse("periodic retry must be cancelled on convergence", retry.scheduled)
            assertEquals(ConfigStateStore.STALE_REVISION, store.reportedRevision())
            assertEquals(1, retry.recoveredCalls)
        }

    @Test fun `normal configs never schedule retry and removal cancels pending retry`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakePrivateDnsControl()
        val retry = RecordingRetryScheduler()
        val applier = ConfigApplier(
            fixedToggles(),
            noKiosk(),
            {},
            store,
            privateDns = control,
            privateDnsRetry = retry,
        )

        assertNull(applier.reapplyPrivateDns())
        assertFalse(retry.scheduled)
        assertEquals(0, retry.scheduleCalls)

        val r0 = applier.apply(ConfigApplyPayload(revision = "r0"))
        assertTrue(ConfigApplier.succeeded(r0))
        assertEquals(0, control.releaseCount)
        assertFalse("privateDns" in r0.outcomes)
        assertEquals(0, retry.scheduleCalls)
        assertNull(applier.reapplyPrivateDns())

        val desired = ConfigPrivateDns(mode = "hostname", host = "dns.google", lock = true)
        val r1 = applier.apply(ConfigApplyPayload(revision = "r1", privateDns = desired))
        assertEquals(ConfigOutcome.APPLIED, r1.outcomes["privateDns"])
        assertEquals(0, retry.scheduleCalls)
        assertFalse(retry.scheduled)

        // Transition to deferred -> scheduled; removing privateDns -> cancelled.
        control.nextApplyOutcome = PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING)
        val r2 = applier.apply(ConfigApplyPayload(revision = "r2", privateDns = desired))
        assertEquals(ConfigOutcome.deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING), r2.outcomes["privateDns"])
        assertTrue(retry.scheduled)

        val r3 = applier.apply(ConfigApplyPayload(revision = "r3"))
        assertTrue(ConfigApplier.succeeded(r3))
        assertEquals(1, control.releaseCount)
        assertFalse("removing privateDns must cancel periodic retry", retry.scheduled)
    }

    @Test fun `unsupported privateDns cancels periodic retry`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakePrivateDnsControl()
        val retry = RecordingRetryScheduler()
        val applier = ConfigApplier(
            fixedToggles(),
            noKiosk(),
            {},
            store,
            privateDns = control,
            privateDnsRetry = retry,
        )

        control.nextApplyOutcome = PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING)
        val desired = ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net")
        applier.apply(ConfigApplyPayload(revision = "r1", privateDns = desired))
        assertTrue(retry.scheduled)

        control.nextApplyOutcome = PolicyOutcome.Unsupported
        assertEquals(ConfigOutcome.UNSUPPORTED, applier.reapplyPrivateDns())
        assertFalse(retry.scheduled)
        assertEquals(0, retry.recoveredCalls)
    }

    @Test fun `boot reapplyPersisted recovering from deferred keeps retry scheduled until reapplyPrivateDns reports`() =
        runTest {
            val store = InMemoryConfigStateStore()
            val control = FakePrivateDnsControl()
            val retry = RecordingRetryScheduler()
            val applier = ConfigApplier(
                fixedToggles(),
                noKiosk(),
                {},
                store,
                privateDns = control,
                privateDnsRetry = retry,
            )

            control.nextApplyOutcome = PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING)
            val desired = ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net", lock = true)
            applier.apply(ConfigApplyPayload(revision = "r1", privateDns = desired))
            assertTrue(retry.scheduled)
            assertEquals("r1", store.reportedRevision())

            // Boot reapply succeeds once network is back, but never reports to the server itself:
            // keep the periodic retry scheduled so reapplyPrivateDns can mark stale and clear in_sync_deferred.
            control.nextApplyOutcome = PolicyOutcome.Applied
            val boot = applier.reapplyPersisted()
            assertEquals(ConfigOutcome.APPLIED, boot?.outcomes?.get("privateDns"))
            assertTrue(
                "boot reapplyPersisted must not cancel pending retry before convergence is reported",
                retry.scheduled,
            )
            assertEquals("r1", store.reportedRevision())
            assertEquals(0, retry.recoveredCalls)

            // Periodic retry then runs, cancels itself, marks config stale, and nudges recovery check-in.
            assertEquals(ConfigOutcome.APPLIED, applier.reapplyPrivateDns())
            assertFalse(retry.scheduled)
            assertEquals(ConfigStateStore.STALE_REVISION, store.reportedRevision())
            assertEquals(1, retry.recoveredCalls)
        }

    @Test fun `a healed strict host marks the configuration stale until the server re-sends it`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakePrivateDnsControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, privateDns = control)
        val managed = ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net", lock = true)
        val doc = ConfigApplyPayload(revision = "r1", privateDns = managed)
        applier.apply(doc)

        assertFalse("not due, or not strict", applier.selfHealPrivateDns { 5L })
        assertEquals("r1", store.reportedRevision())

        control.nextHeal = true
        val closed = ScheduleSelfHealContext(effectiveOpen = false)
        assertTrue(applier.selfHealPrivateDns({ closed }) { 7L })
        assertEquals(listOf(Triple(managed, 5L, null), Triple(managed, 7L, closed)), control.healChecks)
        assertEquals(ConfigStateStore.STALE_REVISION, store.reportedRevision())
        assertEquals("the document is kept for the boot re-apply", doc, store.load())

        applier.apply(doc)
        assertEquals("the host is set again", 2, control.applied.size)
        assertEquals("r1", store.reportedRevision())
    }

    @Test fun `a host no configuration manages is never healed`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakePrivateDnsControl().apply { nextHeal = true }
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, privateDns = control)
        assertFalse("no configuration yet", applier.selfHealPrivateDns { null })
        applier.apply(ConfigApplyPayload(revision = "r1"))
        assertFalse(applier.selfHealPrivateDns { null })
        assertEquals(emptyList<Any>(), control.healChecks)
        assertEquals("r1", store.reportedRevision())
    }
}
