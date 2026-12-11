package com.mdmesh.core.kiosk

import android.content.ComponentName
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.KioskStateStore
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.proto.KioskThemeDto
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PR #192 final review: the exit journal is cleared only once a kiosk is locked and is durable (M1, N2), an exit is
 * bound to the kiosk it was asked for (S5), and leaving the kiosk is handed on (S4).
 */
class KioskApplierCrashSafetyTest {
    private val home = ComponentName("com.mdmesh.agent", "com.mdmesh.agent.KioskHomeAlias")
    private val kioskA = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
    private val kioskB = KioskApplyPayload(mode = "single", pinPackage = "com.b", allowedPackages = listOf("com.b"))

    private fun applier(
        c: FakeController = FakeController(KioskResult.Ok),
        store: KioskStateStore,
        h: FakeHome = FakeHome(),
        j: ExitJournal,
        configuredOn: Boolean,
    ) = KioskApplier(c, store, h, home, journal = j, desiredKioskOn = { configuredOn }) { false }

    /** The process is killed here: nothing after it runs, not even a `finally`, so the test reads the disk at once. */
    private class ProcessDeath : RuntimeException("process death")

    /**
     * Runs [steps] in a process that dies at [ProcessDeath]: returns the journal entry as it is on disk at that
     * instant (what the next process reads), not after the dying process's `finally` blocks.
     */
    private suspend fun journalAtDeath(j: MemJournal, arm: (() -> Unit) -> Unit, steps: suspend () -> Unit):
        ExitJournal.Pending? {
        var onDisk: ExitJournal.Pending? = null
        var died = false
        arm { onDisk = j.saved; died = true; throw ProcessDeath() }
        runCatching { steps() }
        assertTrue("the process died where the test put it", died)
        return onDisk
    }

    /** The next process: a fresh applier on what is on disk; it must lock [saved] with its allowlist and HOME. */
    private suspend fun assertNextStartRelocks(
        onDisk: ExitJournal.Pending?,
        store: KioskStateStore,
        saved: KioskApplyPayload,
        configuredOn: Boolean,
    ) {
        assertNotNull("an entry is left for the next start to settle", onDisk)
        val j = MemJournal().apply { this.saved = onDisk }
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        var locked = false
        val a = KioskApplier(c, store, h, home, journal = j, desiredKioskOn = { configuredOn }) { locked }
        assertFalse("never finished as an exit", a.resumeInterruptedExit())
        assertFalse(c.exited)
        assertEquals("allowlist restored", listOf(saved.allowedPackages), c.enters)
        locked = true
        a.homeOnceLocked() // the run its lock queues
        assertEquals("shown, then HOME enabled once locked", listOf("launcher", "claim:true"), h.log)
        assertEquals("and claimed", 1, c.claims.size)
        assertEquals(saved, store.load())
        assertNull("settled", j.saved)
    }

    /** M1: an exit refused partway relocks; a death before the relock locked must not leave the journal empty. */
    @Test fun `a death between a refused exit's relock steps is relocked at the next start`() = runTest {
        for (configuredOn in listOf(false, true)) {
            val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
            val partial = FakeController(KioskResult.Ok, exitResult = KioskResult.Failed("features"))
            val a = applier(partial, store, j = j, configuredOn = configuredOn)
            val onDisk = journalAtDeath(j, { die -> partial.beforeEnter = { die() } }) { a.exit() }
            assertNextStartRelocks(onDisk, store, kioskA, configuredOn)
        }
    }

