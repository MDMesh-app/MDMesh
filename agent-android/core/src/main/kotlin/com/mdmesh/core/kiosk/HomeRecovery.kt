package com.mdmesh.core.kiosk

import android.content.Context
import android.os.UserManager
import com.mdmesh.core.apps.EssentialPackages

/**
 * The way back for the launchers [EnrollmentHiddenApps] hid. A launcher is hidden only if another was left at
 * enrollment, but one left then may turn itself off after setup, and the device would have no launcher. So the agent
 * saves the launchers it is about to hide, in prefs of their own that the hide's progress never clears, and [check]
 * looks again once setup is complete and the user unlocked: with no other system launcher left
 * ([EssentialPackages.launcherLeft]), it shows them again with [unhide] and tells the server through [report].
 *
 * The agent's own kiosk HOME doesn't count as left: while the kiosk runs, its pinned HOME and lock task still win over
 * a launcher shown again, and leaving the kiosk then lands on that launcher, not on FallbackHome.
 */
class HomeRecovery(
    context: Context,
    private val setupComplete: () -> Boolean,
    private val isHidden: (String) -> Boolean,
    private val unhide: (String) -> Unit,
    private val report: (String) -> Unit,
) {
    private val context = context.applicationContext
    private val packages = EssentialPackages(this.context)

    /** Opened on first use: before the user unlocks, this storage can't be read. */
    private val prefs by lazy { this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    /**
     * Before any of [targets] is hidden: a hidden app has no HOME activity to find, and a process death may follow.
     * Returns the launchers among them if they couldn't be saved, to be left as they are.
     */
    fun rememberLaunchers(targets: Collection<String>): List<String> = synchronized(LOCK) {
        val launchers = targets.filter(packages::isLauncher)
        if (launchers.isEmpty() || save(saved() + launchers)) emptyList() else launchers
    }

    /**
     * At each process start and heartbeat. Not before the user unlocks: then only FallbackHome resolves, which would
     * read as no launcher left. One Android won't show again stays saved, to try again at the next check.
     */
    fun check() {
        val unlocked = context.getSystemService(UserManager::class.java)?.isUserUnlocked == true
        if (!unlocked || !setupComplete()) return
        synchronized(LOCK) {
            val saved = saved()
            val hidden = saved.filter(isHidden) // one whose hide failed is still on, so it counts as left
            if (hidden.isEmpty() || packages.launcherLeft(hidden)) return
            hidden.forEach(unhide)
            val shown = hidden.filterNot(isHidden)
            if (shown.isNotEmpty()) report(shown.joinToString("; ") { "$it: no other launcher was left" })
            save(saved - shown.toSet()) // not the rest of hidden: an enrollment retry may hide one in the meantime
        }
    }

    private fun saved() = prefs.getString(KEY, null)?.split(',').orEmpty()

    private fun save(launchers: List<String>): Boolean {
        val edit = prefs.edit()
        if (launchers.isEmpty()) edit.remove(KEY) else edit.putString(KEY, launchers.distinct().joinToString(","))
        return edit.commit()
    }

    companion object {
        const val PREFS = "enrollment_hidden_launchers"
        private const val KEY = "launchers"

        /** Process start, the heartbeat and the hide may get here at once. */
        private val LOCK = Any()
    }
}
