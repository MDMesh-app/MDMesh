package com.mdmesh.core.config

import android.content.ComponentName
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `#374`: kiosk-off `config.apply` retries restoring the status bar when already outside kiosk. */
class ConfigApplierStatusBarTest {
    private val home = ComponentName("com.mdmesh.agent", "com.mdmesh.agent.KioskHomeAlias")
    private val kioskOn = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))

    private fun applier(c: FakeController, kstore: InMemoryKioskStateStore, store: InMemoryConfigStateStore) =
        ConfigApplier(
            fixedToggles(),
            KioskApplier(c, kstore, FakeHome(), home) { false },
            setLocationMode = {},
            store = store,
            setPowerMode = {},
        )

    @Test fun `kiosk-off config apply retries restoring status bar when already outside kiosk`() = runTest {
        val c = FakeController(KioskResult.Ok)
        val kstore = InMemoryKioskStateStore()
        val store = InMemoryConfigStateStore()
        val a = applier(c, kstore, store)

        // Enter kiosk via config.apply.
        assertTrue(ConfigApplier.succeeded(a.apply(ConfigApplyPayload(revision = "sb1", kiosk = kioskOn))))
        assertEquals(listOf(true), c.statusBar)

        // Exit kiosk while Android refuses setStatusBarDisabled(false) (exit + immediate reconcile both fail).
        c.statusBarResult = KioskResult.Failed("dpm busy")
        val off = ConfigApplyPayload(revision = "sb2")
        assertTrue(ConfigApplier.succeeded(a.apply(off)))
        assertNull("kiosk exited despite best-effort status bar failure", kstore.load())

        // Simulate a fresh process (in-memory retry flag gone) receiving a repeated kiosk-off config.apply.
        c.statusBar.clear()
        c.statusBarResult = KioskResult.Ok
        val repeat = applier(c, kstore, store).apply(off)
        assertTrue(ConfigApplier.succeeded(repeat))
        assertFalse("already outside kiosk -> no kiosk outcome key", repeat.outcomes.containsKey("kiosk"))
        assertEquals("kiosk-off apply retries restoring the notification shade", listOf(false), c.statusBar)
    }

    @Test fun `kiosk-off config apply does not disturb an ad-hoc persisted kiosk status bar`() = runTest {
        val c = FakeController(KioskResult.Ok)
        val kstore = InMemoryKioskStateStore()
        val store = InMemoryConfigStateStore()
        val ka = KioskApplier(c, kstore, FakeHome(), home) { false }
        val a = ConfigApplier(fixedToggles(), ka, setLocationMode = {}, store = store, setPowerMode = {})

        assertEquals(KioskResult.Ok, ka.enter(kioskOn))
        assertEquals(listOf(true), c.statusBar)

        val r = a.apply(ConfigApplyPayload(revision = "adhoc1"))
        assertTrue(ConfigApplier.succeeded(r))
        assertFalse(r.outcomes.containsKey("kiosk"))
        assertNotNull("ad-hoc kiosk stays persisted", kstore.load())
        assertEquals("ad-hoc kiosk status bar stays disabled", listOf(true), c.statusBar)
    }
}
