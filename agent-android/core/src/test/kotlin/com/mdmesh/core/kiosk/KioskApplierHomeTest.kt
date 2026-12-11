package com.mdmesh.core.kiosk

import android.content.ComponentName
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.KioskStateStore
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.proto.KioskBackgroundImageDto
import com.mdmesh.proto.KioskThemeDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The kiosk HOME (#344): claimed only once the kiosk is locked, and what the launcher draws meanwhile. */
class KioskApplierHomeTest {
    /** What a launcher started now draws. */
    private fun KioskApplier.drawn() = runBlocking { shown().first() }

    private val home = ComponentName("com.mdmesh.agent", "com.mdmesh.agent.KioskHomeAlias")

    // #344: each HOME claim announces a HOME change, and an app may show its own UI on it while lock task is off.
    @Test fun `HOME is claimed only once the kiosk is locked, and the kiosk is saved after that`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val h = FakeHome(); val store = InMemoryKioskStateStore()
        var locked = false
        val a = KioskApplier(c, store, h, home) { locked }
        val order = mutableListOf<String>()
        c.beforeEnter = { order += "allowlist" }
        h.onLauncher = {
            order += "launcher"
            assertEquals("the launcher draws the entry", p, a.drawn())
            locked = true
        }
        c.onClaim = { order += "claim locked=$locked saved=${runBlocking { store.load() }}" }
        assertEquals(KioskResult.Ok, a.enter(p))
        assertEquals(listOf("allowlist", "launcher", "claim locked=true saved=null"), order)
        assertEquals(p, store.load())
    }

    // Drawn before Android allows its apps, a single-app kiosk's app is refused its start, and stays closed.
    @Test fun `a kiosk is drawn only while its allowlist is set, also when its entry fails`() = runTest {
        fun kiosk(app: String) = KioskApplyPayload(mode = "single", pinPackage = app, allowedPackages = listOf(app))
        val c = FakeController(KioskResult.Ok)
        val a = KioskApplier(c, InMemoryKioskStateStore(kiosk("com.a")), FakeHome(), home) { true }
        val drawn = mutableListOf<String>()
        c.beforeEnter = { apps -> drawn += "allowlist $apps, drawn ${a.drawn()?.pinPackage}" }
        assertEquals(KioskResult.Ok, a.enter(kiosk("com.b")))
        c.claimResult = KioskResult.Failed("dpm")
        assertEquals(KioskResult.Failed("dpm"), a.enter(kiosk("com.c")))
        val expected = listOf(
            "allowlist [com.b], drawn com.a", "allowlist [com.c], drawn com.b", "allowlist [com.b], drawn com.c",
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

    @Test fun `an entry cut off before its save draws the kiosk before it, not what its store last heard`() = runTest {
        fun kiosk(app: String) = KioskApplyPayload(mode = "single", pinPackage = app, allowedPackages = listOf(app))
        val (old, kA, kB) = listOf(kiosk("com.o"), kiosk("com.a"), kiosk("com.b"))
        val store = LateStore(InMemoryKioskStateStore(old)).apply { hear() }
        val c = FakeController(KioskResult.Ok)
        val a = KioskApplier(c, store, FakeHome(), home) { true }
        val drawn = java.util.Collections.synchronizedList(mutableListOf<KioskApplyPayload?>())
        val launcher = launch(UnconfinedTestDispatcher(testScheduler)) { a.shown().collect { drawn += it } }
        assertEquals(KioskResult.Ok, a.enter(kA)) // saved, not heard yet
        c.onClaim = { throw IllegalStateException("cut off") }
        assertEquals("cut off", runCatching { a.enter(kB) }.exceptionOrNull()?.message)
        runCurrent()
        val changes = drawn.filterIndexed { i, k -> i == 0 || k != drawn[i - 1] }
        assertEquals(listOf(old, kA, kB, kA), changes)
        launcher.cancel()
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
            if (cut) { cut = false; throw IllegalStateException("cut off") }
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

    @Test fun `a lock that never comes still claims HOME and saves the kiosk (fail closed)`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val store = InMemoryKioskStateStore()
        assertEquals(KioskResult.Ok, KioskApplier(c, store, FakeHome(), home) { false }.enter(p))
        assertEquals("HOME claimed once", 1, c.claims.size)
        assertEquals(p, store.load())
    }

    @Test fun `a failed HOME claim saves nothing, and the launcher is handed no kiosk`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok).apply { claimResult = KioskResult.Failed("dpm") }
        val store = InMemoryKioskStateStore()
        val h = FakeHome()
        val a = KioskApplier(c, store, h, home) { false }
        assertEquals(KioskResult.Failed("dpm"), a.enter(p))
        assertNull(store.load())
        assertNull(a.drawn())
        assertEquals("enabled, then released with nothing saved",
            listOf("launcher", "claim:true", "claim:false"), h.log)
    }

    // #344 review: a return that died between its lock and its enable leaves a locked kiosk with its alias off.
    @Test fun `a locked kiosk is re-enabled as HOME when the same kiosk is applied again`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val h = FakeHome(); val store = InMemoryKioskStateStore(); store.save(p)
        assertEquals(KioskResult.Ok, KioskApplier(c, store, h, home) { true }.enter(p))
        assertTrue("not entered again", c.enters.isEmpty())
        assertEquals(listOf("claim:true"), h.log)
    }

    @Test fun `the launcher's setup-wait check doesn't wait behind an entry under way`() = runTest {
        val p = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        val c = FakeController(KioskResult.Ok); val h = FakeHome()
        var locked = false
        val a = KioskApplier(c, InMemoryKioskStateStore(), h, home) { locked }
        var waits: Boolean? = null
        // The launcher, shown by the entry, checks the setup wait before it locks; it must not wait for the entry's
        // lock, or the entry times out and claims HOME before lock task is on.
        h.onLauncher = { launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { waits = a.armSetupWait() } }
        c.onClaim = { assertEquals("answered before the claim", false, waits); locked = true }
        a.enter(p)
        assertEquals("HOME claimed once", 1, c.claims.size)
    }
}
