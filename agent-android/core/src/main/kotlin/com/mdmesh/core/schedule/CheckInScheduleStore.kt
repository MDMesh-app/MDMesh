package com.mdmesh.core.schedule

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.proto.CheckInScheduleValidator
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.EventType
import com.mdmesh.proto.ProtocolJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.security.MessageDigest

/**
 * Load state of [CheckInScheduleStore]. Distinguishes [Loading] from [Unscheduled] so cold start
 * never dials a WebSocket before mirrored preferences finish loading.
 */
sealed interface ScheduleLoadState {
    /** Preferences have not finished loading yet; socket must stay closed until resolved. */
    data object Loading : ScheduleLoadState

    /** Confirmed unscheduled (no active schedule, or recovered fail-open after unrecoverable corruption). */
    data object Unscheduled : ScheduleLoadState

    /** Active canonical schedule loaded and verified. */
    data class Scheduled(val schedule: ConfigCheckInSchedule) : ScheduleLoadState
}

/**
 * Durable mirrored store for `config.apply.checkInSchedule` (`mdm_checkin_schedule` +
 * `mdm_checkin_schedule_mirror`).
 *
 * Every write commits a monotonically increasing generation and SHA-256 integrity digest to the mirror
 * first and then to the primary, recording explicit `scheduled` and `cleared` states so an explicit
 * release can never be confused with an empty or wiped file.
 *
 * Recovery rules:
 * - Single-copy corruption or a crash between mirror and primary writes heals from the intact/newer copy.
 * - Unrecoverable dual corruption fails open as [ScheduleLoadState.Unscheduled], records a
 *   [EventType.STORAGE_RECOVERED] event, and marks [ConfigStateStore.markStale] so the next check-in resyncs.
 * - [reconcileWithConfig] heals orphaned or half-written state against [ConfigStateStore] on startup.
 */
