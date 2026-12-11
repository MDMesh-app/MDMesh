package com.mdmesh.core.kiosk

import android.os.UserManager
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.kiosk.OverlayReads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** The guard's overlay restriction: held unless a kiosk app has overlay access, read past the restriction it holds. */
class KioskGuardOverlayTest : GuardTestBase() {
    private val appsControl = UserManager.DISALLOW_APPS_CONTROL
    private val windows = UserManager.DISALLOW_CREATE_WINDOWS
    private val reset = UserManager.DISALLOW_FACTORY_RESET
    private val unknownSources = UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES

    /**
     * App ops as the guard reads it: while the restriction applies, a read says "denied" (but for a priv-app's), and
     * a lift reaches it [lag] reads late (`UserManagerService` posts it). Each change of the restriction notifies the
     * watchers naming no app, as app ops does; [heard] counts the reconciles those would schedule.
     */
    private inner class FakeAppOps(val d: FakeGuardDevice, var lag: Int = 2) : OverlayReads {
        val granted = mutableSetOf<String>()
        val priv = mutableSetOf<String>()
        var heard = 0
        lateinit var guard: KioskGuard
        private var applied = false
        private var late = 0

        var polls = 0

        init {
            d.beforeChange = { if (it.startsWith("restriction:$windows") && guard.overlayAccessChanged(null)) heard++ }
        }

        private fun applied(): Boolean {
            if (windows in d.restrictions) { applied = true; late = lag } else if (late > 0) late-- else applied = false
            return applied
        }
        override fun restricted() = applied().also { polls++ }
        override fun requestedByAny(apps: Collection<String>) = "com.kiosk" in apps
        override fun grantedToAny(apps: Collection<String>) = applied().let { blind ->
            apps.any { it in granted && (!blind || it in priv) }
        }
        fun lifts() = d.log.count { it == "restriction:$windows:false" }
    }

    private fun overlayGuard(d: FakeGuardDevice, ops: FakeAppOps) =
        KioskGuard(d, LoggedRecords(d), AGENT, overlays = ops) { false }.also { ops.guard = it }

    // #336: a kiosk app the admin chose to draw over others (remote support) can, once granted overlay access.
    @Test fun `overlays are allowed in kiosk only while a kiosk app has overlay access granted`() {
        val d = device()
        val ops = FakeAppOps(d).apply { granted += "com.kiosk" }
        val g = overlayGuard(d, ops)
        assertEquals(KioskResult.Ok, g.arm(setOf("com.kiosk")))
        assertEquals(setOf(appsControl, unknownSources, reset), d.restrictions)
        ops.granted.clear() // revoked in kiosk: read as is, the restriction being off
        assertTrue(g.overlayAccessChanged("com.kiosk"))
        g.arm(setOf("com.kiosk"))
        assertTrue(windows in d.restrictions)
        ops.granted += "com.kiosk" // granted again in kiosk (Settings allowlisted): only a lift can read it
        assertTrue(g.overlayAccessChanged("com.kiosk"))
        g.arm(setOf("com.kiosk"))
        assertFalse(windows in d.restrictions)
    }

    @Test fun `overlay access is read again once per process, past a restriction an older process left`() {
        val d = device()
        overlayGuard(d, FakeAppOps(d)).arm(setOf("com.kiosk")) // not granted: held, then the process ends
        assertTrue(windows in d.restrictions)
        val ops = FakeAppOps(d).apply { granted += "com.kiosk" } // granted while no process watched (an update)
        val g = overlayGuard(d, ops)
        g.arm(setOf("com.kiosk"))
        assertFalse(windows in d.restrictions)
        ops.granted.clear()
        d.restrictions += windows
        g.arm(setOf("com.kiosk"))
        assertEquals("once per process, then only on a change naming a kiosk app", 1, ops.lifts())
    }

    @Test fun `a change naming no app or another app reads nothing again, so the guard's own lift can't loop`() {
        val d = device()
        val ops = FakeAppOps(d)
        val g = overlayGuard(d, ops)
        g.arm(setOf("com.kiosk"))
        assertFalse(g.overlayAccessChanged("com.other"))
        assertTrue(g.overlayAccessChanged("com.kiosk"))
        ops.heard = 0
        repeat(LOOP_BOUND) { g.arm(setOf("com.kiosk")) } // each reconcile its notifications would schedule
        assertEquals("the guard's own lift and re-set name no app", 0, ops.heard)
        assertEquals("the one change, read once", 1, ops.lifts())
        assertTrue(windows in d.restrictions)
    }

