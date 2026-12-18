package com.mdmesh.core.config

import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.OrganizationInfo
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOrganization
import com.mdmesh.proto.ConfigOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrganizationSectionTest {
    /** Records each write as `field=value` (null = cleared); fails the fields in [failing]. */
    private class Device(val failing: MutableSet<String> = mutableSetOf()) : OrganizationInfo {
        val calls = mutableListOf<String>()
        override fun set(field: String, value: String?): PolicyOutcome {
            calls += "$field=$value"
            return if (field in failing) PolicyOutcome.Failed("boom") else PolicyOutcome.Applied
        }
    }

    private val device = Device()
    private val applier =
        ConfigApplier(fixedToggles(), noKiosk(), {}, InMemoryConfigStateStore(), organization = device)

    private fun doc(revision: String, organization: ConfigOrganization? = null) =
        ConfigApplyPayload(revision = revision, organization = organization)

    @Test fun `sets each field the document has and reports it per field`() = runTest {
        val r = applier.apply(doc("o1", ConfigOrganization(name = "Example Corp", supportMessage = "Call IT: 5555")))
        assertEquals(listOf("name=Example Corp", "supportMessage=Call IT: 5555"), device.calls)
        assertEquals(ConfigOutcome.APPLIED, r.outcomes["organization.name"])
        assertEquals(ConfigOutcome.APPLIED, r.outcomes["organization.supportMessage"])
        assertNull(r.outcomes["organization.lockScreenInfo"])
    }

    @Test fun `a document without the section leaves the device alone`() = runTest {
        val r = applier.apply(doc("o1"))
        assertEquals(emptyList<String>(), device.calls)
        assertEquals(emptyMap<String, String>(), r.outcomes.filterKeys { it.startsWith("organization") })
    }

    @Test fun `a field the next document drops is cleared, and the others stay`() = runTest {
        applier.apply(doc("o1", ConfigOrganization(name = "Example Corp", lockScreenInfo = "Found? Call IT")))
        device.calls.clear()
        applier.apply(doc("o2", ConfigOrganization(name = "Example Corp")))
        assertEquals(listOf("name=Example Corp", "lockScreenInfo=null"), device.calls)
    }

    @Test fun `a document without the section clears what the last one set`() = runTest {
        applier.apply(doc("o1", ConfigOrganization(name = "Example Corp", supportMessage = "Call IT")))
        device.calls.clear()
        applier.apply(doc("o2"))
        assertEquals(listOf("name=null", "supportMessage=null"), device.calls)
    }

    @Test fun `a blank field is not managed`() = runTest {
        applier.apply(doc("o1", ConfigOrganization(name = " ", supportMessage = "")))
        assertEquals(emptyList<String>(), device.calls)
    }

    @Test fun `a failed write is reported and a failed clear is tried again by the next document`() = runTest {
        device.failing += "name"
        val failed = applier.apply(doc("o1", ConfigOrganization(name = "Example Corp")))
        assertEquals(ConfigOutcome.failed("boom"), failed.outcomes["organization.name"])

        applier.apply(doc("o2"))
        device.calls.clear()
        applier.apply(doc("o3"))
        assertEquals(listOf("name=null"), device.calls)
    }
}
