package com.mdmesh.core.config

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.mdmesh.core.BuildConfig
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.telemetry.EventLog
import com.mdmesh.proto.EventType
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The server base URL the agent talks to. Captured at provisioning from the QR bundle
 * (`com.mdmesh.SERVER_URL`) so ONE signed APK works for any deployment; falls back to the
 * baked [BuildConfig.MDM_BASE_URL] for dev/ADB enrollment where there is no bundle.
 *
 * SharedPreferences-backed (not DataStore) because it's read synchronously on every request (the
 * OkHttp base-URL interceptor) and on each WebSocket connect. Usable via Hilt OR constructed
 * directly (the DPC's [com.mdmesh.agent.admin.AdminReceiver] has no Hilt graph).
 *
 * Kept in two files, `mdm_server` and its mirror `mdm_server_mirror` (#220): Android reads a preferences file the
 * storage corrupted as empty, which sent an enrolled device, with its secret, to the baked default host. A lost file
 * is restored from the other one on the next read, and recorded as a [EventType.STORAGE_RECOVERED] event.
 *
 * Beside the address, `agent_endpoints` holds the [EndpointsRecord]. Both are mirrored and replaced as one value.
 */
@Singleton
class ServerConfigStore @Inject constructor(@ApplicationContext private val context: Context) : ServerAddress {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val mirror = context.getSharedPreferences(FILE + AgentDataStores.MIRROR_SUFFIX, Context.MODE_PRIVATE)

    /**
     * Configured server origin (no trailing slash; [ServerUrls.effective]). Provisioned value, else the baked default.
     * A value an older agent saved keeps the meaning it had then; one saved now that isn't an address is returned as
     * given, so requests fail naming it ([com.mdmesh.core.net.BaseUrlInterceptor]).
     */
    override fun baseUrl(): String = read { effective(it) }

    private fun effective(saved: Saved?) = ServerUrls.effective(
        stored = saved?.url,
        legacy = (saved?.rules ?: 0) < RULES,
        fallback = BuildConfig.MDM_BASE_URL,
    )

    /** The stored address and endpoints record, as written ([commit] compares them as text). */
    data class Snapshot(val url: String?, val record: String?)

    /** The stored [Snapshot]: read under the lock writers hold, so never half of one write. */
    fun snapshot(): Snapshot = read(lock = true) { Snapshot(it?.url, it?.record) }

    /**
     * The addresses this agent may use. With no record stored (every device until it is given a list), one is derived
     * from [baseUrl], with source [EndpointsRecord.Source.QR], or [EndpointsRecord.Source.BUILD] when nothing was
     * provisioned. A derived source is a best guess: an enrollment file also reads as QR. A provisioned value that
     * isn't an address derives an empty list, which isn't [EndpointsRecord.validated]: a writer must commit a new one.
     */
    fun endpoints(): EndpointsRecord = read { saved ->
        val stored = saved?.record?.let(EndpointsRecord::decode)
        if (saved?.record != null && stored == null) Log.w(TAG, "$KEY_RECORD can't be read; using the address alone")
        val source = if (saved == null) EndpointsRecord.Source.BUILD else EndpointsRecord.Source.QR
        stored ?: EndpointsRecord(listOfNotNull(ServerUrls.normalize(effective(saved))), source)
    }
    
    fun hasSavedUrl(): Boolean = saved() != null

    /**
     * Moves the agent to [active], one of [record]'s endpoints, if what is stored is still [expected] (compare and
     * set, under a lock for the whole process: the provisioning components build their own instances). Both files
     * are written with commit(). A failed write is only logged: Android keeps the edit in memory, so reads use it
     * anyway, and the next read repairs a mirror that differs.
     *
     * @return whether reads now use [active]: false when the stored value changed since [expected] was read. After a
     * failed write (logged) a restart can bring back [expected].
     * @throws IllegalArgumentException when [record] isn't [EndpointsRecord.validated] or doesn't list [active]
     */
    fun commit(expected: Snapshot, active: String, record: EndpointsRecord): Boolean {
        require(record.validated() && active in record.endpoints) { "invalid endpoints record" }
        val next = Saved(active, RULES, record.encode())
        return read(lock = true) { saved ->
            if (Snapshot(saved?.url, saved?.record) != expected) return@read false
            if (!prefs.edited(next).commit()) Log.w(TAG, "$FILE not written to storage; used until the process ends")
            if (!mirror.edited(next).commit()) Log.w(TAG, "$FILE mirror not written; the next read repairs it")
            prefs.saved() == next
        }
    }

    private data class Saved(val url: String, val rules: Int, val record: String?)

    /** One read of the file (getAll), so its keys come from one write. */
    private fun SharedPreferences.saved(): Saved? = all.let { keys ->
        (keys[KEY] as? String)?.let { Saved(it, keys[KEY_RULES] as? Int ?: 0, keys[KEY_RECORD] as? String) }
    }

    private fun SharedPreferences.edited(saved: Saved) = edit().putString(KEY, saved.url).putInt(KEY_RULES, saved.rules)
        .apply { if (saved.record == null) remove(KEY_RECORD) else putString(KEY_RECORD, saved.record) }

    private class Loaded(val saved: Saved?, val recovered: Boolean)

    /**
     * The saved address: from `mdm_server`, else from its mirror, which then restores it. A mirror that differs (an
     * install from before it, or a write cut off between the files) is brought up to date. When the files agree,
     * two map reads and no lock, as this runs on every request and on the main thread. Otherwise both are read again
     * under [LOCK], so a reader that saw an older `mdm_server` can't write it over a newer mirror, and the repair is
     * written in the background (apply).
     */
    private fun load(): Loaded {
        prefs.saved().let { if (it == mirror.saved()) return Loaded(it, recovered = false) }
        return synchronized(LOCK) {
            val primary = prefs.saved()
            val copy = mirror.saved()
            when {
                primary != null && primary != copy -> mirror.edited(primary).apply()
                primary == null && copy != null -> prefs.edited(copy).apply()
            }
            Loaded(primary ?: copy, recovered = primary == null && copy != null)
        }
    }

    /**
     * Runs [block] on the saved value ([load]), under [LOCK] when [lock] (writers, and reads that must not see half of
     * a write). A restore from the mirror is recorded afterwards, so the event log's lock is never taken inside [LOCK].
     */
    private fun <T> read(lock: Boolean = false, block: (Saved?) -> T): T {
        var loaded: Loaded? = null
        val run = { block(load().also { loaded = it }.saved) }
        val result = if (lock) synchronized(LOCK, run) else run()
        if (loaded?.recovered == true) {
            Log.w(TAG, "$FILE was lost; restored from its mirror")
            runCatching { EventLog(context).record(EventType.STORAGE_RECOVERED, "$FILE from mirror") }
        }
        return result
    }

    /**
     * Persist the provisioned server URL ([ServerUrls.toStore]): normalised when valid; absent/blank input is a no-op.
     * An address that isn't one never replaces a valid one saved earlier in provisioning, but with nothing valid
     * saved it is kept as given, so the device says the QR's address is wrong instead of trying the baked default host.
     * It clears the endpoints record: provisioning starts a new history.
     *
     * @return whether a valid address was saved
     */
    fun save(url: String?): Boolean = read(lock = true) { saved ->
        val value = ServerUrls.toStore(url, saved?.url) ?: return@read false
        val valid = ServerUrls.normalize(value) == value
        if (!valid) Log.w(TAG, "provisioned server address is not an http(s) address")
        // commit(): provisioning reads it back from another component right after (and the process may end).
        val next = Saved(value, RULES, record = null)
        prefs.edited(next).commit() && mirror.edited(next).commit() && valid
    }

    private companion object {
        const val FILE = "mdm_server"
        const val KEY = "base_url"
        /** Which rules saved [KEY]: absent (0) = an agent before [ServerUrls]; [RULES] = saved by [save]. */
        const val KEY_RULES = "base_url_rules"
        const val RULES = 1
        /** The [EndpointsRecord] JSON; absent until a list is committed. */
        const val KEY_RECORD = "agent_endpoints"
        const val TAG = "ServerConfigStore"
        /** One lock for the process: the provisioning components build their own instances on the same files. */
        val LOCK = Any()
    }
}

/** The server address the agent uses; an interface so enroll logic and its tests need no Android. */
fun interface ServerAddress {
    fun baseUrl(): String
}