    @Test(timeout = 5_000)
    fun `a lift app ops doesn't apply in time reads as denied, and the restriction goes back on`() {
        val d = device()
        val ops = FakeAppOps(d, lag = Int.MAX_VALUE).apply { granted += "com.kiosk" }
        val g = overlayGuard(d, ops)
        d.restrictions += windows
        val started = System.nanoTime()
        g.arm(setOf("com.kiosk"))
        assertTrue(System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(KioskGuard.LIFT_WAIT_MS * 4))
        assertEquals(1, ops.lifts())
        assertTrue("fails closed", windows in d.restrictions)
    }

    @Test fun `a priv-app kiosk app's access is read through the restriction, with no lift`() {
        val d = device()
        val ops = FakeAppOps(d).apply { granted += "com.kiosk"; priv += "com.kiosk" }
        val g = overlayGuard(d, ops)
        d.restrictions += windows
        g.arm(setOf("com.kiosk"))
        assertFalse(windows in d.restrictions)
        assertEquals("no lift to read it", 0, ops.polls)
    }

    @Test fun `a switch away from the overlay app's kiosk blocks overlays again at commit`() {
        val d = device()
        val g = overlayGuard(d, FakeAppOps(d).apply { granted += "com.kiosk" })
        g.arm(setOf("com.kiosk"))
        g.arm(setOf("com.other"))
        assertFalse("both kiosks' apps run until the commit", windows in d.restrictions)
        assertEquals(KioskResult.Ok, g.commit(setOf("com.other")))
        assertTrue(windows in d.restrictions)
        assertEquals(KioskResult.Ok, g.disarm())
        assertFalse(windows in d.restrictions)
    }

    // #336: an app granted before it is a kiosk app: its grant was heard while the guard didn't protect it.
    @Test fun `a switch to a kiosk whose app already has overlay access lets it draw`() {
        val d = device()
        val g = overlayGuard(d, FakeAppOps(d).apply { granted += "com.kiosk" })
        g.arm(setOf("com.other"))
        assertTrue(windows in d.restrictions)
        g.arm(setOf("com.kiosk"))
        assertEquals(KioskResult.Ok, g.commit(setOf("com.kiosk")))
        assertFalse(windows in d.restrictions)
    }

    @Test fun `an app with overlay access added to the running kiosk can draw`() {
        val d = device()
        val g = overlayGuard(d, FakeAppOps(d).apply { granted += "com.kiosk" })
        g.arm(setOf("com.other"))
        assertFalse("not a kiosk app yet: no run", g.overlayAccessChanged("com.kiosk"))
        g.arm(setOf("com.other", "com.kiosk"))
        assertEquals(KioskResult.Ok, g.commit(setOf("com.other", "com.kiosk")))
        assertFalse(windows in d.restrictions)
    }

    @Test fun `an app granted while out of the kiosk is read again when it comes back`() {
        val d = device()
        val ops = FakeAppOps(d)
        val g = overlayGuard(d, ops)
        g.arm(setOf("com.kiosk")) // read: not granted
        g.arm(setOf("com.other"))
        g.commit(setOf("com.other"))
        ops.granted += "com.kiosk"
        assertFalse(g.overlayAccessChanged("com.kiosk"))
        g.arm(setOf("com.kiosk"))
        g.commit(setOf("com.kiosk"))
        assertFalse(windows in d.restrictions)
        assertEquals("read once on its return", 1, ops.lifts())
    }

    @Test fun `a switch whose old overlay app can't be unblocked still blocks overlays for the new kiosk`() {
        val d = device()
        val g = overlayGuard(d, FakeAppOps(d).apply { granted += "com.kiosk" })
        g.arm(setOf("com.kiosk"))
        assertFalse(windows in d.restrictions)
        d.stuckBlocked += "com.kiosk"
        g.arm(setOf("com.other"))
        g.commit(setOf("com.other"))
        assertTrue("com.kiosk stays protected", g.protects("com.kiosk"))
        assertTrue("com.other has no overlay access", windows in d.restrictions)
    }

    private companion object {
        const val LOOP_BOUND = 5
    }
}
