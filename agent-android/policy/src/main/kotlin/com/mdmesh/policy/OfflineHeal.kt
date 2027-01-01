package com.mdmesh.policy

import android.content.Context
import android.content.SharedPreferences
import com.mdmesh.policy.wifi.ScheduleSelfHealContext

/**
 * What an [OfflineHeal] must remember across reboots. Written synchronously, so a process death right after cannot
 * lose it.
 */
interface OfflineHealState {
    /** Since when the setting may keep the device off the network (wall clock); null = it doesn't. */
    var offSinceMs: Long?

    /**
     * Wall-clock timestamp when safety contact first became overdue while the setting is in force; null when no
     * overdue failure is being tracked. Started once, never reset on repeated heartbeats, and NOT erased when the
     * schedule reopens — cleared only when a check-in actually succeeds (or the setting is no longer in force).
     */
    var safetyOverdueSinceMs: Long?
        get() = null
        set(_) = Unit

    /**
     * Monotonic accepted-contact sequence active when [safetyOverdueSinceMs] was recorded; null when untracked.
     * Prevents a stale pre-contact overdue timestamp from surviving a check-in + reboot before the next heartbeat.
     */
    var safetyOverdueContactSeq: Long?
        get() = null
        set(_) = Unit

    /**
     * Atomically persists (or clears when [sinceMs] is null) both [safetyOverdueSinceMs] and
     * [safetyOverdueContactSeq] in a single synchronous commit so an interrupted write can never leave
     * an overdue timestamp without its contact sequence.
     */
    fun setSafetyOverdue(sinceMs: Long?, contactSeq: Long?) {
        safetyOverdueSinceMs = sinceMs
        safetyOverdueContactSeq = if (sinceMs == null) null else contactSeq
    }
}

/** Not persisted: for tests and devices without a store. */
open class InMemoryOfflineHealState : OfflineHealState {
    override var offSinceMs: Long? = null
    override var safetyOverdueSinceMs: Long? = null
    override var safetyOverdueContactSeq: Long? = null
}

/** [OfflineHealState] in SharedPreferences, one file per setting (commit, not apply: on disk before it returns). */
open class SharedPrefsOfflineHealState(private val prefs: SharedPreferences) : OfflineHealState {
    constructor(context: Context, file: String) :
        this(context.applicationContext.getSharedPreferences(file, Context.MODE_PRIVATE))

    override var offSinceMs: Long?
        get() = prefs.getLong(KEY_SINCE, -1L).takeIf { it >= 0 }
        set(v) { prefs.edit().putLong(KEY_SINCE, v ?: -1L).commit() }
    override var safetyOverdueSinceMs: Long?
        get() = prefs.getLong(KEY_SAFETY_OVERDUE_SINCE, -1L).takeIf { it >= 0 }
        set(v) { prefs.edit().putLong(KEY_SAFETY_OVERDUE_SINCE, v ?: -1L).commit() }
    override var safetyOverdueContactSeq: Long?
        get() = prefs.getLong(KEY_SAFETY_OVERDUE_SEQ, -1L).takeIf { it >= 0 }
        set(v) { prefs.edit().putLong(KEY_SAFETY_OVERDUE_SEQ, v ?: -1L).commit() }

    override fun setSafetyOverdue(sinceMs: Long?, contactSeq: Long?) {
        prefs.edit()
            .putLong(KEY_SAFETY_OVERDUE_SINCE, sinceMs ?: -1L)
            .putLong(KEY_SAFETY_OVERDUE_SEQ, if (sinceMs == null) -1L else (contactSeq ?: -1L))
            .commit()
    }

    internal companion object {
        const val KEY_SINCE = "offSince"
        const val KEY_SAFETY_OVERDUE_SINCE = "safetyOverdueSince"
        const val KEY_SAFETY_OVERDUE_SEQ = "safetyOverdueSeq"
    }
}

/**
 * Decides when a setting that may be what keeps the device from its server is undone: Wi-Fi off by policy
 * ([com.mdmesh.policy.wifi.WifiRadioPolicy.selfHeal]) and a strict Private DNS host
 * ([com.mdmesh.policy.privatedns.PrivateDnsControl.selfHeal]). Due once the device has not reached the server for
 * [AFTER_MS] since the setting came into force. Under a connectivity schedule, closed hours don't count, unless the
 * 24 h safety contact is overdue.
 */
