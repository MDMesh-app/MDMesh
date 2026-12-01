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
 * and its end isn't seen, which the reboot limit bounds. A new boot is a new [bootId] or uptime going backwards.
 */
class SetupWait(
    private val store: SetupWaitStore,
    private val bootId: () -> Long,
    private val elapsed: () -> Long,
) {
    /** Records this check and returns how much longer the kiosk waits, in ms; 0: no longer. */
    fun check(): Long {
        val now = elapsed()
        val boot = bootId()
        val last = store.load()
        val clock = when {
            last == null -> SetupWaitStore.Clock(boot = boot, reboots = 0, waitedMs = 0, since = now, seen = now)
            boot != last.boot || now < last.seen -> SetupWaitStore.Clock(
                boot = boot,
                // One reboot, or all of them when both are boot counts; a boot id that went down counts as one.
                reboots = last.reboots + (boot - last.boot).coerceIn(1, MAX_REBOOTS.toLong()).toInt(),
                waitedMs = last.waitedMs + (last.seen - last.since),
                since = 0,
                seen = now,
            )
            else -> last.copy(seen = now)
        }
        store.save(clock)
        if (clock.reboots >= MAX_REBOOTS) return 0
        return (CAP_MS - clock.waitedMs - (clock.seen - clock.since)).coerceAtLeast(0)
    }

    /** Setup finished: the next wait, after a factory reset, starts from nothing. */
    fun end() = store.clear()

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
     * @param boot the boot id last seen
     * @param reboots reboots counted since the first wait
     * @param waitedMs time waited in earlier boots
     * @param since uptime this boot's waiting is counted from
     * @param seen uptime at the last check
     */
    data class Clock(val boot: Long, val reboots: Int, val waitedMs: Long, val since: Long, val seen: Long)

    fun load(): Clock?
    fun save(clock: Clock)
    fun clear()
}

/** [SetupWaitStore] in [prefs], next to [AndroidUserSetup]'s waiting flag. */
class SharedPrefsSetupWaitStore(private val prefs: SharedPreferences) : SetupWaitStore {
    override fun load(): SetupWaitStore.Clock? {
        if (!prefs.contains(KEY_BOOT)) return null
        return SetupWaitStore.Clock(
            boot = prefs.getLong(KEY_BOOT, 0),
            reboots = prefs.getInt(KEY_REBOOTS, 0),
            waitedMs = prefs.getLong(KEY_WAITED, 0),
            since = prefs.getLong(KEY_SINCE, 0),
            seen = prefs.getLong(KEY_SEEN, 0),
        )
    }

    override fun save(clock: SetupWaitStore.Clock) {
        prefs.edit()
            .putLong(KEY_BOOT, clock.boot)
            .putInt(KEY_REBOOTS, clock.reboots)
            .putLong(KEY_WAITED, clock.waitedMs)
            .putLong(KEY_SINCE, clock.since)
            .putLong(KEY_SEEN, clock.seen)
            .commit()
    }

    override fun clear() {
        if (!prefs.contains(KEY_BOOT)) return
        prefs.edit().remove(KEY_BOOT).remove(KEY_REBOOTS).remove(KEY_WAITED).remove(KEY_SINCE).remove(KEY_SEEN).commit()
    }

    private companion object {
        const val KEY_BOOT = "wait_boot"
        const val KEY_REBOOTS = "wait_reboots"
        const val KEY_WAITED = "wait_waited_ms"
        const val KEY_SINCE = "wait_since"
        const val KEY_SEEN = "wait_seen"
    }
}
