package com.mdmesh.core.schedule

import android.content.Context
import android.os.SystemClock
import com.mdmesh.kiosk.Boot

/**
 * Wall-clock-immune outside-window safety contact tracker (`F2`, `S4`).
 *
 * Persists `(deviceId, bootMarker, savedElapsedMs, bootDue)` on accepted server responses **before**
 * command dispatch. A safety contact is due when:
 * - explicit `bootDue` was marked by `BootReceiver` on reboot (not package update),
 * - no baseline exists for the current `deviceId` (missing or identity changed),
 * - the boot marker changed (`Settings.Global.BOOT_COUNT` when `> 0`, else `/proc/sys/kernel/random/boot_id`),
 * - `elapsedRealtime()` wrapped (`nowElapsed < savedElapsed`), or
 * - `nowElapsed - savedElapsed >= 24h`.
 *
 * Failed safety attempts remain due with bounded exponential retry delays (`30s` doubling up to `10m`)
 * so Doze alarms never spin in a tight loop while offline.
 */
class SafetyContactTracker internal constructor(
    private val store: Store,
    private val bootCount: () -> Long,
    private val bootId: () -> String?,
    private val elapsedMs: () -> Long,
) {

    /** Durable persistence seam for safety baseline and boot-due marker. */
    interface Store {
        val deviceId: String?
        val bootMarker: String?
        val savedElapsedMs: Long?
        var bootDue: Boolean
        val contactSeq: Long
            get() = 0L
        fun saveSuccess(deviceId: String, bootMarker: String?, elapsedMs: Long)
    }

    /** Pure in-memory store for JVM unit tests. */
    class InMemoryStore : Store {
        override var deviceId: String? = null
        override var bootMarker: String? = null
        override var savedElapsedMs: Long? = null
        override var bootDue: Boolean = false
        override var contactSeq: Long = 0L

        override fun saveSuccess(deviceId: String, bootMarker: String?, elapsedMs: Long) {
            this.deviceId = deviceId
            this.bootMarker = bootMarker
            this.savedElapsedMs = elapsedMs
            this.bootDue = false
            this.contactSeq += 1L
        }
    }

    internal class PrefsStore(context: Context) : Store {
        private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        override val deviceId: String?
            get() = prefs.getString(KEY_DEVICE_ID, null)

        override val bootMarker: String?
            get() = prefs.getString(KEY_BOOT_MARKER, null)

        override val savedElapsedMs: Long?
            get() = if (prefs.contains(KEY_ELAPSED_MS)) prefs.getLong(KEY_ELAPSED_MS, -1L).takeIf { it >= 0L } else null

        override var bootDue: Boolean
            get() = prefs.getBoolean(KEY_BOOT_DUE, false)
            set(value) {
                prefs.edit().putBoolean(KEY_BOOT_DUE, value).commit()
            }

        override val contactSeq: Long
            get() = prefs.getLong(KEY_CONTACT_SEQ, 0L)

        override fun saveSuccess(deviceId: String, bootMarker: String?, elapsedMs: Long) {
            val nextSeq = contactSeq + 1L
            prefs.edit()
                .putString(KEY_DEVICE_ID, deviceId)
                .apply {
                    if (bootMarker != null) putString(KEY_BOOT_MARKER, bootMarker) else remove(KEY_BOOT_MARKER)
                }
                .putLong(KEY_ELAPSED_MS, elapsedMs)
                .putBoolean(KEY_BOOT_DUE, false)
                .putLong(KEY_CONTACT_SEQ, nextSeq)
                .commit()
        }
    }

    constructor(context: Context) : this(
        store = PrefsStore(context),
        bootCount = { Boot.count(context) },
        bootId = Boot::id,
        elapsedMs = SystemClock::elapsedRealtime,
    )

    private var consecutiveFailures: Int = 0
    private var nextRetryElapsedMs: Long? = null

    /** Marks a reboot-triggered safety contact due (called on BOOT_COMPLETED / LOCKED_BOOT_COMPLETED only). */
    @Synchronized
    fun markBootDue() {
        store.bootDue = true
        consecutiveFailures = 0
        nextRetryElapsedMs = null
    }

    /**
     * True when the safety contact requirement is currently unsatisfied for [deviceId] (used for
     * Wi-Fi self-heal, policy reporting, and recording failed overdue attempts regardless of backoff).
     */
    @Synchronized
    fun isOverdue(deviceId: String): Boolean {
        val savedId = store.deviceId
        val savedElapsed = store.savedElapsedMs
        val currentMarker = resolveBootMarker(bootCount(), bootId())
        val nowElapsed = elapsedMs()
        return store.bootDue ||
            savedId == null ||
            savedId != deviceId ||
            savedElapsed == null ||
            (currentMarker != null && store.bootMarker != currentMarker) ||
            nowElapsed < savedElapsed ||
            nowElapsed - savedElapsed >= SAFETY_INTERVAL_MS
    }

    /** Alias for [isOverdue]: failed safety attempts remain overdue until a server response succeeds. */
    @Synchronized
    fun isDue(deviceId: String): Boolean = isOverdue(deviceId)

    /**
     * True when a safety-only closed-window check-in attempt is eligible to run right now: the safety
     * contact must be [isOverdue] AND any exponential retry backoff window must have elapsed.
     */
    @Synchronized
    fun isRetryDue(deviceId: String): Boolean {
        val retryAt = nextRetryElapsedMs
        val now = elapsedMs()
        return when {
            !isOverdue(deviceId) -> false
            retryAt == null -> true
            retryAt - now > MAX_RETRY_BACKOFF_MS -> {
                nextRetryElapsedMs = null
                true
            }
            else -> now >= retryAt
        }
    }

    /**
     * Records an accepted server response **before** command dispatch, clearing any pending boot marker
     * and failure retry backoff.
     */
    @Synchronized
    fun recordSuccess(deviceId: String) {
        val marker = resolveBootMarker(bootCount(), bootId())
        store.saveSuccess(deviceId = deviceId, bootMarker = marker, elapsedMs = elapsedMs())
        consecutiveFailures = 0
        nextRetryElapsedMs = null
    }

    /** Records a failed overdue safety contact attempt; safety stays overdue with bounded retry backoff. */
    @Synchronized
    fun recordFailure() {
        consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(MAX_BACKOFF_SHIFT)
        nextRetryElapsedMs = elapsedMs() + retryBackoffMs(consecutiveFailures)
    }

    /** Current consecutive failed safety attempts in this process (0 after success or boot). */
    @Synchronized
    fun failureCount(): Int = consecutiveFailures

    /** Monotonic count of accepted check-in responses persisted by this tracker (immune to rollback & reboot). */
    @Synchronized
    fun contactSeq(): Long = store.contactSeq

    /** Monotonic elapsed-realtime milliseconds from the same clock seam used for safety tracking. */
    internal fun elapsedNowMs(): Long = elapsedMs()

    /**
     * Relative delay (ms) until the next safety deadline or bounded safety retry for [WakeKeepAlive].
     * Always >= [MIN_ALARM_DELAY_MS] so an overdue safety contact never causes a 0 ms alarm loop.
     */
    @Synchronized
    fun nextAlarmDelayMs(deviceId: String): Long {
        val now = elapsedMs()
        return if (isOverdue(deviceId)) {
            val retryAt = nextRetryElapsedMs
            if (retryAt != null && retryAt > now && retryAt - now <= MAX_RETRY_BACKOFF_MS) {
                (retryAt - now).coerceIn(MIN_ALARM_DELAY_MS, MAX_RETRY_BACKOFF_MS)
            } else {
                RETRY_BASE_MS
            }
        } else {
            val saved = store.savedElapsedMs
            if (saved == null) RETRY_BASE_MS else (saved + SAFETY_INTERVAL_MS - now).coerceAtLeast(MIN_ALARM_DELAY_MS)
        }
    }

    companion object {
        const val SAFETY_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L
        const val RETRY_BASE_MS: Long = 30_000L
        const val MAX_RETRY_BACKOFF_MS: Long = 10L * 60L * 1000L
        private const val MIN_ALARM_DELAY_MS: Long = 1_000L
        private const val MAX_BACKOFF_SHIFT: Int = 10

        private const val PREFS = "mdm_safety_contact"
        private const val KEY_DEVICE_ID = "deviceId"
        private const val KEY_BOOT_MARKER = "bootMarker"
        private const val KEY_ELAPSED_MS = "savedElapsedMs"
        private const val KEY_BOOT_DUE = "bootDue"
        private const val KEY_CONTACT_SEQ = "contactSeq"

        /**
         * Resolves a stable boot marker: `Settings.Global.BOOT_COUNT` when `> 0`, falling back to
         * `/proc/sys/kernel/random/boot_id` when `BOOT_COUNT` is `0` or unavailable.
         */
        fun resolveBootMarker(bootCount: Long, bootId: String?): String? = when {
            bootCount > 0L -> "count:$bootCount"
            !bootId.isNullOrBlank() -> "id:$bootId"
            else -> null
        }

        internal fun retryBackoffMs(failures: Int): Long {
            val shift = (failures - 1).coerceIn(0, MAX_BACKOFF_SHIFT)
            return minOf(MAX_RETRY_BACKOFF_MS, RETRY_BASE_MS shl shift)
        }

        fun inMemory(
            bootCount: () -> Long = { 1L },
            bootId: () -> String? = { null },
            elapsedMs: () -> Long = { 0L },
        ): SafetyContactTracker = SafetyContactTracker(
            store = InMemoryStore(),
            bootCount = bootCount,
            bootId = bootId,
            elapsedMs = elapsedMs,
        )
    }
}