    /** M1: the same for a relock a start does (ROLL_BACK and DISCARD): killed again before it locked. */
    @Test fun `a death during a start's relock is relocked at the start after`() = runTest {
        val entries = listOf(
            ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskA)) to true, // ROLL_BACK: kiosk-on
            ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskA), attempts = 1) to false, // ROLL_BACK: tried
            ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskB)) to false, // DISCARD: another kiosk
            ExitJournal.Pending(true, true, "") to false, // DISCARD: unreadable
        )
        for ((entry, configuredOn) in entries) {
            val j = MemJournal().apply { saved = entry }
            val store = InMemoryKioskStateStore(); store.save(kioskA)
            val c = FakeController(KioskResult.Ok)
            val a = applier(c, store, j = j, configuredOn = configuredOn)
            val onDisk = journalAtDeath(j, { die -> c.beforeEnter = { die() } }) { a.resumeInterruptedExit() }
            assertNextStartRelocks(onDisk, store, kioskA, configuredOn)
        }
    }

    /**
     * M1: a new kiosk entered over a cut-off exit of the old one (kiosk.enter before the launcher's resume). A death
     * before the new kiosk is saved leaves the old kiosk saved and its entry: the next start must lock that kiosk
     * again, never finish the old exit (the device was being put in a kiosk, not taken out).
     */
    @Test fun `a death while entering a new kiosk over a cut-off exit never finishes that exit`() = runTest {
        for (dieAt in listOf("lock", "net", "save")) {
            val j = MemJournal(); j.saved = ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskA))
            val inMemory = InMemoryKioskStateStore(); inMemory.save(kioskA)
            var beforeSave: () -> Unit = {}
            val store = object : KioskStateStore by inMemory {
                override suspend fun save(payload: KioskApplyPayload?) { beforeSave(); inMemory.save(payload) }
            }
            val c = FakeController(KioskResult.Ok)
            var net: () -> Unit = {}
            val a = KioskApplier(
                c, store, FakeHome(), home, journal = j, desiredKioskOn = { false }, queueNet = { net() },
            ) { false }
            val onDisk = journalAtDeath(j, { die ->
                when (dieAt) {
                    "lock" -> c.beforeEnter = { die() }
                    "net" -> net = { die() }
                    else -> beforeSave = { die() }
                }
            }) { a.enter(kioskB) }
            assertNextStartRelocks(onDisk, inMemory, kioskA, configuredOn = false)
        }
    }

    /** M1: the clear itself still happens once the kiosk is locked: a completed relock leaves nothing pending. */
    @Test fun `the journal is cleared only after the kiosk is locked`() = runTest {
        val j = MemJournal(); j.saved = ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskA))
        val store = InMemoryKioskStateStore(); store.save(kioskA)
        val c = FakeController(KioskResult.Ok)
        val entryWhenLocking = mutableListOf<ExitJournal.Pending?>()
        c.beforeEnter = { entryWhenLocking += j.saved }
        applier(c, store, j = j, configuredOn = true).resumeInterruptedExit()
        assertNotNull("entry still on disk while the allowlist is restored", entryWhenLocking.single())
        assertNull(j.saved)
    }

    /** N2: an exit whose entry can't be written durably doesn't start (as PinAttemptStore refuses). */
    @Test fun `an exit whose journal entry can't be committed refuses without a step`() = runTest {
        for (force in listOf(false, true)) {
            val j = object : ExitJournal by MemJournal() { override fun begin(p: ExitJournal.Pending) = false }
            val store = InMemoryKioskStateStore(); store.save(kioskA)
            val c = FakeController(KioskResult.Ok); val h = FakeHome()
            val r = KioskApplier(c, store, h, home, journal = j, desiredKioskOn = { false }) { true }
                .exit(force = force)
            assertTrue(r is KioskResult.Failed)
            assertFalse("no exit step ran", c.exited)
            assertEquals(kioskA, store.load())
            assertTrue(h.log.isEmpty())
        }
    }

    /** N2: a new kiosk isn't entered over an entry that can't be marked superseded (it could be finished later). */
    @Test fun `a new kiosk over a cut-off exit whose entry can't be rewritten is refused`() = runTest {
        val mem = MemJournal(); mem.saved = ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskA))
        val j = object : ExitJournal by mem { override fun begin(p: ExitJournal.Pending) = false }
        val store = InMemoryKioskStateStore(); store.save(kioskA)
        val c = FakeController(KioskResult.Ok)
        val r = applier(c, store, j = j, configuredOn = false).enter(kioskB)
        assertTrue(r is KioskResult.Failed)
        assertTrue("nothing locked", c.enters.isEmpty())
        assertEquals(kioskA, store.load())
    }

    // --- PR #192 final review (S5): an exit is bound to the kiosk it was asked for ---

    /** S5: a PIN exit verified against kiosk A, queued behind kiosk.enter of B, must not take the device out of B. */
    @Test fun `an exit for a kiosk replaced while it waited for the lock is refused`() = runTest {
        val store = GatedFirstLoadStore(); store.save(kioskA)
        val c = FakeController(KioskResult.Ok); val h = FakeHome(); val j = MemJournal()
        val a = KioskApplier(c, store, h, home, journal = j, desiredKioskOn = { false }) { true }
        launch { a.enter(kioskB) } // holds the lock, parked on its first read
        advanceUntilIdle()
        var exited: KioskResult? = null
        launch { exited = a.exit(handBackHome = true, force = true, expected = kioskA) }
        advanceUntilIdle()
        store.gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(KioskResult.Failed(KioskApplier.EXIT_SUPERSEDED), exited)
        assertFalse("no exit step ran", c.exited)
        assertEquals(kioskB, store.load())
        assertFalse("HOME kept", "claim:false" in h.log)
        assertNull("nothing journalled", j.saved)
    }

    /** S5: a new look for the same kiosk (colours, image) is the same kiosk: its PIN exit still goes ahead. */
    @Test fun `an exit for a kiosk only restyled meanwhile goes ahead`() = runTest {
        val store = InMemoryKioskStateStore()
        store.save(kioskA.copy(theme = KioskThemeDto(backgroundColor = "#112233")))
        val c = FakeController(KioskResult.Ok)
        val r = KioskApplier(c, store, FakeHome(), home) { true }.exit(force = true, expected = kioskA)
        assertEquals(KioskResult.Ok, r)
        assertTrue(c.exited)
        assertNull(store.load())
    }

    /** S4: leaving the kiosk stops its image's prefetch; a refused exit (still in kiosk) doesn't. */
    @Test fun `an exit hands on that the kiosk is gone, a refused one does not`() = runTest {
        var exits = 0
        val store = InMemoryKioskStateStore(); store.save(kioskA)
        val refusing = FakeController(KioskResult.Ok, exitResult = KioskResult.Failed("dpm"))
        KioskApplier(refusing, store, FakeHome(), home, onExited = { exits++ }) { true }.exit()
        assertEquals(0, exits)
        KioskApplier(FakeController(KioskResult.Ok), store, FakeHome(), home, onExited = { exits++ }) { true }
            .exit(force = true)
        assertEquals(1, exits)
    }

    // --- PR #192 re-review (S1', N1', N3') ---

    /** S1': an exit whose journal entry can't be written changes nothing, not even the caller's first step. */
    @Test fun `an exit whose entry can't be written never runs its first step`() = runTest {
        val j = object : ExitJournal by MemJournal() { override fun begin(p: ExitJournal.Pending) = false }
        val store = InMemoryKioskStateStore(); store.save(kioskA)
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        var leftLockTask = false
        val r = KioskApplier(c, store, h, home, journal = j) { true }
            .exit(handBackHome = true, force = true, expected = kioskA) { leftLockTask = true }
        assertTrue(r is KioskResult.Failed)
        assertFalse("lock task not left, no exit recorded", leftLockTask)
        assertFalse(c.exited)
        assertEquals(kioskA, store.load())
        assertFalse("claim:false" in h.log)
    }

    /** S1': the caller's first step runs once the entry is committed, before the exit's own first step. */
    @Test fun `an exit runs its first step after the entry is committed`() = runTest {
        val mem = MemJournal(); val order = mutableListOf<String>()
        val j = object : ExitJournal by mem {
            override fun begin(p: ExitJournal.Pending): Boolean { order += "journal"; return mem.begin(p) }
        }
        val store = InMemoryKioskStateStore(); store.save(kioskA)
        val c = object : com.mdmesh.kiosk.KioskController by FakeController(KioskResult.Ok) {
            override fun exit(): KioskResult { order += "dpm"; return KioskResult.Ok }
        }
        KioskApplier(c, store, FakeHome(), home, journal = j) { true }
            .exit(force = true, expected = kioskA) { order += "before" }
        assertEquals(listOf("journal", "before", "dpm"), order)
    }

    /** N1': the same kiosk re-sent over a failed relock locks it again before clearing the marker, without relaunch. */
    @Test fun `re-entering the kiosk a relock failed for locks it again before clearing the entry`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        j.saved = ExitJournal.Pending(true, false, ExitJournal.fingerprint(kioskA), failed = true)
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        c.onClaim = { h.log += "claimed" }
        assertEquals(KioskResult.Ok, KioskApplier(c, store, h, home, journal = j) { true }.enter(kioskA))
        assertEquals("allowlist and HOME re-asserted", listOf(listOf("com.a")), c.enters)
        assertEquals("the settle enables HOME, then claims it", listOf("claim:true", "claimed"), h.log)
        assertFalse("not relaunched", "launcher" in h.log)
        assertNull(j.saved)
    }

    /** N1': if that lock fails, the entry stays (failed), so the next start relocks. */
    @Test fun `re-entering the kiosk a relock failed for keeps the entry when the lock fails again`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        j.saved = ExitJournal.Pending(true, false, ExitJournal.fingerprint(kioskA), failed = true)
        val c = FakeController(KioskResult.Ok).apply { failFor = listOf("com.a") }
        val r = KioskApplier(c, store, FakeHome(), home, journal = j) { true }.enter(kioskA)
        assertTrue(r is KioskResult.Failed)
        assertEquals(true, j.saved?.failed)
        assertEquals(kioskA, store.load())
    }

    /** N1': a cut-off (unmarked) exit under the same kiosk is marked before that lock, so a death there relocks. */
    @Test fun `re-entering the same kiosk marks a cut-off exit before locking`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        j.saved = ExitJournal.Pending(true, true, ExitJournal.fingerprint(kioskA))
        var atLock: ExitJournal.Pending? = null
        val c = FakeController(KioskResult.Ok).apply { beforeEnter = { atLock = j.saved } }
        KioskApplier(c, store, FakeHome(), home, journal = j) { true }.enter(kioskA)
        assertEquals(true, atLock?.failed)
        assertNull(j.saved)
    }

    /** N3': a throwing hand-on (the prefetch queue) never skips the volume lock or the Safe Mode block. */
    @Test fun `a throwing onEntered still locks volume and blocks Safe Mode`() = runTest {
        val c = FakeController(KioskResult.Ok)
        val k = kioskA.copy(features = kioskA.features.copy(lockVolume = true))
        val a = KioskApplier(c, InMemoryKioskStateStore(), FakeHome(), home, onEntered = { error("workmanager") }) {
            false
        }
        assertEquals(KioskResult.Ok, a.enter(k))
        assertEquals(listOf(true), c.volume)
        assertEquals(listOf(true), c.safeMode)
    }

    /** N3': a throwing onExited never skips the Safe Mode lift, the HOME release or the journal clear. */
    @Test fun `a throwing onExited still finishes the exit`() = runTest {
        val j = MemJournal(); val store = InMemoryKioskStateStore(); store.save(kioskA)
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        val r = KioskApplier(c, store, h, home, journal = j, onExited = { error("workmanager") }) { true }
            .exit(force = true)
        assertEquals(KioskResult.Ok, r)
        assertEquals(listOf(false), c.safeMode)
        assertEquals(listOf("claim:false", "oem"), h.log)
        assertNull(j.saved)
    }

    /**
     * Spike (2026-12): saved only after the launcher was shown, a death there left no kiosk saved, so the restarted
     * launcher drew none and stopped the lock (13 s and 22 s unlocked). Saved first, it draws the kiosk and keeps it.
     */
    @Test fun `a death after the launcher is shown leaves the kiosk saved, so the restarted launcher keeps it`() =
        runTest {
            val store = InMemoryKioskStateStore()
            val h = FakeHome().apply { onLauncher = { throw ProcessDeath() } }
            val a = applier(store = store, h = h, j = MemJournal(), configuredOn = true)
            assertTrue(runCatching { a.enter(kioskA) }.exceptionOrNull() is ProcessDeath)
            val after = FakeHome()
            val next = KioskApplier(FakeController(KioskResult.Ok), store, after, home, journal = MemJournal()) { true }
            assertEquals("drawn by the restarted launcher", kioskA, next.shown().first())
            next.homeOnceLocked() // the run its lock queues
            assertEquals("and HOME claimed once locked", listOf("claim:true"), after.log)
        }

    /** #344 review R1: a lock-change run while a cut-off remote exit is pending leaves the exit to its resume. */
    @Test fun `a cut-off exit and the run its relock queues still finish the exit`() = runTest {
        val j = MemJournal().apply { saved = ExitJournal.Pending(true, false, ExitJournal.fingerprint(kioskA)) }
        val store = InMemoryKioskStateStore(); store.save(kioskA)
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        val a = KioskApplier(c, store, h, home, journal = j, desiredKioskOn = { false }) { true }
        a.homeOnceLocked() // the restarted launcher locked (its allowlist was still set) before the resume ran
        assertNotNull("the entry survives the run", j.saved)
        assertTrue(a.resumeInterruptedExit())
        assertTrue(c.exited)
        assertNull(store.load())
        assertTrue("no claim", c.claims.isEmpty())
    }
}