class OfflineHeal(private val state: OfflineHealState) {

    /**
     * @param offSince since when the setting has been in force, or null when it isn't (never due).
     * @param lastCheckInOkMs when the last check-in succeeded (wall clock), null when never.
     * @param schedule active connectivity schedule context, or null when unscheduled.
     */
    fun isDue(now: Long, offSince: Long?, lastCheckInOkMs: Long?, schedule: ScheduleSelfHealContext?): Boolean {
        // Always clear any stale safetyOverdue state when confirmed not overdue (or unscheduled),
        // even when offSince == null. Preserve untouched when schedule.safetyOverdue == null (unknown/Loading).
        if (schedule == null || schedule.safetyOverdue == false) clearSafetyOverdue()
        return offSince != null && isOverdue(now, offSince, lastCheckInOkMs?.takeIf { it <= now }, schedule)
    }

    /**
     * The stored [OfflineHealState.offSinceMs]. When the clock went back, restarts from [now] rather than wait for the
     * old time to come round again.
     */
    fun storedSince(now: Long): Long? = state.offSinceMs?.let { since ->
        if (now < since) now.also { state.offSinceMs = it } else since
    }

    /** The setting is no longer in force: nothing to heal any more. */
    fun clear() {
        if (state.offSinceMs != null) state.offSinceMs = null
        clearSafetyOverdue()
    }

    fun clearSafetyOverdue() {
        if (state.safetyOverdueSinceMs != null || state.safetyOverdueContactSeq != null) {
            state.setSafetyOverdue(sinceMs = null, contactSeq = null)
        }
    }

    private fun isOverdue(
        now: Long,
        offSince: Long,
        validLastSuccess: Long?,
        schedule: ScheduleSelfHealContext?,
    ): Boolean = if (schedule == null) {
        now - maxOf(offSince, validLastSuccess ?: 0L) >= AFTER_MS
    } else {
        val overdueSince = resolveOverdueSince(now, schedule)
        val overdueDue = overdueSince != null && now - maxOf(offSince, overdueSince) >= AFTER_MS
        if (!schedule.effectiveOpen) {
            overdueDue
        } else {
            val validOpenAt = schedule.currentEffectiveOpenAtMs?.takeIf { it <= now } ?: 0L
            val openBaseline = maxOf(offSince, validLastSuccess ?: 0L, validOpenAt)
            overdueDue || now - openBaseline >= AFTER_MS
        }
    }

    /**
     * Resolves the durable overdue timestamp:
     * - `null` (Loading/unknown) or `false` (already cleared above): returns null without mutating state.
     * - `true`: starts once on the first overdue heartbeat, or resets to `now` when `acceptedContactSeq`
     *   advanced (meaning a genuine accepted check-in succeeded since the previous overdue episode began,
     *   even if the device rebooted before the next heartbeat); otherwise preserves the existing timestamp
     *   across heartbeats and wall-clock rollbacks.
     */
    private fun resolveOverdueSince(now: Long, schedule: ScheduleSelfHealContext): Long? {
        if (schedule.safetyOverdue != true) return null
        val currentSeq = schedule.acceptedContactSeq
        val storedSeq = state.safetyOverdueContactSeq
        val existing = state.safetyOverdueSinceMs
        val contactAdvanced = currentSeq != null && storedSeq != null && currentSeq != storedSeq
        val untaggedAfterContact = storedSeq == null && currentSeq != null && currentSeq > 0L
        return if (existing == null || contactAdvanced || untaggedAfterContact) {
            state.setSafetyOverdue(sinceMs = now, contactSeq = currentSeq)
            now
        } else {
            val clamped = if (now < existing) now else existing
            if (clamped != existing || (storedSeq == null && currentSeq != null)) {
                state.setSafetyOverdue(sinceMs = clamped, contactSeq = currentSeq ?: storedSeq)
            }
            clamped
        }
    }

    companion object {
        /**
         * About three heartbeats (10 minutes each, and they fire late on an idle device), so one late heartbeat never
         * heals.
         */
        const val AFTER_MS: Long = 30L * 60L * 1000L
    }
}
