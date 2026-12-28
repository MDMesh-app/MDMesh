package com.mdmesh.core.kiosk

import android.content.ComponentName
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.proto.KioskFeaturesDto
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `#374`: `DpmWrites.statusBarDisabled` hardening and anti-lockout invariants in [KioskApplier]. */
@OptIn(ExperimentalCoroutinesApi::class)
class KioskApplierStatusBarTest {
    private val home = ComponentName("com.mdmesh.agent", "com.mdmesh.agent.KioskHomeAlias")
    private val kioskA = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))

    @Test fun `entering kiosk disables status bar unless systemInfo or home plus notifications are opted in`() =
        runTest {
            val c = FakeController(KioskResult.Ok)
            val store = InMemoryKioskStateStore()
            val a = KioskApplier(c, store, FakeHome(), home) { false }

            // Default kiosk: status bar disabled.
            assertEquals(KioskResult.Ok, a.enter(kioskA))
            // systemInfo = true: status bar kept enabled.
            assertEquals(KioskResult.Ok, a.enter(kioskA.copy(features = KioskFeaturesDto(systemInfo = true))))
            // home = true && notifications = true: status bar kept enabled.
            assertEquals(
                KioskResult.Ok,
                a.enter(kioskA.copy(features = KioskFeaturesDto(home = true, notifications = true))),
            )
            // notifications = true without home = true: Android ignores notifications, so status bar stays disabled.
            assertEquals(KioskResult.Ok, a.enter(kioskA.copy(features = KioskFeaturesDto(notifications = true))))

            assertEquals(listOf(true, false, false, true), c.statusBar)
        }

    @Test fun `exit unconditionally restores statusBarDisabled false across normal, forced, and non-home exits`() =
        runTest {
            // Normal exit
            val normal = FakeController(KioskResult.Ok)
            val s1 = InMemoryKioskStateStore().apply { save(kioskA) }
            assertEquals(KioskResult.Ok, KioskApplier(normal, s1, FakeHome(), home) { true }.exit())
            assertEquals(listOf(false), normal.statusBar)

            // Forced exit even when controller.exit() fails
            val forced = FakeController(KioskResult.Ok, exitResult = KioskResult.Failed("dpm"))
            val s2 = InMemoryKioskStateStore().apply { save(kioskA) }
            KioskApplier(forced, s2, FakeHome(), home) { true }.exit(force = true)
            assertEquals(listOf(false), forced.statusBar)
            assertNull(s2.load())

            // Exit keeping agent as HOME
            val keepHome = FakeController(KioskResult.Ok)
            val s3 = InMemoryKioskStateStore().apply { save(kioskA) }
            KioskApplier(keepHome, s3, FakeHome(), home) { true }.exit(handBackHome = false, force = true)
            assertEquals(listOf(false), keepHome.statusBar)
            assertNull(s3.load())

            // Non-forced failed exit keeps kiosk and does not clear status bar
            val refused = FakeController(KioskResult.Ok, exitResult = KioskResult.Failed("dpm"))
            val s4 = InMemoryKioskStateStore().apply { save(kioskA) }
            assertEquals(KioskResult.Failed("dpm"), KioskApplier(refused, s4, FakeHome(), home) { true }.exit())
            assertFalse(false in refused.statusBar)
            assertNotNull(s4.load())
        }

    @Test fun `holdForSetup restores statusBarDisabled false unless the kiosk was entered this run`() = runTest {
        val waits = object : UserSetup {
            var entered = false
            override fun kioskWaits() = true
            override fun endWait() = Unit
            override fun entered() { entered = true }
            override fun enteredThisRun() = entered
        }

        // Saved kiosk waiting for setup wizard -> status bar restored to false.
        val c1 = FakeController(KioskResult.Ok)
        val s1 = InMemoryKioskStateStore().apply { save(kioskA) }
        KioskApplier(c1, s1, FakeHome(), home, userSetup = waits) { false }.holdForSetup()
        assertEquals(listOf(false), c1.statusBar)

        // No kiosk saved while holding for setup -> status bar restored to false.
        val c2 = FakeController(KioskResult.Ok)
        KioskApplier(c2, InMemoryKioskStateStore(), FakeHome(), home, userSetup = waits) { false }.holdForSetup()
        assertEquals(listOf(false), c2.statusBar)

        // Kiosk intentionally entered this run -> holdForSetup leaves it alone.
        waits.entered = true
        val c3 = FakeController(KioskResult.Ok)
        val s3 = InMemoryKioskStateStore().apply { save(kioskA) }
        KioskApplier(c3, s3, FakeHome(), home, userSetup = waits) { false }.holdForSetup()
        assertTrue(c3.statusBar.isEmpty())
    }

    @Test fun `boot recovery restores statusBarDisabled false when no kiosk wants it hidden`() = runTest {
        val c = FakeController(KioskResult.Ok)
        val store = InMemoryKioskStateStore()

        // Boot without kiosk -> restores false.
        KioskApplier(c, store, FakeHome(), home) { false }.releaseStaleStatusBar()
        assertEquals(listOf(false), c.statusBar)

        // Boot with kiosk opting into systemInfo -> restores false.
        store.save(kioskA.copy(features = KioskFeaturesDto(systemInfo = true)))
        KioskApplier(c, store, FakeHome(), home) { true }.releaseStaleStatusBar()
        assertEquals(listOf(false, false), c.statusBar)

        // Boot with kiosk opting into home + notifications -> restores false.
        store.save(kioskA.copy(features = KioskFeaturesDto(home = true, notifications = true)))
        KioskApplier(c, store, FakeHome(), home) { true }.releaseStaleStatusBar()
        assertEquals(listOf(false, false, false), c.statusBar)

        // Boot with active kiosk wanting status bar hidden -> leaves it alone.
        store.save(kioskA)
        KioskApplier(c, store, FakeHome(), home) { true }.releaseStaleStatusBar()
        assertEquals(listOf(false, false, false), c.statusBar)

        // Boot with saved kiosk held for setup wizard -> restores false.
        val waits = object : UserSetup {
            override fun kioskWaits() = true
            override fun endWait() = Unit
            override fun enteredThisRun() = false
        }
        KioskApplier(c, store, FakeHome(), home, userSetup = waits) { false }.releaseStaleStatusBar()
        assertEquals(listOf(false, false, false, false), c.statusBar)
    }

    @Test fun `stale status bar recovery cannot wipe the flag a concurrent kiosk enter sets`() = runTest {
        val c = FakeController(KioskResult.Ok); val store = GatedFirstLoadStore()
        val a = KioskApplier(c, store, FakeHome(), home) { false }
        launch { a.releaseStaleStatusBar() }
        advanceUntilIdle()
        launch { a.enter(kioskA) }
        advanceUntilIdle()
        store.gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(false, true), c.statusBar)
    }

    @Test fun `statusBarDisabled failures and SecurityException do not brick exit, holdForSetup, or boot recovery`() =
        runTest {
            val cases = listOf<Pair<KioskResult, (Boolean) -> Unit>>(
                KioskResult.Failed("SecurityException: not device owner") to {},
                KioskResult.Unsupported to {},
                KioskResult.Ok to { throw SecurityException("not device owner") },
            )
            for ((result, sideEffect) in cases) {
                val c = FakeController(KioskResult.Ok).apply {
                    statusBarResult = result
                    onStatusBar = sideEffect
                }
                val h = FakeHome()
                val store = InMemoryKioskStateStore().apply { save(kioskA) }
                val a = KioskApplier(c, store, h, home) { true }

                assertEquals(KioskResult.Ok, a.exit())
                assertNull("exit still cleared state", store.load())
                assertEquals("exit still handed back HOME", listOf("claim:false", "oem"), h.log)

                // holdForSetup and boot recovery also succeed without throwing.
                a.holdForSetup()
                a.releaseStaleStatusBar()

                // enter also succeeds when status bar write fails/throws.
                assertEquals(KioskResult.Ok, a.enter(kioskA))
                assertEquals(kioskA, store.load())
            }
        }

    @Test fun `same-boot restart reasserts statusBarDisabled before entering lock task without repeating`() =
        runTest {
            val enteredThisBoot = object : UserSetup {
                override fun kioskWaits() = false
                override fun endWait() = Unit
                override fun enteredThisRun() = true
            }

            // Fresh KioskApplier (simulating process death after saveEntered before setStatusBarBestEffort).
            val c1 = FakeController(KioskResult.Ok)
            val s1 = InMemoryKioskStateStore().apply { save(kioskA) }
            val a1 = KioskApplier(c1, s1, FakeHome(), home, userSetup = enteredThisBoot) { false }
            assertFalse(a1.armSetupWait())
            assertEquals(listOf(true), c1.statusBar)
            // Already asserted in this process -> second check does not duplicate the DPM write.
            assertFalse(a1.armSetupWait())
            assertEquals(listOf(true), c1.statusBar)

            // Same-boot restart for a kiosk opting into systemInfo reasserts false.
            val c2 = FakeController(KioskResult.Ok)
            val s2 = InMemoryKioskStateStore().apply {
                save(kioskA.copy(features = KioskFeaturesDto(systemInfo = true)))
            }
            val a2 = KioskApplier(c2, s2, FakeHome(), home, userSetup = enteredThisBoot) { false }
            assertFalse(a2.armSetupWait())
            assertEquals(listOf(false), c2.statusBar)
        }

    @Test fun `initial statusBarDisabled failure during enter is retried on armSetupWait`() = runTest {
        val setup = object : UserSetup {
            var marked = false
            override fun kioskWaits() = false
            override fun endWait() = Unit
            override fun entered() { marked = true }
            override fun enteredThisRun() = marked
        }
        val c = FakeController(KioskResult.Ok).apply { statusBarResult = KioskResult.Failed("transient") }
        val store = InMemoryKioskStateStore()
        val a = KioskApplier(c, store, FakeHome(), home, userSetup = setup) { false }

        assertEquals(KioskResult.Ok, a.enter(kioskA))
        assertEquals(listOf(true), c.statusBar)

        c.statusBarResult = KioskResult.Ok
        assertFalse(a.armSetupWait())
        assertEquals(listOf(true, true), c.statusBar)
        // Once retried successfully, subsequent armSetupWait calls do not repeat it.
        assertFalse(a.armSetupWait())
        assertEquals(listOf(true, true), c.statusBar)
    }

    @Test fun `failed statusBarDisabled restore on exit is retried by outside-kiosk reconcileGuard`() = runTest {
        val c = FakeController(KioskResult.Ok).apply { statusBarResult = KioskResult.Failed("transient") }
        val store = InMemoryKioskStateStore().apply { save(kioskA) }
        val a = KioskApplier(c, store, FakeHome(), home) { false }

        assertEquals(KioskResult.Ok, a.exit())
        assertNull(store.load())
        assertEquals(listOf(false), c.statusBar)

        // Next outside-kiosk reconcile retries restoring the shade.
        c.statusBarResult = KioskResult.Ok
        assertEquals(KioskResult.Ok, a.reconcileGuard())
        assertEquals(listOf(false, false), c.statusBar)
        // Once restored, further reconciles do not repeat the write.
        assertEquals(KioskResult.Ok, a.reconcileGuard())
        assertEquals(listOf(false, false), c.statusBar)
    }

    @Test fun `returnToKiosk reasserts statusBarDisabled before showing launcher`() = runTest {
        val events = mutableListOf<String>()
        val c = FakeController(KioskResult.Ok).apply { onStatusBar = { events += "statusBar:$it" } }
        val store = InMemoryKioskStateStore().apply { save(kioskA) }
        val h = FakeHome().apply { onLauncher = { events += "launcher" } }
        val a = KioskApplier(c, store, h, home) { false }

        assertTrue(a.returnToKiosk())
        assertEquals(listOf("statusBar:true", "launcher"), events)
        assertEquals(listOf("cleared:com.a", "launcher"), h.log)
    }
}
