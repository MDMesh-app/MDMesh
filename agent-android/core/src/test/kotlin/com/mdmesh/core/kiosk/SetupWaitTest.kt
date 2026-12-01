package com.mdmesh.core.kiosk

import com.mdmesh.core.kiosk.SetupWait.Companion.CAP_MS
import org.junit.Assert.assertEquals
import org.junit.Test

class SetupWaitTest {
    private class MemStore : SetupWaitStore {
        var clock: SetupWaitStore.Clock? = null
        override fun load() = clock
        override fun save(clock: SetupWaitStore.Clock) { this.clock = clock }
        override fun clear() { clock = null }
    }

    private val store = MemStore()
    private var boot = 7L // BOOT_COUNT; 0: the ROM keeps none
    private var now = 0L

    /** A new [SetupWait] for each check, as each re-apply reads the clock afresh. */
    private fun check(): Long = SetupWait(store, { boot }, { now }).check()

    private fun reboot(uptime: Long = 0L) { boot++; now = uptime }

    private val min = 60_000L

    @Test fun `the wait counts from the first deferral and ends at the cap`() {
        now = 5 * min
        assertEquals(CAP_MS, check())
        now = 9 * min
        assertEquals(CAP_MS - 4 * min, check())
        now = 5 * min + CAP_MS
        assertEquals(0, check())
        now += min
        assertEquals("over stays over", 0, check())
    }

    @Test fun `the cap leaves room for an update during the wizard`() {
        assertEquals(30 * min, CAP_MS)
        assertEquals(3, SetupWait.MAX_REBOOTS)
    }

    @Test fun `a later boot counts from its start and adds the time waited before`() {
        now = 2 * min
        check()
        now = 5 * min
        check() // 3 min waited in the first boot
        reboot(uptime = 1 * min)
        assertEquals("3 min before, 1 min this boot", CAP_MS - 4 * min, check())
    }

    @Test fun `two reboots still wait, the third enters`() {
        check()
        reboot(); assertEquals(CAP_MS, check())
        reboot(); assertEquals(CAP_MS, check())
        reboot(); assertEquals(0, check())
    }

    @Test fun `reboots missed between checks are counted from the boot count`() {
        check()
        boot += 3
        assertEquals(0, check())
    }

    @Test fun `a reboot seen by its uptime and then by its boot count is one reboot`() {
        now = 4 * min
        check()
        now = 1 * min // the new boot, checked before BOOT_COUNT has moved
        check()
        boot++
        now = 2 * min
        check()
        boot++; now = 0
        assertEquals("two reboots, not three: 2 min of the second boot waited", CAP_MS - 2 * min, check())
    }

    @Test fun `without BOOT_COUNT, reboots are counted from uptime going backwards`() {
        boot = 0
        now = 2 * min
        check()
        now = 0
        assertEquals("counted from the first wait", CAP_MS, check())
        now = min
        check()
        now = 0
        assertEquals(CAP_MS - min, check())
        now = min
        check()
        now = 0
        assertEquals("the third reboot", 0, check())
    }

    @Test fun `BOOT_COUNT unreadable for a moment is no reboot`() {
        check()
        boot = 0
        now = min
        check()
        boot = 7
        now = 2 * min
        assertEquals(CAP_MS - 2 * min, check())
    }

    @Test fun `ending forgets the wait`() {
        check()
        reboot(); reboot()
        SetupWait(store, { boot }, { now }).end()
        reboot()
        assertEquals("a fresh wait", CAP_MS, check())
    }
}
