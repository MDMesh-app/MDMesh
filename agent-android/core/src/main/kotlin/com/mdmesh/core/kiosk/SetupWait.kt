package com.mdmesh.core.kiosk

import android.content.SharedPreferences

/**
 * How long a configuration's kiosk has waited for the setup wizard ([UserSetup]), so the wait ends even if setup never
 * reports finished: after [CAP_MS] in all, or at the [MAX_REBOOTS]th reboot since the first wait, whichever is first.
 * Otherwise a wizard that never finishes, or a device rebooted again and again, would keep the device out of its
 * kiosk for good.
 *
 * Time is uptime ([elapsed]), never the wall clock: the wizard's date page moves that. This boot counts from the first
 * wait; a later boot (BOOT_COUNT changed, or uptime gone backwards) counts from its start, as the wizard shows from
 * boot. The time between the last [check] of a boot and its end isn't seen, which the reboot limit bounds.
 *
 * Reboots: [bootCount] (Settings.Global.BOOT_COUNT) now less at the first wait, when both could be read; it counts
 * every boot, also one with no check. Otherwise the new boots seen at checks.
 *
 * [check] and [end] run one at a time: an apply, a process start, the heartbeat and the setup observer all call them.
 */
class SetupWait(
    private val store: SetupWaitStore,
    private val bootCount: () -> Long,
    private val elapsed: () -> Long,
) {
    /** Records this check and returns how much longer the kiosk waits, in ms; 0: no longer. */
    @Synchronized
    fun check(): Long {
        val now = elapsed()
        val count = bootCount()
        val last = store.load()
        val clock = when {
            last == null -> SetupWaitStore.Clock(count, count, reboots = 0, waitedMs = 0, since = now, seen = now)
            now < last.seen || (count > 0 && last.bootCount > 0 && count != last.bootCount) -> last.copy(
                bootCount = count,
                reboots = last.reboots + 1,
                waitedMs = last.waitedMs + (last.seen - last.since),
                since = 0,
                seen = now,
            )
            else -> last.copy(bootCount = if (count > 0) count else last.bootCount, seen = now)
        }
        store.save(clock)
        return left(clock, count)
    }

    /**
     * No wait any more: the next one starts from nothing. Unless [overToo] is false and this one reached its cap: the
     * kiosk entered over the wizard then, and enters at once again (after a reboot, say) until setup finishes.
     */
    @Synchronized
    fun end(overToo: Boolean = true) {
        val clock = store.load() ?: return
        if (overToo || left(clock, bootCount()) > 0) store.clear()
    }

    private fun left(clock: SetupWaitStore.Clock, count: Long): Long {
        val counted = count > 0 && clock.firstBootCount > 0
        val reboots = if (counted) count - clock.firstBootCount else clock.reboots.toLong()
        if (reboots >= MAX_REBOOTS) return 0
        return (CAP_MS - clock.waitedMs - (clock.seen - clock.since)).coerceAtLeast(0)
    }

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
     * @param firstBootCount BOOT_COUNT at the first wait, 0 when it couldn't be read
     * @param bootCount BOOT_COUNT at the last check it could be read, else 0
     * @param reboots new boots seen at checks since the first wait
     * @param waitedMs time waited in earlier boots
     * @param since uptime this boot's waiting is counted from
     * @param seen uptime at the last check
     */
    data class Clock(
        val firstBootCount: Long,
        val bootCount: Long,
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
            firstBootCount = prefs.getLong(KEY_FIRST_BOOT_COUNT, 0),
            bootCount = prefs.getLong(KEY_BOOT_COUNT, 0),
            reboots = prefs.getInt(KEY_REBOOTS, 0),
            waitedMs = prefs.getLong(KEY_WAITED, 0),
            since = prefs.getLong(KEY_SINCE, 0),
            seen = prefs.getLong(KEY_SEEN, 0),
        )
    }

    override fun save(clock: SetupWaitStore.Clock) {
        prefs.edit()
            .putLong(KEY_FIRST_BOOT_COUNT, clock.firstBootCount)
            .putLong(KEY_BOOT_COUNT, clock.bootCount)
            .putInt(KEY_REBOOTS, clock.reboots)
            .putLong(KEY_WAITED, clock.waitedMs)
            .putLong(KEY_SINCE, clock.since)
            .putLong(KEY_SEEN, clock.seen)
            .commit()
    }

    override fun clear() {
        if (!prefs.contains(KEY_SEEN)) return
        val edit = prefs.edit()
        for (key in listOf(KEY_FIRST_BOOT_COUNT, KEY_BOOT_COUNT, KEY_REBOOTS, KEY_WAITED, KEY_SINCE, KEY_SEEN)) {
            edit.remove(key)
        }
        edit.commit()
    }

    private companion object {
        const val KEY_FIRST_BOOT_COUNT = "wait_first_boot_count"
        const val KEY_BOOT_COUNT = "wait_boot_count"
        const val KEY_REBOOTS = "wait_reboots"
        const val KEY_WAITED = "wait_waited_ms"
        const val KEY_SINCE = "wait_since"
        const val KEY_SEEN = "wait_seen"
    }
}
