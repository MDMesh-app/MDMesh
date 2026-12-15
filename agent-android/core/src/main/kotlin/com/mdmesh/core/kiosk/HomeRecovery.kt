package com.mdmesh.core.kiosk

import android.content.Context
import android.os.UserManager
import com.mdmesh.core.apps.EssentialPackages

/**
 * The way back for the launchers [EnrollmentHiddenApps] hid. A launcher is hidden only if another was left at
 * enrollment, but one left then may turn itself off after setup, and the device would have no launcher. So the agent
 * keeps the launchers it hid, in prefs of their own that the hide's progress never clears, and [check] looks again
 * once setup is complete and the user unlocked: with no other system launcher left ([EssentialPackages.launcherLeft]),
 * it shows them again with [unhide] and tells the server through [report].
 */
class HomeRecovery(
    context: Context,
    private val setupComplete: () -> Boolean,
    private val unhide: (String) -> Unit,
    private val report: (String) -> Unit,
) {
    private val context = context.applicationContext
    private val packages = EssentialPackages(this.context)

    /** Opened on first use: before the user unlocks, this storage can't be read. */
    private val prefs by lazy { this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    /** Ask before hiding [pkg], and [remember] it once hidden. */
    fun isLauncher(pkg: String) = packages.isLauncher(pkg)

    fun remember(pkg: String) {
        prefs.edit().putString(KEY, (saved() + pkg).distinct().joinToString(",")).commit()
    }

    /**
     * At each process start and heartbeat. Not before the user unlocks: then only FallbackHome resolves, which would
     * read as no launcher left.
     */
    fun check() {
        val unlocked = context.getSystemService(UserManager::class.java)?.isUserUnlocked == true
        if (!unlocked || !setupComplete()) return
        synchronized(LOCK) {
            val saved = saved()
            if (saved.isEmpty() || packages.launcherLeft(saved)) return
            saved.forEach(unhide)
            report(saved.joinToString("; ") { "$it: no other launcher was left" })
            prefs.edit().remove(KEY).commit()
        }
    }

    private fun saved() = prefs.getString(KEY, null)?.split(',').orEmpty()

    companion object {
        const val PREFS = "enrollment_hidden_launchers"
        private const val KEY = "launchers"

        /** Process start and the heartbeat may check at once. */
        private val LOCK = Any()
    }
}
