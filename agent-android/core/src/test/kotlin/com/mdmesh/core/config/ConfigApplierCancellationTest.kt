package com.mdmesh.core.config

import android.content.ComponentName
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.GatedFirstLoadStore
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.KioskStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigLocation
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A cancelled check-in (WorkManager stopping its worker) must not leave a document half applied: one that holds the
 * lock runs to the end and is saved; one still waiting for the lock never starts.
 */
class ConfigApplierCancellationTest {

    private val kioskStore = GatedFirstLoadStore()
    private val config = InMemoryConfigStateStore()
    private var location: String? = null
    private fun applier(store: KioskStateStore = kioskStore) = ConfigApplier(
        fixedToggles(),
        KioskApplier(FakeController(KioskResult.Ok), store, FakeHome(), ComponentName("a", "b")) { false },
        { location = it },
        config,
        setPowerMode = {},
    )
    private val applier = applier()
    private val doc =
        ConfigApplyPayload(revision = "r1", kiosk = KioskApplyPayload(), location = ConfigLocation("high"))

    @Test fun `a document cancelled while its kiosk section suspends still applies whole and is saved`() = runTest {
        var result: String? = null
        val apply = launch { result = applier.apply(doc).revision }
        advanceUntilIdle() // held in the kiosk section's first store read
        apply.cancel()
        kioskStore.gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("the cancelled caller gets the document's result", "r1", result)
        assertEquals(KioskApplyPayload(), kioskStore.load())
        assertEquals("the sections after the kiosk ran", "high", location)
        assertEquals("r1", config.revision())
    }

    @Test fun `a document cancelled while it waits for the lock is not applied`() = runTest {
        val held = CompletableDeferred<Unit>()
        launch { applier.exclusive { held.await() } }
        advanceUntilIdle()
        val apply = launch { applier.apply(doc) }
        advanceUntilIdle()
        apply.cancel()
        held.complete(Unit)
        advanceUntilIdle()

        assertNull("never recorded as delivered", config.delivered)
        assertNull(location)
        assertNull(config.revision())
    }

    @Test fun `a boot re-apply cancelled while its kiosk section suspends still applies whole`() = runTest {
        config.save(doc)
        var result: String? = null
        val reapply = launch { result = applier.reapplyPersisted()?.revision }
        advanceUntilIdle()
        reapply.cancel()
        kioskStore.gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("r1", result)
        assertEquals(KioskApplyPayload(), kioskStore.load())
        assertEquals("the sections after the kiosk ran", "high", location)
        assertEquals("not marked stale", "r1", config.revision())
    }

    @Test fun `a caller cancelled before it calls still applies the whole document on a free lock`() = runTest {
        kioskStore.gate.complete(Unit)
        var result: String? = null
        launch {
            cancel()
            result = applier.apply(doc).revision
        }
        advanceUntilIdle()

        assertEquals("r1", result)
        assertEquals("high", location)
        assertEquals("r1", config.revision())
    }

    @Test fun `a section's own timeout is that section's failure and the sections after it still apply`() = runTest {
        val timesOut = object : KioskStateStore by InMemoryKioskStateStore() {
            override suspend fun load(): KioskApplyPayload? = withTimeout(TIMEOUT_MS) { awaitCancellation() }
        }

        val result = applier(timesOut).apply(doc)

        assertTrue(ConfigOutcome.isFailed(result.outcomes.getValue("kiosk")))
        assertEquals("the sections after the kiosk ran", "high", location)
        assertNull("not saved", config.revision())
    }

    private companion object {
        const val TIMEOUT_MS = 1_000L
    }
}
