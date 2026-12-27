package com.mdmesh.core.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SimInventoryTest {

    private val iccidA = "0012345678901234567"
    private val iccidB = "8912345678901234567"

    @Test
    fun `valid ICCID preserves leading zeros`() {
        assertEquals(iccidA, IccidSanitizer.validOrNull(iccidA))
        assertEquals(iccidA, IccidSanitizer.validOrNull(" $iccidA "))
    }

    @Test
    fun `accepts 18 through 22 digits`() {
        for (length in MIN_ICCID_LENGTH..MAX_ICCID_LENGTH) {
            val value = "0".repeat(length)
            assertEquals(value, IccidSanitizer.validOrNull(value))
        }
    }

    @Test
    fun `rejects invalid ICCID values`() {
        val invalid = listOf(
            null,
            "",
            " ",
            "1".repeat(MIN_ICCID_LENGTH - 1),
            "1".repeat(MAX_ICCID_LENGTH + 1),
            "12345678901234567A",
            "1234-56789012345678",
            "123456789012345678\n9",
        )

        invalid.forEach {
            assertNull(IccidSanitizer.validOrNull(it))
        }
    }

    @Test
    fun `deduplicates valid ICCIDs`() {
        val result = IccidSanitizer.unique(
            listOf(iccidA, iccidA, null, "invalid", iccidB),
        )
        assertEquals(listOf(iccidA, iccidB), result)
    }

    @Test
    fun `preserves physical SIM metadata`() {
        val sim = SimIdentityMapper.create(
            iccidA,
            0,
            SUB_ID_A,
            false,
            "Example Carrier",
        )!!

        assertEquals(iccidA, sim.iccid)
        assertEquals(0, sim.slotIndex)
        assertEquals(SUB_ID_A, sim.subscriptionId)
        assertEquals(false, sim.embedded)
        assertEquals("Example Carrier", sim.carrierName)
    }

    @Test
    fun `preserves eSIM metadata`() {
        val sim = SimIdentityMapper.create(
            iccidB,
            1,
            SUB_ID_B,
            true,
            "Example eSIM",
        )!!

        assertEquals(1, sim.slotIndex)
        assertEquals(SUB_ID_B, sim.subscriptionId)
        assertEquals(true, sim.embedded)
    }

    @Test
    fun `keeps subscription metadata when ICCID is unavailable`() {
        val sim = SimIdentityMapper.create(
            null,
            0,
            SUB_ID_A,
            false,
            "Example Carrier",
        )!!

        assertNull(sim.iccid)
        assertEquals(0, sim.slotIndex)
        assertEquals(SUB_ID_A, sim.subscriptionId)
    }

    @Test
    fun `drops record when every field is invalid or missing`() {
        assertNull(SimIdentityMapper.create("invalid", -1, -1, null, "  "))
    }

    @Test
    fun `normalizes invalid fields while keeping valid metadata`() {
        val sim = SimIdentityMapper.create("invalid", -1, -1, false, "  ")!!

        assertNull(sim.iccid)
        assertNull(sim.slotIndex)
        assertNull(sim.subscriptionId)
        assertEquals(false, sim.embedded)
        assertNull(sim.carrierName)
    }

    @Test
    fun `keeps distinct subscriptions sorted by slot index`() {
        val second = SimIdentityMapper.create(iccidB, 1, SUB_ID_B, true, "Carrier B")!!
        val first = SimIdentityMapper.create(iccidA, 0, SUB_ID_A, false, "Carrier A")!!

        assertEquals(
            listOf(first, second),
            SimIdentityMapper.unique(listOf(second, first)),
        )
    }

    @Test
    fun `deduplicates repeated subscription IDs`() {
        val first = SimIdentityMapper.create(iccidA, 0, SUB_ID_A, false, "Carrier A")!!
        val duplicate = first.copy(carrierName = "Other")

        assertEquals(
            listOf(first),
            SimIdentityMapper.unique(listOf(first, duplicate)),
        )
    }

    @Test
    fun `deduplicates ICCID when subscription ID missing`() {
        val first = SimIdentityMapper.create(iccidA, 0, null, false, null)!!
        val duplicate = first.copy(slotIndex = 1)

        assertEquals(
            listOf(first),
            SimIdentityMapper.unique(listOf(first, duplicate)),
        )
    }

    private companion object {
        const val MIN_ICCID_LENGTH = 18
        const val MAX_ICCID_LENGTH = 22
        const val SUB_ID_A = 10
        const val SUB_ID_B = 11
    }
}
