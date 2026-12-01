package com.mdmesh.core.kiosk

import android.content.SharedPreferences

/**
 * How long a configuration's kiosk has waited for the setup wizard ([UserSetup]), so the wait ends even if setup never
 * reports finished: after [CAP_MS] in all, or at the [MAX_REBOOTS]th reboot since the first wait, whichever is first.
 * Otherwise a wizard that never finishes, or a device rebooted again and again, would keep the device out of its
 * kiosk for good.
 *
 * Time is uptime ([elapsed]), never the wall clock: the wizard's date page moves that. This boot counts from the first
 * wait; a later boot counts from its start, as the wizard shows from boot. The time between the last [check] of a boot
 * and its end isn't seen, which the reboot limit bounds.
 *
 * Reboots: from [bootCount] (Settings.Global.BOOT_COUNT) when it was readable at both checks, which counts boots the
 * agent didn't see too. Otherwise one at most, from uptime going backwards or [agentBoots] (counted at
 * BOOT_COMPLETED) going up; BOOT_COUNT coming or going is no reboot by itself. A reboot seen by its uptime before
 * its count moved is recorded as counted, so the count moving later in the same boot isn't a second reboot.
 */
class SetupWait(
    private val store: SetupWaitStore,
    private val bootCount: () -> Long,
    private val agentBoots: () -> Long,
    private val elapsed: () -> Long,
) {
    /** Records this check and returns how much longer the kiosk waits, in ms; 0: no longer. */
    fun check(): Long {
        val now = elapsed()
        val count = bootCount()
        val agent = agentBoots()
        val last = store.load()
        val clock = when {
            last == null -> SetupWaitStore.Clock(count, agent, reboots = 0, waitedMs = 0, since = now, seen = now)
            else -> {
                val byUptime = now < last.seen
                val rebooted = when {
                    count > 0 && last.bootCount > 0 -> (count - last.bootCount).coerceAtLeast(0)
                    agent > last.agentBoots -> 1
                    else -> 0
                }.coerceAtLeast(if (byUptime) 1 else 0).coerceAtMost(MAX_REBOOTS.toLong()).toInt()
                SetupWaitStore.Clock(
                    bootCount = if (count > 0) seen(count, last.bootCount, byUptime) else 0,
                    agentBoots = seen(agent, last.agentBoots, byUptime),
                    reboots = last.reboots + rebooted,
                    waitedMs = if (rebooted > 0) last.waitedMs + (last.seen - last.since) else last.waitedMs,
                    since = if (rebooted > 0) 0 else last.since,
                    seen = now,
                )
            }
        }
        store.save(clock)
        if (clock.reboots >= MAX_REBOOTS) return 0
        return (CAP_MS - clock.waitedMs - (clock.seen - clock.since)).coerceAtLeast(0)
    }

    /** Setup finished: the next wait, after a factory reset, starts from nothing. */
    fun end() = store.clear()

    /**
     * A boot counter as recorded: what it reads, never lower than before, and one more than before when uptime shows a
     * reboot it hasn't counted yet (it moves to that later, in this same boot).
     */
    private fun seen(reads: Long, before: Long, byUptime: Boolean): Long =
        if (byUptime && reads <= before) before + 1 else maxOf(reads, before)

    companion object {
        /** Room for a system update and its reboot during the wizard, an estimated 10 to 30 minutes. */
        const val CAP_MS = 30 * 60 * 1000L

        /** Two reboots still wait (a wizard may reboot for an update); the third enters. */
        const val MAX_REBOOTS = 3
    }
}

/** Where [SetupWait] keeps its clock. Writes commit at once: the clock must survive the reboot it counts. */
interface SetupWaitStore {
    /**
     * @param bootCount BOOT_COUNT as recorded ([SetupWait.check]), 0 when it couldn't be read
     * @param agentBoots the agent's own boot count as recorded
     * @param reboots reboots counted since the first wait
     * @param waitedMs time waited in earlier boots
     * @param since uptime this boot's waiting is counted from
     * @param seen uptime at the last check
     */
    data class Clock(
        val bootCount: Long,
        val agentBoots: Long,
        val reboots: Int,
        val waitedMs: Long,
        val since: Long,
        val seen: Long,
    )

    fun load(): Clock?
    fun save(clock: Clock)
    fun clear()
}

/** [SetupWaitStore] in [prefs], next to [AndroidUserSetup]'s waiting flag. */
class SharedPrefsSetupWaitStore(private val prefs: SharedPreferences) : SetupWaitStore {
    override fun load(): SetupWaitStore.Clock? {
        if (!prefs.contains(KEY_SEEN)) return null
        return SetupWaitStore.Clock(
            bootCount = prefs.getLong(KEY_BOOT_COUNT, 0),
            agentBoots = prefs.getLong(KEY_AGENT_BOOTS, 0),
            reboots = prefs.getInt(KEY_REBOOTS, 0),
            waitedMs = prefs.getLong(KEY_WAITED, 0),
            since = prefs.getLong(KEY_SINCE, 0),
            seen = prefs.getLong(KEY_SEEN, 0),
        )
    }

    override fun save(clock: SetupWaitStore.Clock) {
        prefs.edit()
            .putLong(KEY_BOOT_COUNT, clock.bootCount)
            .putLong(KEY_AGENT_BOOTS, clock.agentBoots)
            .putInt(KEY_REBOOTS, clock.reboots)
            .putLong(KEY_WAITED, clock.waitedMs)
            .putLong(KEY_SINCE, clock.since)
            .putLong(KEY_SEEN, clock.seen)
            .commit()
    }

    override fun clear() {
        if (!prefs.contains(KEY_SEEN)) return
        val edit = prefs.edit()
        for (key in KEYS) edit.remove(key)
        edit.commit()
    }

    private companion object {
        val KEYS get() = listOf(KEY_BOOT_COUNT, KEY_AGENT_BOOTS, KEY_REBOOTS, KEY_WAITED, KEY_SINCE, KEY_SEEN)
        const val KEY_BOOT_COUNT = "wait_boot_count"
        const val KEY_AGENT_BOOTS = "wait_agent_boots"
        const val KEY_REBOOTS = "wait_reboots"
        const val KEY_WAITED = "wait_waited_ms"
        const val KEY_SINCE = "wait_since"
        const val KEY_SEEN = "wait_seen"
    }
}
