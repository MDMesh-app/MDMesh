package com.mdmesh.core.config

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.BuildConfig
import com.mdmesh.core.config.EndpointsRecord.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors

/**
 * #220 nearby: a lost `mdm_server` file (Android reads a corrupt preferences file as empty) must not send an enrolled
 * device, and its secret, to the baked default host. The address is kept in a mirror file as well.
 *
 * The endpoints record (`agent_endpoints`) is kept with the address as one value: in both files, restored with it, and
 * replaced only by a compare-and-set against what the writer read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ServerConfigStoreRecoveryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val primary = context.getSharedPreferences("mdm_server", Context.MODE_PRIVATE)
    private val mirror = context.getSharedPreferences("mdm_server_mirror", Context.MODE_PRIVATE)
    private val provisioned = "https://mdm.provisioned.test"

    @Test
    fun `a lost server file is restored from its mirror, not replaced by the baked host`() {
        ServerConfigStore(context).save(provisioned)
        primary.edit().clear().commit() // what a corrupt file reads as

        assertEquals(provisioned, ServerConfigStore(context).baseUrl())
        assertNotEquals(provisioned, BuildConfig.MDM_BASE_URL.trimEnd('/'))
        // On disk, not only in memory: an empty commit waits for the restore's background write, then the file is read.
        primary.edit().commit()
        val onDisk = File(context.dataDir, "shared_prefs/mdm_server.xml").readText()
        assertTrue("restored on disk: $onDisk", provisioned in onDisk)
    }

    @Test
    fun `with the server file lost, an invalid address from provisioning can't replace the mirrored good one`() {
        ServerConfigStore(context).save(provisioned)
        primary.edit().clear().commit()

        ServerConfigStore(context).save("not an address")

        assertEquals(provisioned, ServerConfigStore(context).baseUrl())
        assertEquals(provisioned, mirror.getString("base_url", null))
    }

    @Test
    fun `an install from before the mirror seeds it on its first read`() {
        primary.edit().putString("base_url", provisioned).putInt("base_url_rules", 1).commit()

        assertEquals(provisioned, ServerConfigStore(context).baseUrl())
        primary.edit().clear().commit()
        assertEquals(provisioned, ServerConfigStore(context).baseUrl())
    }

    @Test
    fun `a legacy address keeps its legacy meaning through the mirror`() {
        primary.edit().putString("base_url", "not an address").commit() // saved by an agent before ServerUrls
        ServerConfigStore(context).baseUrl()
        primary.edit().clear().commit()
        assertEquals(BuildConfig.MDM_BASE_URL.trimEnd('/'), ServerConfigStore(context).baseUrl())
        assertEquals("not an address", mirror.getString("base_url", null))
    }

    private val other = "https://mdm.other.test"

    private fun record(vararg endpoints: String) = EndpointsRecord(endpoints.toList(), Source.SERVER)

    @Test
    fun `save writes no record, and the record is derived from the address`() {
        val baked = EndpointsRecord(listOf("https://mdm.example.com"), Source.BUILD)
        assertEquals(baked, ServerConfigStore(context).endpoints())
        val store = ServerConfigStore(context)
        store.save(provisioned)
        assertTrue(store.commit(store.snapshot(), other, record(provisioned, other)))

        store.save(provisioned) // provisioning again starts a new history

        assertNull(primary.getString("agent_endpoints", null))
        assertNull(mirror.getString("agent_endpoints", null))
        assertEquals(EndpointsRecord(listOf(provisioned), Source.QR), ServerConfigStore(context).endpoints())
    }

    @Test
    fun `a provisioned value that isn't an address derives an empty record`() {
        ServerConfigStore(context).save("not an address")

        assertEquals("not an address", ServerConfigStore(context).baseUrl())
        val derived = ServerConfigStore(context).endpoints()
        assertEquals(EndpointsRecord(emptyList(), Source.QR), derived)
        assertFalse(derived.validated())
    }

    @Test
    fun `a commit is read back by a new instance, and by an older agent's reader`() {
        val store = ServerConfigStore(context)
        store.save(provisioned)

        assertTrue(store.commit(store.snapshot(), other, record(provisioned, other)))

        val fresh = ServerConfigStore(context)
        assertEquals(other, fresh.baseUrl())
        assertEquals(record(provisioned, other), fresh.endpoints())
        // What an older agent reads after a downgrade (ServerConfigStore at 0.6.0).
        val legacy = primary.getInt("base_url_rules", 0) < 1
        assertEquals(other, ServerUrls.effective(primary.getString("base_url", null), legacy, BuildConfig.MDM_BASE_URL))
    }

    @Test
    fun `a stale snapshot is refused even when only the record changed`() {
        val store = ServerConfigStore(context)
        store.save(provisioned)
        assertTrue(store.commit(store.snapshot(), provisioned, record(provisioned)))
        val stale = store.snapshot()
        assertTrue(store.commit(stale, provisioned, record(provisioned, other)))

        assertFalse(ServerConfigStore(context).commit(stale, provisioned, record(provisioned, "https://third.test")))

        assertEquals(record(provisioned, other), ServerConfigStore(context).endpoints())
    }

    @Test
    fun `of two instances committing from one snapshot, exactly one wins`() {
        ServerConfigStore(context).save(provisioned)
        val stores = listOf(ServerConfigStore(context), ServerConfigStore(context))
        val barrier = CyclicBarrier(stores.size)
        val pool = Executors.newFixedThreadPool(stores.size)
        try {
            repeat(200) { round ->
                val snapshot = stores[0].snapshot()
                val wins = stores.mapIndexed { i, store ->
                    val active = "https://w$i.test"
                    pool.submit<Boolean> {
                        barrier.await()
                        store.commit(snapshot, active, record(active, "https://round$round.test"))
                    }
                }.count { it.get() }
                assertEquals("round $round", 1, wins)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a lost server file restores the address, its rules and the record together`() {
        val store = ServerConfigStore(context)
        store.save(provisioned)
        assertTrue(store.commit(store.snapshot(), other, record(provisioned, other)))
        val before = store.snapshot()
        primary.edit().clear().commit()

        assertEquals(before, ServerConfigStore(context).snapshot())
        assertEquals(other, primary.getString("base_url", null))
        assertEquals(1, primary.getInt("base_url_rules", 0))
        assertEquals(before.record, primary.getString("agent_endpoints", null))
    }

    @Test
    fun `a mirror that differs only in the record is repaired`() {
        val store = ServerConfigStore(context)
        store.save(provisioned)
        assertTrue(store.commit(store.snapshot(), provisioned, record(provisioned, other)))
        mirror.edit().remove("agent_endpoints").commit()

        ServerConfigStore(context).baseUrl()

        assertEquals(primary.getString("agent_endpoints", null), mirror.getString("agent_endpoints", null))
    }

    @Test
    fun `an invalid record is refused before anything is written`() {
        val store = ServerConfigStore(context)
        store.save(provisioned)
        val snapshot = store.snapshot()
        val bad = listOf(
            provisioned to record(provisioned, other, "https://c.test", "https://d.test"),
            provisioned to record(provisioned, provisioned),
            provisioned to record(provisioned, "https://Other.test/"),
            other to record(provisioned),
        )
        for ((active, next) in bad) {
            assertThrows(IllegalArgumentException::class.java) { store.commit(snapshot, active, next) }
        }
        assertEquals(ServerConfigStore.Snapshot(provisioned, null), store.snapshot())
        assertNull(mirror.getString("agent_endpoints", null))
    }

    @Test
    fun `a record that can't be read is derived, and the address is unaffected`() {
        ServerConfigStore(context).save(provisioned)
        for (prefs in listOf(primary, mirror)) prefs.edit().putString("agent_endpoints", "{not json").commit()

        assertEquals(EndpointsRecord(listOf(provisioned), Source.QR), ServerConfigStore(context).endpoints())
        assertEquals(provisioned, ServerConfigStore(context).baseUrl())
    }
}