@Suppress(
    "LongParameterList", // Internal constructor exposes storage seams, reconciliation flag, and test scope.
    "TooManyFunctions", // Cohesive mirrored store with load, write, clear, recovery, and reconciliation.
)
class CheckInScheduleStore internal constructor(
    private val primary: Storage,
    private val mirror: Storage,
    private val configStateStore: ConfigStateStore? = null,
    private val events: EventSink? = null,
    private val onChanged: () -> Unit = {},
    loadScope: CoroutineScope? = null,
    private val awaitInitialReconcile: Boolean = false,
) {

    /** Raw key-value representation of one copy (primary or mirror). */
    data class RawRecord(
        val hasAnyKeys: Boolean,
        val generation: Long? = null,
        val state: String? = null,
        val payload: String? = null,
        val checksum: String? = null,
    )

    /** Backing persistence seam for one copy; [write] and [clearAll] must commit synchronously. */
    interface Storage {
        fun read(): RawRecord
        fun write(record: RawRecord): Boolean
        fun clearAll(): Boolean
    }

    /** SharedPreferences-backed copy using synchronous `commit()` for durability. */
    internal class PrefsStorage(
        private val context: Context,
        private val name: String,
    ) : Storage {
        private val prefs: SharedPreferences by lazy {
            context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
        }

        override fun read(): RawRecord {
            val all = prefs.all
            if (all.isEmpty()) return RawRecord(hasAnyKeys = false)
            val generation = (all[KEY_GENERATION] as? Number)?.toLong()
            val state = all[KEY_STATE] as? String
            val payload = all[KEY_PAYLOAD] as? String
            val checksum = all[KEY_CHECKSUM] as? String
            return RawRecord(
                hasAnyKeys = true,
                generation = generation,
                state = state,
                payload = payload,
                checksum = checksum,
            )
        }

        override fun write(record: RawRecord): Boolean {
            val editor = prefs.edit().clear()
            record.generation?.let { editor.putLong(KEY_GENERATION, it) }
            record.state?.let { editor.putString(KEY_STATE, it) }
            if (record.payload != null) {
                editor.putString(KEY_PAYLOAD, record.payload)
            }
            record.checksum?.let { editor.putString(KEY_CHECKSUM, it) }
            return editor.commit()
        }

        override fun clearAll(): Boolean = prefs.edit().clear().commit()
    }

    /** Pure in-memory copy for JVM tests. */
    class InMemoryStorage : Storage {
        var record: RawRecord = RawRecord(hasAnyKeys = false)
        var failWrites: Boolean = false
        var throwOnRead: Throwable? = null
        var throwOnWrite: Throwable? = null

        override fun read(): RawRecord {
            throwOnRead?.let { throw it }
            return record
        }

        override fun write(record: RawRecord): Boolean {
            throwOnWrite?.let { throw it }
            if (failWrites) return false
            this.record = record
            return true
        }

        override fun clearAll(): Boolean {
            throwOnWrite?.let { throw it }
            if (failWrites) return false
            record = RawRecord(hasAnyKeys = false)
            return true
        }
    }

    constructor(
        context: Context,
        configStateStore: ConfigStateStore,
        events: EventSink,
        onChanged: () -> Unit = {},
        loadScope: CoroutineScope? = null,
    ) : this(
        primary = PrefsStorage(context, PRIMARY_PREFS),
        mirror = PrefsStorage(context, MIRROR_PREFS),
        configStateStore = configStateStore,
        events = events,
        onChanged = onChanged,
        loadScope = loadScope,
        awaitInitialReconcile = true,
    )

    private val _state = MutableStateFlow<ScheduleLoadState>(ScheduleLoadState.Loading)

    /** Current load state; starts at [ScheduleLoadState.Loading] until prefs load/reconciliation finishes. */
    val state: StateFlow<ScheduleLoadState> = _state.asStateFlow()

    private val _environmentChanges = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Emits when external clock/time-zone configuration changes (e.g. `system.timeZone`) require recomputation. */
    val environmentChanges: SharedFlow<Unit> = _environmentChanges.asSharedFlow()

    private var copiesLoaded = false
    private var reconciled = !awaitInitialReconcile
    private var dualCorruptionRecovered = false
    private var repairNeeded = false
    private var loadedSchedule: ConfigCheckInSchedule? = null
    private var generation: Long = 0L

    init {
        loadScope?.launch {
            loadBlocking()
        }
    }

    /** Signals observers (service, boundary timer, alarm) that time/zone environment changed. */
    fun notifyEnvironmentChanged() {
        _environmentChanges.tryEmit(Unit)
        runCatching { onChanged() }
    }

    /**
     * Synchronously loads and verifies both copies if not yet loaded; safe to call repeatedly.
     * When [awaitInitialReconcile] is enabled and reconciliation has not completed yet (and copies are not
     * unrecoverably dual-corrupt), stays in [ScheduleLoadState.Loading] until [reconcileWithConfig] finishes.
     */
    @Synchronized
    fun loadBlocking(): ScheduleLoadState {
        ensureCopiesLoadedLocked()
        if (!reconciled) {
            return ScheduleLoadState.Loading
        }
        val nextState = loadedSchedule?.let { ScheduleLoadState.Scheduled(it) } ?: ScheduleLoadState.Unscheduled
        _state.value = nextState
        return nextState
    }

    /** Returns the active canonical schedule, or `null` when unscheduled or still [ScheduleLoadState.Loading]. */
    fun currentScheduleOrNull(): ConfigCheckInSchedule? =
        (loadBlocking() as? ScheduleLoadState.Scheduled)?.schedule

    /** Monotonic generation of the current durable state (0 before any write). */
    @Synchronized
    fun currentGeneration(): Long {
        ensureCopiesLoadedLocked()
        return generation
    }

    /** True when a partial or failed repair write during reconciliation requires future persistence repair. */
    @Synchronized
    fun isRepairNeeded(): Boolean = repairNeeded

    /**
     * Durably writes [schedule] (canonicalized) with an incremented generation to mirror then primary.
     * Returns `false` if invalid or if either durable commit fails.
     */
    @Synchronized
    fun set(schedule: ConfigCheckInSchedule): Boolean {
        ensureCopiesLoadedLocked()
        val canonical = CheckInScheduleValidator.canonicalize(schedule) ?: return false
        val committed = commitScheduleLocked(canonical)
        if (committed) {
            dualCorruptionRecovered = false
            repairNeeded = false
            reconciled = true
            _state.value = ScheduleLoadState.Scheduled(canonical)
            runCatching { onChanged() }
        }
        return committed
    }

    /**
     * Durably records an explicit cleared state with an incremented generation to mirror then primary.
     * Returns `false` if either durable commit fails.
     */
    @Synchronized
    fun clear(): Boolean {
        ensureCopiesLoadedLocked()
        if (!commitClearLocked()) return false
        dualCorruptionRecovered = false
        repairNeeded = false
        reconciled = true
        _state.value = ScheduleLoadState.Unscheduled
        runCatching { onChanged() }
        return true
    }

    /**
     * Startup reconciliation against delivered/saved config history: keeps state in [ScheduleLoadState.Loading]
     * until reconciliation completes, then transitions directly to [ScheduleLoadState.Scheduled] (if recoverable)
     * or fails open to [ScheduleLoadState.Unscheduled] (when no schedule exists or storage is dual-corrupt).
     *
     * Never strands the store in [ScheduleLoadState.Loading] on unexpected runtime exceptions, and never
     * weakens a recovered valid schedule to [ScheduleLoadState.Unscheduled] when disk repair fails partially.
     */
    @Synchronized
    @Suppress("TooGenericExceptionCaught") // Must guarantee store never remains stranded in Loading.
    fun reconcileWithConfig(configStore: ConfigStateStore) {
        try {
            reconcileLoadedLocked(configStore)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            warn("unexpected error during schedule reconciliation; leaving Loading state", t)
            repairNeeded = true
            if (loadedSchedule == null) runCatching { configStore.markStale() }
        }
        reconciled = true
        _state.value = loadedSchedule?.let { ScheduleLoadState.Scheduled(it) } ?: ScheduleLoadState.Unscheduled
        runCatching { onChanged() }
    }

    private fun reconcileLoadedLocked(configStore: ConfigStateStore) {
        ensureCopiesLoadedLocked()
        if (dualCorruptionRecovered) return
        val docResult = runCatching { configStore.delivered ?: configStore.load() }
        if (docResult.isFailure) {
            if (loadedSchedule == null) runCatching { configStore.markStale() }
        } else {
            applyReconciliationDocLocked(docResult.getOrNull(), configStore)
        }
    }

    private fun ensureCopiesLoadedLocked() {
        if (copiesLoaded) return
        val p = readAndParse(primary)
        val m = readAndParse(mirror)
        val resolved = resolveCopies(p, m)
        generation = resolved.generation
        loadedSchedule = resolved.schedule
        dualCorruptionRecovered = resolved.dualCorrupt
        copiesLoaded = true
        if (resolved.dualCorrupt) {
            reconciled = true
            _state.value = ScheduleLoadState.Unscheduled
        }
    }

    private fun applyReconciliationDocLocked(
        doc: com.mdmesh.proto.ConfigApplyPayload?,
        configStore: ConfigStateStore,
    ) {
        val desired = doc?.checkInSchedule?.let(CheckInScheduleValidator::canonicalize)
        when {
            doc == null && loadedSchedule != null -> {
                if (commitClearLocked()) {
                    runCatching { configStore.markStale() }
                } else {
                    repairNeeded = true
                    runCatching { configStore.markStale() }
                }
            }
            doc != null && doc.checkInSchedule == null && loadedSchedule != null -> {
                if (!commitClearLocked()) {
                    repairNeeded = true
                    runCatching { configStore.markStale() }
                }
            }
            desired != null && desired != loadedSchedule -> {
                val committed = commitScheduleLocked(desired)
                if (!committed) {
                    // Never fall back to Unscheduled when a valid schedule is known from config history:
                    // enforce it in memory and mark persistence/config stale for repair.
                    loadedSchedule = desired
                    repairNeeded = true
                    runCatching { configStore.markStale() }
                }
            }
        }
    }

    private fun commitScheduleLocked(canonical: ConfigCheckInSchedule): Boolean {
        val nextGen = generation + 1L
        val (mirrorOk, primaryOk) = commitCopies(buildRecord(nextGen, canonical))
        if (mirrorOk) generation = nextGen
        if (!mirrorOk || !primaryOk) return false
        loadedSchedule = canonical
        return true
    }

    private fun commitClearLocked(): Boolean {
        val nextGen = generation + 1L
        val (mirrorOk, primaryOk) = commitCopies(buildRecord(nextGen, null))
        if (mirrorOk) generation = nextGen
        if (!mirrorOk || !primaryOk) return false
        loadedSchedule = null
        return true
    }

    private fun commitCopies(record: RawRecord): Pair<Boolean, Boolean> {
        val mirrorOk = runCatching { mirror.write(record) }.getOrDefault(false)
        if (!mirrorOk) return false to false
        val primaryOk = runCatching { primary.write(record) }.getOrDefault(false)
        return true to primaryOk
    }

    private sealed interface Parsed {
        data object Empty : Parsed
        data class Valid(val generation: Long, val schedule: ConfigCheckInSchedule?, val record: RawRecord) : Parsed
        data class Corrupt(val reason: String) : Parsed
    }

    private data class Resolved(
        val generation: Long,
        val schedule: ConfigCheckInSchedule?,
        val dualCorrupt: Boolean = false,
    )

    @Suppress("CyclomaticComplexMethod") // Explicit exhaustive handling of all (primary, mirror) recovery pairs.
    private fun resolveCopies(p: Parsed, m: Parsed): Resolved = when {
        p is Parsed.Empty && m is Parsed.Empty -> Resolved(generation = 0L, schedule = null)

        p is Parsed.Valid && m is Parsed.Valid -> when {
            m.generation > p.generation -> {
                // Mirror was committed ahead of primary (crash between writes): repair primary.
                runCatching { primary.write(m.record) }
                Resolved(m.generation, m.schedule)
            }
            p.generation > m.generation -> {
                runCatching { mirror.write(p.record) }
                Resolved(p.generation, p.schedule)
            }
            p.schedule == m.schedule -> Resolved(p.generation, p.schedule)
            else -> failOpenDualCorruption("primary and mirror diverged at generation ${p.generation}")
        }

        p is Parsed.Valid -> {
            // Primary intact, mirror empty or corrupt: repair mirror quietly.
            runCatching { mirror.write(p.record) }
            Resolved(p.generation, p.schedule)
        }

        m is Parsed.Valid -> {
            // Primary empty or corrupt while mirror is intact: restore primary from mirror.
            runCatching { primary.write(m.record) }
            recordRecovery("from mirror")
            Resolved(m.generation, m.schedule)
        }

        else -> failOpenDualCorruption("both primary ($p) and mirror ($m) unusable")
    }

    private fun failOpenDualCorruption(reason: String): Resolved {
        warn("check-in schedule store corrupt ($reason); failing open as unscheduled")
        val resetRecord = buildRecord(generation = 1L, schedule = null)
        runCatching { mirror.write(resetRecord) }
        runCatching { primary.write(resetRecord) }
        recordRecovery("from empty")
        return Resolved(generation = 1L, schedule = null, dualCorrupt = true)
    }

    private fun recordRecovery(source: String) {
        runCatching { events?.record(EventType.STORAGE_RECOVERED, "$PRIMARY_PREFS $source") }
            .onFailure { warn("failed to record schedule store recovery", it) }
        runCatching { configStateStore?.markStale() }
            .onFailure { warn("failed to mark config stale after schedule store recovery", it) }
    }

    @Suppress("ReturnCount") // Early returns make each validation failure self-evident.
    private fun readAndParse(storage: Storage): Parsed {
        val raw = runCatching { storage.read() }.getOrElse { return Parsed.Corrupt(it.message ?: "read failed") }
        if (!raw.hasAnyKeys) return Parsed.Empty
        val gen = raw.generation?.takeIf { it >= 1L } ?: return Parsed.Corrupt("missing/invalid generation")
        val state = raw.state ?: return Parsed.Corrupt("missing state")
        if (state != STATE_SCHEDULED && state != STATE_CLEARED) return Parsed.Corrupt("unknown state $state")
        val expectedChecksum = checksum(gen, state, raw.payload)
        if (raw.checksum != expectedChecksum) return Parsed.Corrupt("checksum mismatch")
        if (state == STATE_CLEARED) {
            return if (raw.payload == null) {
                Parsed.Valid(gen, null, raw)
            } else {
                Parsed.Corrupt("cleared record carries payload")
            }
        }
        val payload = raw.payload ?: return Parsed.Corrupt("scheduled record missing payload")
        val decoded = runCatching {
            ProtocolJson.json.decodeFromString(ConfigCheckInSchedule.serializer(), payload)
        }.getOrNull() ?: return Parsed.Corrupt("unparseable schedule payload")
        val canonical = CheckInScheduleValidator.canonicalize(decoded)
            ?: return Parsed.Corrupt("invalid schedule payload")
        return Parsed.Valid(gen, canonical, raw)
    }

    companion object {
        const val PRIMARY_PREFS = "mdm_checkin_schedule"
        const val MIRROR_PREFS = "mdm_checkin_schedule_mirror"

        private const val KEY_GENERATION = "generation"
        private const val KEY_STATE = "state"
        private const val KEY_PAYLOAD = "payload"
        private const val KEY_CHECKSUM = "checksum"

        private const val STATE_SCHEDULED = "scheduled"
        private const val STATE_CLEARED = "cleared"
        private const val TAG = "CheckInScheduleStore"

        /** Creates an in-memory store for unit tests (auto-loaded by default unless [autoLoad] is false). */
        fun inMemory(
            configStateStore: ConfigStateStore? = null,
            events: EventSink? = null,
            onChanged: () -> Unit = {},
            autoLoad: Boolean = true,
            awaitInitialReconcile: Boolean = false,
        ): CheckInScheduleStore = CheckInScheduleStore(
            primary = InMemoryStorage(),
            mirror = InMemoryStorage(),
            configStateStore = configStateStore,
            events = events,
            onChanged = onChanged,
            loadScope = null,
            awaitInitialReconcile = awaitInitialReconcile,
        ).also { if (autoLoad && !awaitInitialReconcile) it.loadBlocking() }

        internal fun buildRecord(generation: Long, schedule: ConfigCheckInSchedule?): RawRecord {
            val state = if (schedule != null) STATE_SCHEDULED else STATE_CLEARED
            val payload = schedule?.let { ProtocolJson.json.encodeToString(ConfigCheckInSchedule.serializer(), it) }
            return RawRecord(
                hasAnyKeys = true,
                generation = generation,
                state = state,
                payload = payload,
                checksum = checksum(generation, state, payload),
            )
        }

        internal fun checksum(generation: Long, state: String, payload: String?): String {
            val input = "$generation:$state:${payload.orEmpty()}"
            return MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }

        private fun warn(message: String, t: Throwable? = null) {
            runCatching { Log.w(TAG, message, t) }
        }
    }
}
