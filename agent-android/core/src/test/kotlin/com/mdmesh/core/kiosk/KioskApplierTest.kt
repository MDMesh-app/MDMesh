package com.mdmesh.core.kiosk

import android.content.ComponentName
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.KioskStateStore
import com.mdmesh.kiosk.KioskController
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.proto.KioskBackgroundImageDto
import com.mdmesh.proto.KioskThemeDto
import com.mdmesh.proto.KioskFeaturesDto
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class KioskApplierTest {
    private val home = ComponentName("com.mdmesh.agent", "com.mdmesh.agent.KioskHomeAlias")
    private fun setting(value: Boolean?) = object : SafeModeSetting { override fun current() = value }

    @Test fun `enter ok persists payload and shows launcher`() = runTest {
        val c = FakeController(KioskResult.Ok); val h = FakeHome(); val store = InMemoryKioskStateStore()
        val r = KioskApplier(c, store, h, home) { false }
            .enter(KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a")))
        assertEquals(KioskResult.Ok, r)
        assertEquals(listOf("com.a"), c.entered)
        assertEquals("com.a", store.load()?.pinPackage)
        assertEquals("shown; HOME waits for the lock", listOf("launcher"), h.log)
    }
    @Test fun `a new kiosk is handed on (background prefetch), a repeated or failed entry is not`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val handed = mutableListOf<KioskApplyPayload>()
        var locked = false
        val c = FakeController(KioskResult.Ok)
        val a = KioskApplier(c, InMemoryKioskStateStore(), FakeHome(), home, onEntered = { handed += it }) { locked }
        a.enter(p)
        assertEquals(listOf(p), handed)
        locked = true
        a.enter(p) // already in this kiosk: nothing new to fetch
        assertEquals(1, handed.size)
        c.failFor = listOf("com.b")
        a.enter(KioskApplyPayload(mode = "single", pinPackage = "com.b", allowedPackages = listOf("com.b")))
        assertEquals("a failed entry hands nothing on", 1, handed.size)
    }
    @Test fun `the same kiosk with its image at a new URL is not entered again, but the URL is kept`() = runTest {
        val sha = "a".repeat(64)
        val p = KioskApplyPayload(
            mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"),
            theme = KioskThemeDto(backgroundImage = KioskBackgroundImageDto("https://old.example/1.png", sha)),
        )
        val image = KioskBackgroundImageDto("https://new.example/1.png", sha)
        val moved = p.copy(theme = KioskThemeDto(backgroundImage = image))
        val c = FakeController(KioskResult.Ok); val h = FakeHome(); val store = InMemoryKioskStateStore()
        val handed = mutableListOf<KioskApplyPayload>()
        var locked = false
        val a = KioskApplier(c, store, h, home, onEntered = { handed += it }) { locked }
        a.enter(p)
        locked = true
        h.log.clear()
        a.enter(moved)
        assertEquals("not re-entered", 1, c.enters.size)
        assertEquals("no relaunch, HOME only re-enabled", listOf("claim:true"), h.log.distinct())
        assertEquals("https://new.example/1.png", store.load()?.theme?.backgroundImage?.url)
        assertEquals("prefetch from the new URL", "https://new.example/1.png", handed.last().theme.backgroundImage?.url)
    }
    @Test fun `a new look for the same kiosk is saved in place, never entered again`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val h = FakeHome(); val store = InMemoryKioskStateStore()
        var locked = false
        val a = KioskApplier(c, store, h, home) { locked }
        a.enter(p)
        locked = true
        h.log.clear()
        val looks = listOf(
            KioskThemeDto(backgroundColor = "#FFFFFF"),
            KioskThemeDto(iconSize = "LARGE"),
            KioskThemeDto(backgroundImage = KioskBackgroundImageDto("https://x/1.png", "c".repeat(64), fit = "fit")),
        )
        for (look in looks) {
            val next = p.copy(theme = look)
            assertEquals(KioskResult.Ok, a.enter(next))
            assertEquals("$look: saved", next, store.load())
        }
        assertEquals("entered once", 1, c.enters.size)
        assertEquals("no relaunch, HOME only re-enabled", listOf("claim:true"), h.log.distinct())
    }

    @Test fun `new lock-task features for the same apps enter again with the new flags, lock task on`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val store = InMemoryKioskStateStore()
        var locked = false
        val a = KioskApplier(c, store, FakeHome(), home) { locked }
        a.enter(p)
        locked = true
        val next = p.copy(features = p.features.copy(home = true, notifications = true, systemInfo = true))
        a.enter(next)
        assertEquals("entered again", 2, c.enters.size)
        org.junit.Assert.assertNotEquals("with the new flags", c.featureFlags[0], c.featureFlags[1])
        assertEquals(next, store.load())
    }

    @Test fun `enter unsupported reverts the home claim and persists nothing`() = runTest {
        val h = FakeHome(); val store = InMemoryKioskStateStore()
        val r = KioskApplier(FakeController(KioskResult.Unsupported), store, h, home) { false }
            .enter(KioskApplyPayload())
        assertEquals(KioskResult.Unsupported, r)
        assertNull(store.load())
        assertEquals("refused before any enable; HOME released anyway", listOf("claim:false"), h.log)
    }
    @Test fun `a failed entry on a device not in kiosk clears what it may have set (no allowlist left behind)`() =
        runTest {
            val c = FakeController(KioskResult.Failed("allowlist set, lock task refused"))
            val r = KioskApplier(c, InMemoryKioskStateStore(), FakeHome(), home) { false }
                .enter(KioskApplyPayload(allowedPackages = listOf("com.a")))
            assertTrue(r is KioskResult.Failed)
            assertTrue("the allowlist is cleared", c.exited)
        }
    @Test fun `a failed entry on a device in kiosk keeps it in kiosk with the kiosk it had`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val h = FakeHome(); val store = InMemoryKioskStateStore(); store.save(p)
        c.failFor = listOf("com.b")
        c.onClaim = { h.log += "claimed" }
        val r = KioskApplier(c, store, h, home) { true }
            .enter(KioskApplyPayload(mode = "single", pinPackage = "com.b", allowedPackages = listOf("com.b")))
        assertEquals(KioskResult.Failed("dpm"), r)
        assertEquals("the old kiosk is put back", listOf(listOf("com.b"), listOf("com.a")), c.enters)
        assertEquals(p, store.load())
        assertEquals("HOME enabled and claimed again, so a restart comes back to kiosk",
            listOf("claim:true", "claimed"), h.log)
    }
    @Test fun `entering kiosk blocks Safe Mode unless the configuration allows it`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a")
        val c = FakeController(KioskResult.Ok)
        KioskApplier(c, InMemoryKioskStateStore(), FakeHome(), home, setting(null)) { false }.enter(p)
        assertEquals("kiosk.enter from the console, configuration silent", listOf(true), c.safeMode)

        val allowed = FakeController(KioskResult.Ok)
        KioskApplier(allowed, InMemoryKioskStateStore(), FakeHome(), home, setting(true)) { false }.enter(p)
        assertEquals(listOf(false), allowed.safeMode)
    }
    @Test fun `staying in kiosk re-asserts the Safe Mode block`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a")
        val c = FakeController(KioskResult.Ok); val store = InMemoryKioskStateStore(); store.save(p)
        assertEquals(KioskResult.Ok, KioskApplier(c, store, FakeHome(), home, setting(null)) { true }.enter(p))
        assertNull("no re-entry", c.entered)
        assertEquals(listOf(true), c.safeMode)
    }
    @Test fun `a Safe Mode block that fails is reported`() = runTest {
        val c = FakeController(KioskResult.Ok); c.safeModeResult = KioskResult.Failed("dpm")
        val r = KioskApplier(c, InMemoryKioskStateStore(), FakeHome(), home, setting(null)) { false }
            .enter(KioskApplyPayload(mode = "single", pinPackage = "com.a"))
        assertEquals(KioskResult.Failed("dpm"), r)
    }
    @Test fun `leaving kiosk lifts the Safe Mode block unless the configuration blocks it`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a")
        val c = FakeController(KioskResult.Ok); val store = InMemoryKioskStateStore(); store.save(p)
        KioskApplier(c, store, FakeHome(), home, setting(null)) { true }.exit()
        assertEquals(listOf(false), c.safeMode)

        val blocked = FakeController(KioskResult.Ok); val store2 = InMemoryKioskStateStore(); store2.save(p)
        KioskApplier(blocked, store2, FakeHome(), home, setting(false)) { true }.exit()
        assertEquals("the configuration's own Block stays", listOf(true), blocked.safeMode)
    }
    @Test fun `a failed entry on a device in kiosk keeps Safe Mode blocked`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val store = InMemoryKioskStateStore(); store.save(p)
        c.failFor = listOf("com.b")
        KioskApplier(c, store, FakeHome(), home, setting(null)) { true }
            .enter(KioskApplyPayload(mode = "single", pinPackage = "com.b", allowedPackages = listOf("com.b")))
        assertEquals(listOf(true), c.safeMode)
    }
    @Test fun `a lift that fails is not reported, a block that fails is`() = runTest {
        val c = FakeController(KioskResult.Ok); c.safeModeResult = KioskResult.Failed("dpm")
        val store = InMemoryKioskStateStore()
        val a = KioskApplier(c, store, FakeHome(), home, setting(null)) { false }
        assertEquals("lifting failed: Safe Mode stays blocked, which is safe", KioskResult.Ok, a.syncSafeMode())
        store.save(KioskApplyPayload(mode = "single", pinPackage = "com.a"))
        assertEquals(KioskResult.Failed("dpm"), a.syncSafeMode())
    }
    @Test fun `syncSafeMode follows the saved kiosk and the configuration's setting`() = runTest {
        val c = FakeController(KioskResult.Ok); val store = InMemoryKioskStateStore()
        var policy: Boolean? = null
        val setting = object : SafeModeSetting { override fun current() = policy }
        val a = KioskApplier(c, store, FakeHome(), home, setting) { false }
        a.syncSafeMode()
        store.save(KioskApplyPayload(mode = "single", pinPackage = "com.a"))
        a.syncSafeMode()
        policy = true
        a.syncSafeMode()
        assertEquals(listOf(false, true, false), c.safeMode)
    }
    @Test fun `re-entering with the same payload while locked is a no-op`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val h = FakeHome(); val store = InMemoryKioskStateStore(); store.save(p)
        assertEquals(KioskResult.Ok, KioskApplier(c, store, h, home) { true }.enter(p))
        assertNull("no lock-task re-entry", c.entered)
        assertEquals("no launcher relaunch (no flicker), HOME only re-enabled", listOf("claim:true"), h.log)
    }
    @Test fun `same payload re-enters when lock task is not active, changed payload always re-enters`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val store = InMemoryKioskStateStore(); store.save(p)
        val notLocked = FakeController(KioskResult.Ok)
        KioskApplier(notLocked, store, FakeHome(), home) { false }.enter(p)
        assertEquals(listOf("com.a"), notLocked.entered)
        val changed = FakeController(KioskResult.Ok)
        val widened = p.copy(allowedPackages = listOf("com.a", "com.b"))
        KioskApplier(changed, store, FakeHome(), home) { true }.enter(widened)
        assertEquals(listOf("com.a", "com.b"), changed.entered)
    }
    @Test fun `lockVolume locks volume while in kiosk, absent releases it`() = runTest {
        val locked = KioskApplyPayload(
            mode = "single", pinPackage = "com.a", features = KioskFeaturesDto(lockVolume = true),
        )
        val c = FakeController(KioskResult.Ok); val store = InMemoryKioskStateStore()
        assertEquals(KioskResult.Ok, KioskApplier(c, store, FakeHome(), home) { false }.enter(locked))
        assertEquals(listOf(true), c.volume)

        // lockButtons alone never touches volume (DISALLOW_ADJUST_VOLUME mutes the device): released, not locked.
        val buttonsOnly = locked.copy(features = KioskFeaturesDto(lockButtons = true))
        KioskApplier(c, store, FakeHome(), home) { false }.enter(buttonsOnly)
        assertEquals(listOf(true, false), c.volume)
    }

    @Test fun `exit releases the volume lock`() = runTest {
        val c = FakeController(KioskResult.Ok); val store = InMemoryKioskStateStore()
        store.save(KioskApplyPayload(features = KioskFeaturesDto(lockVolume = true)))
        assertEquals(KioskResult.Ok, KioskApplier(c, store, FakeHome(), home) { false }.exit())
        assertEquals(listOf(false), c.volume)
    }

    @Test fun `a failed volume lock keeps a consistent kiosk state and is retried on the next apply`() = runTest {
        val p = KioskApplyPayload(
            mode = "single", pinPackage = "com.a", features = KioskFeaturesDto(lockVolume = true),
        )
        val c = FakeController(KioskResult.Ok, volumeResult = KioskResult.Failed("dpm"))
        val store = InMemoryKioskStateStore()
        assertEquals(KioskResult.Failed("dpm"), KioskApplier(c, store, FakeHome(), home) { false }.enter(p))
        assertEquals("the device IS in kiosk: state says so (no half-entered kiosk)", p, store.load())

        // Next apply of the same payload while locked: no re-entry, but the volume lock is re-asserted.
        c.entered = null; c.volumeResult = KioskResult.Ok
        val h = FakeHome()
        assertEquals(KioskResult.Ok, KioskApplier(c, store, h, home) { true }.enter(p))
        assertNull("no lock-task re-entry", c.entered)
        assertEquals("no launcher relaunch, HOME only re-enabled", listOf("claim:true"), h.log)
        assertEquals(listOf(true, true), c.volume)
    }

    @Test fun `on-device exit releases volume even when the controller cannot exit`() = runTest {
        // The admin-PIN exit must always get the user out: forced, it clears local state and the volume lock.
        val c = FakeController(KioskResult.Ok, exitResult = KioskResult.Failed("dpm")); val h = FakeHome()
        val store = InMemoryKioskStateStore()
        store.save(KioskApplyPayload(features = KioskFeaturesDto(lockVolume = true)))
        KioskApplier(c, store, h, home) { true }.exit(force = true)
        assertEquals(listOf(false), c.volume)
        assertNull(store.load())
        assertEquals(listOf("claim:false", "oem"), h.log)
    }

    @Test fun `an exit that keeps the agent as HOME still releases volume`() = runTest {
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        val store = InMemoryKioskStateStore()
        store.save(KioskApplyPayload(features = KioskFeaturesDto(lockVolume = true)))
        KioskApplier(c, store, h, home) { true }.exit(handBackHome = false, force = true)
        assertTrue(c.exited)
        assertEquals(listOf(false), c.volume)
        assertNull(store.load())
        assertTrue("the agent stays HOME", h.log.isEmpty())
    }

    @Test fun `a non-forced failed exit keeps the state and never releases the volume lock`() = runTest {
        val c = FakeController(KioskResult.Ok, exitResult = KioskResult.Failed("dpm"))
        val store = InMemoryKioskStateStore()
        store.save(KioskApplyPayload(features = KioskFeaturesDto(lockVolume = true)))
        assertEquals(KioskResult.Failed("dpm"), KioskApplier(c, store, FakeHome(), home) { true }.exit())
        // The kiosk is locked again as it is (review 4, N1), its volume lock re-asserted, never lifted.
        assertFalse(false in c.volume)
        assertNotNull(store.load())
    }

    @Test fun `agent start clears a stale volume lock unless the persisted kiosk asks for it`() = runTest {
        val c = FakeController(KioskResult.Ok); val store = InMemoryKioskStateStore()
        KioskApplier(c, store, FakeHome(), home) { false }.releaseStaleVolumeLock()
        assertEquals("not in kiosk -> released", listOf(false), c.volume)

        store.save(KioskApplyPayload(features = KioskFeaturesDto(lockButtons = true)))
        KioskApplier(c, store, FakeHome(), home) { true }.releaseStaleVolumeLock()
        assertEquals("kiosk without lockVolume -> released", listOf(false, false), c.volume)

        store.save(KioskApplyPayload(features = KioskFeaturesDto(lockVolume = true)))
        KioskApplier(c, store, FakeHome(), home) { true }.releaseStaleVolumeLock()
        assertEquals("kiosk with lockVolume -> left locked", listOf(false, false), c.volume)
    }

    @Test fun `stale volume release cannot wipe the lock a concurrent kiosk enter sets`() = runTest {
        val c = FakeController(KioskResult.Ok); val store = GatedFirstLoadStore()
        val a = KioskApplier(c, store, FakeHome(), home) { false }
        // Boot-time release reads "no kiosk" and is held there; a kiosk.enter asking for the volume lock arrives.
        launch { a.releaseStaleVolumeLock() }
        advanceUntilIdle()
        launch { a.enter(KioskApplyPayload(features = KioskFeaturesDto(lockVolume = true))) }
        advanceUntilIdle()
        store.gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("the enter's lock is applied last", true, c.volume.last())
        assertEquals(true, store.load()?.features?.lockVolume)
    }

    @Test fun `exit clears store and returns to oem home`() = runTest {
        val h = FakeHome(); val store = InMemoryKioskStateStore(); store.save(KioskApplyPayload())
        val a = KioskApplier(FakeController(KioskResult.Ok), store, h, home) { false }
        assertTrue(a.isPersisted())
        assertEquals(KioskResult.Ok, a.exit())
        assertFalse(a.isPersisted())
        assertEquals(listOf("claim:false", "oem"), h.log)
    }

    // --- An interrupted exit (F6): finished only for the same kiosk, and never against a kiosk-on configuration ---

    private val kioskA = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
    private val kioskB = KioskApplyPayload(mode = "single", pinPackage = "com.b", allowedPackages = listOf("com.b"))

    private fun applier(
        c: FakeController = FakeController(KioskResult.Ok),
        store: KioskStateStore,
        h: FakeHome = FakeHome(),
        j: ExitJournal,
        configuredOn: Boolean,
    ) = KioskApplier(c, store, h, home, journal = j, desiredKioskOn = { configuredOn }) { false }

    @Test fun `an exit journals the kiosk it exits and ends the entry when done`() = runTest {
        val j = object : ExitJournal by MemJournal() {
            val begun = mutableListOf<ExitJournal.Pending>()
            var ended = 0
            override fun begin(p: ExitJournal.Pending): Boolean { begun += p; return true }
            override fun end(): Boolean { ended++; return true }
        }
        val store = InMemoryKioskStateStore(); store.save(kioskA)
        applier(store = store, j = j, configuredOn = false).exit(force = true)
        assertEquals(listOf(ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskA))), j.begun)
        assertEquals(1, j.ended)
        assertNull(store.load())
    }

    @Test fun `a refused, unforced exit leaves nothing to resume`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        val refusing = FakeController(KioskResult.Ok, exitResult = KioskResult.Failed("dpm"))
        applier(refusing, store, j = j, configuredOn = false).exit()
        assertNull(j.saved)
        assertEquals(kioskA, store.load())
    }

    @Test fun `an exit cut off for the same kiosk, configuration kiosk-off, is finished at the next start`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        j.saved = ExitJournal.Pending(handBackHome = true, force = true, kiosk = ExitJournal.fingerprint(kioskA))
        val h = FakeHome()
        assertTrue(applier(store = store, h = h, j = j, configuredOn = false).resumeInterruptedExit())
        assertNull("kiosk state cleared", store.load())
        assertEquals(listOf("claim:false", "oem"), h.log)
        assertNull(j.saved)
    }

    @Test fun `a new kiosk entered before the next start drops the stale exit and stays locked`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        j.saved = ExitJournal.Pending(handBackHome = true, force = true, kiosk = ExitJournal.fingerprint(kioskA))
        val c = FakeController(KioskResult.Ok)
        val a = applier(c, store, j = j, configuredOn = false)
        a.enter(kioskB) // kiosk.enter, config.apply or the boot re-apply, before the launcher starts
        assertNull("an entry clears the journal", j.saved)
        assertFalse(a.resumeInterruptedExit())
        assertEquals(kioskB, store.load())
        assertFalse(c.exited)
    }

    @Test fun `a journal for another kiosk than the saved one is dropped, the saved kiosk locked again`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskB)
        j.saved = ExitJournal.Pending(handBackHome = true, force = true, kiosk = ExitJournal.fingerprint(kioskA))
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        assertFalse(applier(c, store, h, j, configuredOn = false).resumeInterruptedExit())
        assertEquals(kioskB, store.load())
        assertFalse(c.exited)
        assertFalse("claim:false" in h.log)
        assertEquals("re-asserted, not assumed", listOf(listOf("com.b")), c.enters)
        assertNull(j.saved)
    }

    @Test fun `with the configuration saying kiosk on, an interrupted exit rolls back to the kiosk`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        j.saved = ExitJournal.Pending(handBackHome = true, force = true, kiosk = ExitJournal.fingerprint(kioskA))
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        assertFalse(applier(c, store, h, j, configuredOn = true).resumeInterruptedExit())
        assertEquals("kiosk kept", kioskA, store.load())
        assertFalse(c.exited)
        assertEquals("re-locked to the same kiosk", listOf(listOf("com.a")), c.enters)
        assertFalse("claim:false" in h.log)
        assertNull(j.saved)
    }

    @Test fun `a corrupted or unknown journal entry is ignored and the kiosk stays`() = runTest {
        for (bad in listOf("", "not-a-fingerprint")) {
            val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
            j.saved = ExitJournal.Pending(handBackHome = true, force = true, kiosk = bad)
            val c = FakeController(KioskResult.Ok)
            assertFalse(applier(c, store, j = j, configuredOn = false).resumeInterruptedExit())
            assertEquals(kioskA, store.load())
            assertFalse(c.exited)
            assertEquals("the saved kiosk is locked again", listOf(listOf("com.a")), c.enters)
            assertNull(j.saved)
        }
    }

    @Test fun `a cut-off exit that already cleared the kiosk state finishes releasing HOME`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore() // state already cleared, HOME not yet
        j.saved = ExitJournal.Pending(handBackHome = true, force = true, kiosk = ExitJournal.fingerprint(kioskA))
        val h = FakeHome()
        assertTrue(applier(store = store, h = h, j = j, configuredOn = false).resumeInterruptedExit())
        assertEquals(listOf("claim:false", "oem"), h.log)
        assertNull(j.saved)
    }

    @Test fun `with the configuration saying kiosk on, a cut-off exit releases nothing`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore()
        j.saved = ExitJournal.Pending(handBackHome = true, force = true, kiosk = ExitJournal.fingerprint(kioskA))
        val h = FakeHome()
        assertFalse(applier(store = store, h = h, j = j, configuredOn = true).resumeInterruptedExit())
        assertTrue("HOME left to the re-apply of the kiosk-on configuration", h.log.isEmpty())
        assertNull(j.saved)
    }

    @Test fun `nothing pending, nothing done`() = runTest {
        val store = InMemoryKioskStateStore(); store.save(kioskA); val h = FakeHome()
        assertFalse(applier(store = store, h = h, j = MemJournal(), configuredOn = false).resumeInterruptedExit())
        assertEquals(kioskA, store.load())
        assertTrue(h.log.isEmpty())
    }

    @Test fun `the fingerprint tells kiosks apart and is stable`() {
        assertEquals(ExitJournal.fingerprint(kioskA), ExitJournal.fingerprint(kioskA.copy()))
        assertNotEquals(ExitJournal.fingerprint(kioskA), ExitJournal.fingerprint(kioskB))
        assertNotEquals(ExitJournal.fingerprint(kioskA), ExitJournal.fingerprint(null))
    }

    // --- Review 3 (R4, R5) ---

    /** R5: process death after kiosk.exit() dropped the allowlist, before the state was cleared; entry unreadable. */
    @Test fun `an unreadable entry over a half-exited kiosk re-asserts the saved kiosk`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        j.saved = ExitJournal.Pending(handBackHome = true, force = true, kiosk = "")
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        assertFalse(applier(c, store, h, j, configuredOn = false).resumeInterruptedExit())
        assertEquals(listOf(listOf("com.a")), c.enters)
        assertEquals("shown again; HOME follows the lock", listOf("launcher"), h.log)
        assertEquals(kioskA, store.load())
        assertNull(j.saved)
    }

    /** R4: kiosk.enter of the kiosk already showing (the short-circuit) still clears a cut-off exit. */
    @Test fun `re-entering the same kiosk, already locked, clears a cut-off exit`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        j.saved = ExitJournal.Pending(handBackHome = true, force = true, kiosk = ExitJournal.fingerprint(kioskA))
        val c = FakeController(KioskResult.Ok)
        val a = KioskApplier(c, store, FakeHome(), home, journal = j, desiredKioskOn = { false }) { true }
        a.enter(kioskA)
        assertNull(j.saved)
        assertFalse(a.resumeInterruptedExit())
        assertEquals(kioskA, store.load())
        assertFalse(c.exited)
    }

    // --- Review 3 (S2, N1): off the main thread, nothing read or written when nothing is pending ---

    /** S2: nothing pending, so the start doesn't read the configuration at all. */
    @Test fun `with nothing pending the configuration isn't read`() = runTest {
        var reads = 0
        val store = InMemoryKioskStateStore(); store.save(kioskA)
        val a = KioskApplier(FakeController(KioskResult.Ok), store, FakeHome(), home, journal = MemJournal(),
            desiredKioskOn = { reads++; true }) { false }
        assertFalse(a.resumeInterruptedExit())
        assertEquals(0, reads)
    }

    /** N1: an entry writes the journal only to clear an entry that is there. */
    @Test fun `entering with nothing pending doesn't write the journal`() = runTest {
        var ends = 0
        val j = object : ExitJournal by MemJournal() { override fun end(): Boolean { ends++; return true } }
        applier(store = InMemoryKioskStateStore(), j = j, configuredOn = false).enter(kioskA)
        assertEquals(0, ends)
    }

    /** S2: the resume (journal and configuration reads, commits) runs on the injected I/O dispatcher. */
    @Test fun `a start's resume runs on the I-O dispatcher`() = runTest {
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "journal-io") }
        val io = pool.asCoroutineDispatcher()
        var readOn: String? = null
        val j = object : ExitJournal by MemJournal() {
            override fun pending(): ExitJournal.Pending? { readOn = Thread.currentThread().name; return null }
        }
        try {
            KioskApplier(FakeController(KioskResult.Ok), InMemoryKioskStateStore(), FakeHome(), home, journal = j,
                io = io) { false }.resumeInterruptedExit()
        } finally {
            pool.shutdown()
        }
        assertEquals("journal-io", readOn)
    }

    // --- Review 3 (S3): one try per entry, failures settle in kiosk ---

    private class ThrowingExit : KioskController by FakeController(KioskResult.Ok) {
        var exits = 0
        override fun exit(): KioskResult { exits++; error("dpm") }
    }

    @Test fun `an entry a start already tried is settled in kiosk, not tried again`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        j.saved = ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskA), attempts = 1)
        val c = FakeController(KioskResult.Ok)
        assertFalse(applier(c, store, j = j, configuredOn = false).resumeInterruptedExit())
        assertFalse(c.exited)
        assertEquals(listOf(listOf("com.a")), c.enters)
        assertEquals(kioskA, store.load())
        assertNull(j.saved)
    }

    @Test fun `a step that throws while running marks the entry, which settles in kiosk`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        val throwing = ThrowingExit()
        val a = KioskApplier(throwing, store, FakeHome(), home, journal = j, desiredKioskOn = { false }) { false }
        assertTrue(runCatching { a.exit(force = true) }.isFailure)
        assertTrue("entry kept, marked", j.saved?.failed == true)
        val c = FakeController(KioskResult.Ok)
        assertFalse(applier(c, store, j = j, configuredOn = false).resumeInterruptedExit())
        assertFalse(c.exited)
        assertEquals(listOf(listOf("com.a")), c.enters)
        assertNull(j.saved)
    }

    @Test fun `a start counts its attempt before the first step`() = runTest {
        val begun = mutableListOf<ExitJournal.Pending>()
        val j = object : ExitJournal {
            var saved: ExitJournal.Pending? = ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskA))
            override fun pending() = saved
            override fun begin(p: ExitJournal.Pending): Boolean { begun += p; saved = p; return true }
            override fun end(): Boolean { saved = null; return true }
        }
        val store = InMemoryKioskStateStore(); store.save(kioskA)
        assertTrue(applier(store = store, j = j, configuredOn = false).resumeInterruptedExit())
        assertEquals(1, begun.first().attempts)
    }

    @Test fun `an entry records the boot it was written in`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        val begun = mutableListOf<ExitJournal.Pending>()
        val recording = object : ExitJournal by j {
            override fun begin(p: ExitJournal.Pending): Boolean { begun += p; return true }
        }
        KioskApplier(FakeController(KioskResult.Ok), store, FakeHome(), home, journal = recording, bootId = { 7L }) {
            false
        }.exit(force = true)
        assertEquals(7L, begun.single().boot)
    }

    // --- Review 4 (N1-N3): an unsettled exit ends in kiosk or with HOME released; a failed relock is retried ---

    @Test fun `an unforced exit refused partway locks the saved kiosk again`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        val partial = FakeController(KioskResult.Ok, exitResult = KioskResult.Failed("features"))
        val r = applier(partial, store, j = j, configuredOn = false).exit()
        assertEquals(KioskResult.Failed("features"), r)
        assertEquals("relocked to the saved kiosk", listOf(listOf("com.a")), partial.enters)
        assertEquals(kioskA, store.load())
        assertNull(j.saved)
    }

    @Test fun `dropping an entry with no kiosk saved releases HOME`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore()
        j.saved = ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskA), failed = true)
        val h = FakeHome()
        assertFalse(applier(store = store, h = h, j = j, configuredOn = false).resumeInterruptedExit())
        assertEquals(listOf("claim:false"), h.log)
        assertNull(j.saved)
    }

    @Test fun `a relock that fails keeps an entry, so the next start tries again`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        j.saved = ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskA), attempts = 1)
        val c = FakeController(KioskResult.Ok).apply { failFor = listOf("com.a") }
        assertFalse(applier(c, store, j = j, configuredOn = false).resumeInterruptedExit())
        assertEquals(true, j.saved?.failed)
        assertEquals(ExitJournal.fingerprint(kioskA), j.saved?.kiosk)
    }

    // --- #374: DpmWrites.statusBarDisabled hardening & anti-lockout invariant ---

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
}
