package com.mdmesh.core.config

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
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
import java.util.concurrent.TimeUnit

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
        assertTrue("restored on disk", provisioned in onDisk())
    }

    /** `mdm_server.xml` as stored, not the in-memory map; with [flush], after background writes (an empty commit). */
    private fun onDisk(flush: Boolean = true): String {
        if (flush) primary.edit().commit()
        return File(context.dataDir, "shared_prefs/mdm_server.xml").readText()
    }

    /** [context], with the preferences files [names] seen through [wrap]. */
    private fun hooked(vararg names: String, wrap: (SharedPreferences) -> SharedPreferences) =
        object : ContextWrapper(context) {
            override fun getSharedPreferences(file: String?, mode: Int): SharedPreferences =
                super.getSharedPreferences(file, mode).let { if (file in names) wrap(it) else it }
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
        val baked = EndpointsRecord(listOfNotNull(ServerUrls.normalize(BuildConfig.MDM_BASE_URL)), Source.BUILD)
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

        // commit() writes before it returns, so no flush.
        assertTrue(onDisk(flush = false).let { other in it && "agent_endpoints" in it })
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
                        barrier.await(5, TimeUnit.SECONDS)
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
    fun `a reader that saw the old server file doesn't write it over a newer mirror`() {
        ServerConfigStore(context).save(provisioned)
        var fired = false
        // Between the reader's two lock-free reads another instance commits: it sees the old file, then the new mirror.
        val reader = ServerConfigStore(hooked("mdm_server_mirror") { real ->
            object : SharedPreferences by real {
                override fun getAll(): MutableMap<String, *> {
                    if (!fired) {
                        fired = true
                        val writer = ServerConfigStore(context)
                        check(writer.commit(writer.snapshot(), other, record(provisioned, other)))
                    }
                    return real.all
                }
            }
        })

        assertEquals(other, reader.baseUrl())
        assertTrue(fired)
        assertEquals(other, mirror.getString("base_url", null))
        assertEquals(primary.getString("agent_endpoints", null), mirror.getString("agent_endpoints", null))
    }

    @Test
    fun `a read during a write takes each file's keys from one write`() {
        val store = ServerConfigStore(context)
        store.save(provisioned)
        assertTrue(store.commit(store.snapshot(), provisioned, record(provisioned, other)))
        // A save of another address (it clears the record) lands in each file right after the reader first reads it.
        val reader = ServerConfigStore(hooked("mdm_server", "mdm_server_mirror") { real ->
            object : SharedPreferences by real {
                var written = false
                fun write() {
                    if (!written) real.edit().putString("base_url", other).remove("agent_endpoints").commit()
                    written = true
                }
                override fun getAll(): MutableMap<String, *> = real.all.also { write() }
                override fun getString(key: String?, defValue: String?) = real.getString(key, defValue).also { write() }
            }
        })

        assertEquals(record(provisioned, other), reader.endpoints())
    }

    @Test
    fun `a commit whose write to storage failed is still reported, as reads use it`() {
        ServerConfigStore(context).save(provisioned)
        // Android applies an edit in memory first and keeps it when the write fails.
        var committed = false
        val store = ServerConfigStore(hooked("mdm_server") { real ->
            object : SharedPreferences by real {
                override fun edit(): SharedPreferences.Editor {
                    val editor = real.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                            editor.putString(key, value)
                            return this
                        }
                        override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                            editor.putInt(key, value)
                            return this
                        }
                        override fun remove(key: String?): SharedPreferences.Editor {
                            editor.remove(key)
                            return this
                        }
                        override fun commit(): Boolean {
                            committed = true
                            editor.apply()
                            return false
                        }
                    }
                }
            }
        })

        assertTrue(store.commit(store.snapshot(), other, record(provisioned, other)))
        assertEquals(other, store.baseUrl())
        assertTrue("written with commit()", committed)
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
