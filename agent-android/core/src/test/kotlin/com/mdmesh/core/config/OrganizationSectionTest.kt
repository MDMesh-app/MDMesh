package com.mdmesh.core.config

import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.organization.OrganizationControl
import com.mdmesh.policy.organization.OrganizationField
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOrganization
import com.mdmesh.proto.ConfigOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrganizationSectionTest {

    private class FakeOrganizationControl : OrganizationControl {
        val applied = mutableListOf<Pair<OrganizationField, String>>()
        val released = mutableListOf<OrganizationField>()
        var failRelease: OrganizationField? = null
        var supported = true

        override fun isSupported(): Boolean = supported

        override fun apply(field: OrganizationField, value: String): PolicyOutcome {
            if (!supported) return PolicyOutcome.Unsupported
            applied += field to value
            return PolicyOutcome.Applied
        }

        override fun release(field: OrganizationField): PolicyOutcome {
            if (!supported) return PolicyOutcome.Unsupported
            released += field
            return if (field == failRelease) PolicyOutcome.Failed("clear failed") else PolicyOutcome.Applied
        }
    }

    @Test
    fun `applies set sub-keys and leaves unmanaged fields untouched`() = runTest {
        val control = FakeOrganizationControl()
        val store = InMemoryConfigStateStore()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, organization = control)

        val result = applier.apply(
            ConfigApplyPayload(
                revision = "r1",
                organization = ConfigOrganization(
                    name = "Acme",
                    lockScreenInfo = "Call IT",
                ),
            ),
        )

        assertTrue(ConfigApplier.succeeded(result))
        assertEquals(ConfigOutcome.APPLIED, result.outcomes["organization.name"])
        assertEquals(ConfigOutcome.APPLIED, result.outcomes["organization.lockScreenInfo"])
        assertFalse(result.outcomes.containsKey("organization.shortSupportMessage"))
        assertFalse(result.outcomes.containsKey("organization.longSupportMessage"))
        assertEquals(
            listOf(OrganizationField.NAME to "Acme", OrganizationField.LOCK_SCREEN_INFO to "Call IT"),
            control.applied,
        )
        assertTrue(control.released.isEmpty())
    }

    @Test
    fun `managed to unmanaged release of one sub-key clears only that sub-key`() = runTest {
        val control = FakeOrganizationControl()
        val store = InMemoryConfigStateStore()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, organization = control)

        applier.apply(
            ConfigApplyPayload(
                revision = "r1",
                organization = ConfigOrganization(
                    name = "Acme",
                    lockScreenInfo = "Call IT",
                    shortSupportMessage = "Blocked by IT",
                ),
            ),
        )
        control.applied.clear()

        // Drop lockScreenInfo; keep name and shortSupportMessage; longSupportMessage was never managed.
        val result = applier.apply(
            ConfigApplyPayload(
                revision = "r2",
                organization = ConfigOrganization(
                    name = "Acme",
                    shortSupportMessage = "Blocked by IT",
                ),
            ),
        )

        assertTrue(ConfigApplier.succeeded(result))
        assertEquals(listOf(OrganizationField.LOCK_SCREEN_INFO), control.released)
    }

    @Test
    fun `omitting the entire organization section releases only previously managed sub-keys`() = runTest {
        val control = FakeOrganizationControl()
        val store = InMemoryConfigStateStore()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, organization = control)

        applier.apply(
            ConfigApplyPayload(
                revision = "r1",
                organization = ConfigOrganization(name = "Acme", longSupportMessage = "Help desk"),
            ),
        )
        control.applied.clear()

        val result = applier.apply(ConfigApplyPayload(revision = "r2", organization = null))
        assertTrue(ConfigApplier.succeeded(result))
        assertEquals(
            listOf(OrganizationField.NAME, OrganizationField.LONG_SUPPORT_MESSAGE),
            control.released,
        )
    }

    @Test
    fun `a failed release stays in unreleased and is retried on the next document`() = runTest {
        val control = FakeOrganizationControl()
        val store = InMemoryConfigStateStore()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, organization = control)

        applier.apply(
            ConfigApplyPayload(
                revision = "r1",
                organization = ConfigOrganization(name = "Acme"),
            ),
        )

        control.failRelease = OrganizationField.NAME
        val failed = applier.apply(ConfigApplyPayload(revision = "r2", organization = null))
        assertFalse(ConfigApplier.succeeded(failed))
        assertEquals(ConfigOutcome.failed("clear failed"), failed.outcomes["organization.name"])
        assertTrue("organization.name" in store.unreleased)

        control.failRelease = null
        control.released.clear()
        val retried = applier.apply(ConfigApplyPayload(revision = "r3", organization = null))
        assertTrue(ConfigApplier.succeeded(retried))
        assertEquals(listOf(OrganizationField.NAME), control.released)
        assertTrue(store.unreleased.isEmpty())
    }
}
