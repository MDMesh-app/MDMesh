package com.mdmesh.core.kiosk

import android.content.ComponentName
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.KioskStateStore
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.proto.KioskBackgroundImageDto
import com.mdmesh.proto.KioskThemeDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The kiosk HOME (#344): claimed only once the kiosk is locked, and what the launcher draws meanwhile. */
class KioskApplierHomeTest {
    /** What a launcher started now draws. */
    private fun KioskApplier.drawn() = runBlocking { shown().first() }

    private val home = ComponentName("com.mdmesh.agent", "com.mdmesh.agent.KioskHomeAlias")

    /** A configured kiosk waiting for the setup wizard. */
    private val waits = object : UserSetup {
        override fun kioskWaits() = true
        override fun endWait() = Unit
    }

    // #344: each HOME enable and claim announces a HOME change, and an app may show its own UI on it while unlocked.
    // A fixed wait for the lock (#417) ran out under load. A death after the launcher was shown, with nothing saved
    // yet, left a restarted launcher that found no kiosk and stopped the lock.
    @Test fun `HOME is claimed only by a run after the lock, and the kiosk is saved before the launcher shows`() =
        runTest {
            val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
            val c = FakeController(KioskResult.Ok); val h = FakeHome(); val store = InMemoryKioskStateStore()
            var locked = false
            val order = mutableListOf<String>()
            val a = KioskApplier(c, store, h, home, queueNet = { order += "net, saved ${store.load()}" }) { locked }
            c.beforeEnter = { order += "allowlist" }
            h.onLauncher = {
                order += "launcher, saved ${runBlocking { store.load() }?.pinPackage}"
                assertEquals("the launcher draws the entry", p, a.drawn())
            }
            assertEquals(KioskResult.Ok, a.enter(p))
            assertEquals(listOf("allowlist", "net, saved null", "launcher, saved com.a"), order)
            a.homeOnceLocked()
            assertEquals("nothing announced before the lock", listOf("launcher"), h.log)
            assertTrue(c.claims.isEmpty())
            locked = true
            a.homeOnceLocked() // the run the lock queued
            assertEquals(listOf("launcher", "claim:true"), h.log)
            assertEquals(1, c.claims.size)
        }

    // The run the lock queues and the net both run when the lock-change run starts late.
    @Test fun `a run, net or re-apply that finds HOME ours makes no call`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        val a = KioskApplier(c, InMemoryKioskStateStore(p), h, home) { true }
        a.homeOnceLocked()
        h.owns = true
        a.homeOnceLocked()
        assertFalse(a.homeNet(usable = true, failClosed = true))
        assertEquals(KioskResult.Ok, a.enter(p))
        assertEquals("only the first run", listOf("claim:true"), h.log)
        assertEquals(1, c.claims.size)
    }

    @Test fun `a run claims nothing with no kiosk saved, during the setup wait, or with an exit pending`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        // No kiosk saved: a launcher restarted with none stops the lock, and the run doesn't fight it.
        KioskApplier(c, InMemoryKioskStateStore(), h, home) { true }.homeOnceLocked()
        KioskApplier(c, InMemoryKioskStateStore(p), h, home, userSetup = waits) { true }.homeOnceLocked()
        val j = MemJournal().apply { saved = ExitJournal.Pending(true, false, ExitJournal.fingerprint(p)) }
        KioskApplier(c, InMemoryKioskStateStore(p), h, home, journal = j) { true }.homeOnceLocked()
        assertTrue(h.log.isEmpty())
        assertTrue(c.claims.isEmpty())
        assertNotNull("left for the exit's resume", j.saved)
    }

    // A lock that is only slow mustn't get HOME announced unlocked: the first usable run shows the kiosk again.
    @Test fun `the net shows the kiosk again at a usable run, and claims HOME unlocked only at the next`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        val none = KioskApplier(c, InMemoryKioskStateStore(), h, home) { false }
        assertFalse("no kiosk", none.homeNet(usable = true, failClosed = true))
        val held = KioskApplier(c, InMemoryKioskStateStore(p), h, home, userSetup = waits) { false }
        assertFalse(held.homeNet(usable = true, failClosed = true))
        assertEquals("#295: released over the setup wizard", listOf("claim:false"), h.log)
        h.log.clear()
        val a = KioskApplier(c, InMemoryKioskStateStore(p), h, home) { false }
        assertTrue("screen off: looks again later", a.homeNet(usable = false, failClosed = false))
        assertTrue(h.log.isEmpty())
        assertTrue("usable once: shown again", a.homeNet(usable = true, failClosed = false))
        assertEquals(listOf("launcher"), h.log)
        assertTrue(c.claims.isEmpty())
        assertFalse(a.homeNet(usable = true, failClosed = true))
        assertEquals(listOf("launcher", "launcher", "claim:true"), h.log)
        assertEquals(1, c.claims.size)
    }

    // Drawn before Android allows its apps, a single-app kiosk's app is refused its start, and stays closed.
    @Test fun `a kiosk is drawn only while its allowlist is set, also when its entry fails`() = runTest {
        fun kiosk(app: String) = KioskApplyPayload(mode = "single", pinPackage = app, allowedPackages = listOf(app))
        val c = FakeController(KioskResult.Ok)
        val a = KioskApplier(c, InMemoryKioskStateStore(kiosk("com.a")), FakeHome(), home) { true }
        val drawn = mutableListOf<String>()
        c.beforeEnter = { apps -> drawn += "allowlist $apps, drawn ${a.drawn()?.pinPackage}" }
        assertEquals(KioskResult.Ok, a.enter(kiosk("com.b")))
        c.failFor = listOf("com.c")
        assertEquals(KioskResult.Failed("dpm"), a.enter(kiosk("com.c")))
        val expected = listOf(
            "allowlist [com.b], drawn com.a", "allowlist [com.c], drawn com.b", "allowlist [com.b], drawn com.b",
        )
        assertEquals(expected, drawn)
        assertEquals("the kiosk before, once its allowlist is back", "com.b", a.drawn()?.pinPackage)
    }

    /** A store whose collectors hear a save late, as DataStore's do: only when told ([hear]). */
    private class LateStore(private val saved: InMemoryKioskStateStore) : KioskStateStore by saved {
        private val heard = MutableStateFlow<KioskApplyPayload?>(null)
        override fun flow(): Flow<KioskApplyPayload?> = heard
        fun hear(k: KioskApplyPayload?) { heard.value = k }
        suspend fun hear() = hear(saved.load())
    }

    // #417 review: drawn as the store last heard, a running launcher applied the kiosk before (or none, ending the
    // lock) again after an entry; matched against what it heard, a late save of an earlier kiosk was drawn again.
    @Test fun `a running launcher draws each kiosk as written, never what its store heard late`() = runTest {
        fun kiosk(app: String) = KioskApplyPayload(mode = "single", pinPackage = app, allowedPackages = listOf(app))
        val (a1, b, a2) = listOf(kiosk("com.a"), kiosk("com.b"), kiosk("com.a"))
        for (before in listOf(null, kiosk("com.o"))) {
            val store = LateStore(InMemoryKioskStateStore(before)).apply { hear() }
            val a = KioskApplier(FakeController(KioskResult.Ok), store, FakeHome(), home) { true }
            val drawn = java.util.Collections.synchronizedList(mutableListOf<KioskApplyPayload?>())
            val launcher = launch(UnconfinedTestDispatcher(testScheduler)) { a.shown().collect { drawn += it } }
            assertEquals(KioskResult.Ok, a.enter(a1))
            assertEquals("from $before, its save not heard yet", a1, drawn.last())
            assertEquals(KioskResult.Ok, a.enter(b))
            assertEquals(KioskResult.Ok, a.enter(a2))
            store.hear(a1); store.hear(b) // heard late, in order: the first A, then B, after A was entered again
            assertEquals(KioskResult.Ok, a.exit(force = true))
            store.hear(a2)
            runCurrent()
            val changes = drawn.filterIndexed { i, k -> i == 0 || k != drawn[i - 1] }
            assertEquals("from $before", listOf(before, a1, b, a2, null), changes)
            launcher.cancel()
        }
    }

    @Test fun `an entry cut off or refused its net draws the kiosk before it, not what its store heard`() = runTest {
        fun kiosk(app: String) = KioskApplyPayload(mode = "single", pinPackage = app, allowedPackages = listOf(app))
        val (old, kA, kB) = listOf(kiosk("com.o"), kiosk("com.a"), kiosk("com.b"))
        val store = LateStore(InMemoryKioskStateStore(old)).apply { hear() }
        val c = FakeController(KioskResult.Ok)
        var net: () -> Unit = {}
        val a = KioskApplier(c, store, FakeHome(), home, queueNet = { net() }) { true }
        val drawn = java.util.Collections.synchronizedList(mutableListOf<KioskApplyPayload?>())
        val launcher = launch(UnconfinedTestDispatcher(testScheduler)) { a.shown().collect { drawn += it } }
        assertEquals(KioskResult.Ok, a.enter(kA)) // saved, not heard yet
        net = { throw CancellationException("cut off") }
        assertEquals("cut off", runCatching { a.enter(kB) }.exceptionOrNull()?.message)
        runCurrent()
        // A net that can't be queued fails the entry: the kiosk before is put back, its allowlist too.
        net = { error("WorkManager's database refused the write") }
        assertTrue(a.enter(kB) is KioskResult.Failed)
        runCurrent()
        assertEquals("com.a's allowlist back", listOf("com.a", "com.mdmesh.agent"), c.allowlist)
        assertEquals(kA, store.load())
        val changes = drawn.filterIndexed { i, k -> i == 0 || k != drawn[i - 1] }
        assertEquals(listOf(old, kA, kB, kA, kB, kA), changes)
        launcher.cancel()
    }

    @Test fun `a kiosk left unlocked is shown again even when its net can't be queued`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val h = FakeHome()
        val a = KioskApplier(
            FakeController(KioskResult.Ok), InMemoryKioskStateStore(p), h, home,
            queueNet = { error("WorkManager's database refused the write") },
        ) { false }
        assertTrue(a.returnToKiosk())
        assertEquals(listOf("cleared:com.a", "launcher"), h.log)
    }

    // #417 review: a payload's equality leaves out its image's URL, so a write equal to the last wasn't published.
    @Test fun `the kiosk drawn gets its image's new URL`() = runTest {
        fun at(url: String) = KioskApplyPayload(
            mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"),
            theme = KioskThemeDto(backgroundImage = KioskBackgroundImageDto(url, "a".repeat(64))),
        )
        var locked = false
        val a = KioskApplier(FakeController(KioskResult.Ok), InMemoryKioskStateStore(), FakeHome(), home) { locked }
        assertEquals(KioskResult.Ok, a.enter(at("https://old.example/1.png")))
        locked = true
        assertEquals(KioskResult.Ok, a.enter(at("https://new.example/1.png")))
        assertEquals("https://new.example/1.png", a.drawn()?.theme?.backgroundImage?.url)
    }

    /** Saves, then is cut off once while waiting for the save to be acknowledged, when [cut] is set. */
    private class CutAfterSave(private val saved: InMemoryKioskStateStore) : KioskStateStore by saved {
        var cut = false
        override suspend fun save(payload: KioskApplyPayload?) {
            saved.save(payload)
            if (cut) { cut = false; error("cut off") }
        }
    }

    // #417 review: the cut-off entry put back the kiosk before it, though its save had landed; the same kiosk applied
    // again is kept, so it was never drawn.
    @Test fun `a kiosk saved by a cut-off entry is drawn when it is applied again`() = runTest {
        fun kiosk(app: String) = KioskApplyPayload(mode = "single", pinPackage = app, allowedPackages = listOf(app))
        val store = CutAfterSave(InMemoryKioskStateStore())
        var locked = false
        val a = KioskApplier(FakeController(KioskResult.Ok), store, FakeHome(), home) { locked }
        assertEquals(KioskResult.Ok, a.enter(kiosk("com.a")))
        locked = true
        store.cut = true
        assertEquals("cut off", runCatching { a.enter(kiosk("com.b")) }.exceptionOrNull()?.message)
        assertEquals("what was drawn before", "com.a", a.drawn()?.pinPackage)
        assertEquals(KioskResult.Ok, a.enter(kiosk("com.b")))
        assertEquals("com.b", a.drawn()?.pinPackage)
    }

    @Test fun `before its first write in this process, the launcher draws the store`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.p", allowedPackages = listOf("com.p"))
        val store = InMemoryKioskStateStore(p)
        val a = KioskApplier(FakeController(KioskResult.Ok), store, FakeHome(), home) { true }
        assertEquals("a restart in kiosk", p, a.drawn())
        store.save(null)
        assertNull(a.drawn())
    }

    // #344: the claim is no longer the entry's; a failed one is claimed again by the next run.
    @Test fun `a failed HOME claim keeps the kiosk saved, and the next run claims it`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok).apply { claimResult = KioskResult.Failed("dpm") }
        val store = InMemoryKioskStateStore()
        val a = KioskApplier(c, store, FakeHome(), home) { true }
        assertEquals(KioskResult.Ok, a.enter(p))
        assertEquals(p, store.load())
        c.claimResult = KioskResult.Ok
        assertFalse(a.homeNet(usable = true, failClosed = false))
        assertEquals("claimed again", 2, c.claims.size)
    }

    // #344 review: a return that died between its lock and its enable leaves a locked kiosk with its alias off.
    @Test fun `a locked kiosk is re-enabled as HOME when the same kiosk is applied again`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val h = FakeHome(); val store = InMemoryKioskStateStore(); store.save(p)
        assertEquals(KioskResult.Ok, KioskApplier(c, store, h, home) { true }.enter(p))
        assertTrue("not entered again", c.enters.isEmpty())
        assertEquals(listOf("claim:true"), h.log)
        assertEquals("and claimed", 1, c.claims.size)
    }

    @Test fun `the launcher's setup-wait check doesn't wait behind an entry under way`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        var locked = false
        val a = KioskApplier(c, InMemoryKioskStateStore(), h, home) { locked }
        var waits: Boolean? = null
        // The launcher, shown by the entry, checks the setup wait before it locks: answered once the entry is done (it
        // no longer waits for the lock), and never holds the kiosk it entered.
        h.onLauncher = { launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { waits = a.armSetupWait() } }
        a.enter(p)
        runCurrent()
        assertEquals(false, waits)
        locked = true
        a.homeOnceLocked()
        assertEquals("HOME claimed once", 1, c.claims.size)
    }
}
