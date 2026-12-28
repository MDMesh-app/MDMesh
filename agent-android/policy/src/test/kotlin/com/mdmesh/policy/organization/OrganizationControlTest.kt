package com.mdmesh.policy.organization

import com.mdmesh.policy.PolicyOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrganizationControlTest {

    private class FakeOrganizationPlatform(
        override val sdkInt: Int = 34,
        var deviceOwner: Boolean = true,
    ) : OrganizationPlatform {
        val values = mutableMapOf<OrganizationField, String?>()
        val writes = mutableListOf<Pair<OrganizationField, String?>>()
        var writeFailure: PolicyOutcome? = null
        var readbackOverride: MutableMap<OrganizationField, Result<String?>> = mutableMapOf()

        override fun isDeviceOwner(): Boolean = deviceOwner

        override fun write(field: OrganizationField, value: String?): PolicyOutcome {
            writes += field to value
            writeFailure?.let { return it }
            values[field] = value
            return PolicyOutcome.Applied
        }

        override fun read(field: OrganizationField): Result<String?> =
            readbackOverride[field] ?: Result.success(values[field])
    }

    @Test
    fun `isSupported requires Device Owner and API 24+`() {
        assertTrue(DpmOrganizationControl(FakeOrganizationPlatform(sdkInt = 24, deviceOwner = true)).isSupported())
        assertFalse(DpmOrganizationControl(FakeOrganizationPlatform(sdkInt = 23, deviceOwner = true)).isSupported())
        assertFalse(DpmOrganizationControl(FakeOrganizationPlatform(sdkInt = 34, deviceOwner = false)).isSupported())
    }

    @Test
    fun `apply writes and verifies readback for every organization field`() {
        val platform = FakeOrganizationPlatform()
        val control = DpmOrganizationControl(platform)

        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.NAME, "Acme"))
        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.LOCK_SCREEN_INFO, "Call IT"))
        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.SHORT_SUPPORT_MESSAGE, "Blocked"))
        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.LONG_SUPPORT_MESSAGE, "Long info"))

        assertEquals("Acme", platform.values[OrganizationField.NAME])
        assertEquals("Call IT", platform.values[OrganizationField.LOCK_SCREEN_INFO])
        assertEquals("Blocked", platform.values[OrganizationField.SHORT_SUPPORT_MESSAGE])
        assertEquals("Long info", platform.values[OrganizationField.LONG_SUPPORT_MESSAGE])
    }

    @Test
    fun `apply fails when post-write readback does not match`() {
        val platform = FakeOrganizationPlatform()
        platform.readbackOverride[OrganizationField.NAME] = Result.success("Stale")
        val control = DpmOrganizationControl(platform)

        val result = control.apply(OrganizationField.NAME, "Acme")
        assertTrue(result is PolicyOutcome.Failed)
        assertTrue((result as PolicyOutcome.Failed).reason.contains("name"))
    }

    @Test
    fun `release clears only the requested field and verifies readback`() {
        val platform = FakeOrganizationPlatform()
        val control = DpmOrganizationControl(platform)
        control.apply(OrganizationField.NAME, "Acme")
        control.apply(OrganizationField.LOCK_SCREEN_INFO, "Call IT")

        assertEquals(PolicyOutcome.Applied, control.release(OrganizationField.LOCK_SCREEN_INFO))
        assertEquals("Acme", platform.values[OrganizationField.NAME])
        assertEquals(null, platform.values[OrganizationField.LOCK_SCREEN_INFO])

        platform.readbackOverride[OrganizationField.NAME] = Result.success("Still set")
        val failed = control.release(OrganizationField.NAME)
        assertTrue(failed is PolicyOutcome.Failed)
        assertTrue((failed as PolicyOutcome.Failed).reason.contains("name"))
    }

    @Test
    fun `returns Unsupported for organization name on API 24-25 while allowing other fields`() {
        val platform = FakeOrganizationPlatform(sdkInt = 25, deviceOwner = true)
        val control = DpmOrganizationControl(platform)

        assertTrue(control.isSupported())
        assertEquals(PolicyOutcome.Unsupported, control.apply(OrganizationField.NAME, "Acme"))
        assertEquals(PolicyOutcome.Unsupported, control.release(OrganizationField.NAME))
        assertTrue(platform.writes.none { it.first == OrganizationField.NAME })

        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.LOCK_SCREEN_INFO, "Call IT"))
        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.SHORT_SUPPORT_MESSAGE, "Blocked"))
        assertEquals(PolicyOutcome.Applied, control.apply(OrganizationField.LONG_SUPPORT_MESSAGE, "Help desk"))
        assertEquals(PolicyOutcome.Applied, control.release(OrganizationField.LOCK_SCREEN_INFO))
    }

    @Test
    fun `returns Unsupported when not Device Owner`() {
        val platform = FakeOrganizationPlatform(deviceOwner = false)
        val control = DpmOrganizationControl(platform)

        assertEquals(PolicyOutcome.Unsupported, control.apply(OrganizationField.NAME, "Acme"))
        assertEquals(PolicyOutcome.Unsupported, control.release(OrganizationField.NAME))
        assertTrue(platform.writes.isEmpty())
    }
}
