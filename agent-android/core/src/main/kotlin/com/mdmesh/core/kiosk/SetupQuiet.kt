package com.mdmesh.core.kiosk

import android.content.SharedPreferences
import android.os.UserManager
import android.util.Log
import com.mdmesh.policy.RestrictionAccess

/**
 * Crash dialogs held back while the setup wizard finishes after enrollment hid an OEM's setup app
 * ([EnrollmentHiddenApps]): the wizard can crash when it next loads that app's part of its script (seen on a Lenovo
 * TB311XU), and its "has stopped" dialog would wait for the person enrolling. `DISALLOW_SYSTEM_ERROR_DIALOGS` closes a
 * crashed app as if "Close app" were tapped.
 *
 * Lifted once setup completes, or at the [SetupWait] cap if it never does (with or without a kiosk), so crashes are
 * reported as usual afterwards. Kept in [prefs]: [resume], at every process start and heartbeat, lifts it when due,
 * and a lift that fails is tried again there. Only a hold set here is lifted: one already in force stays.
 */
class SetupQuiet(
    private val prefs: SharedPreferences,
    private val restrictions: RestrictionAccess,
    private val setupComplete: () -> Boolean,
    bootCount: () -> Long,
    elapsed: () -> Long,
) {
    private val wait = SetupWait(SharedPrefsSetupWaitStore(prefs), bootCount, elapsed)

    /** Holds crash dialogs back until setup completes; again on a retry, while Device-Owner status may lag. */
    @Synchronized
    fun hold() {
        if (!held()) {
            if (setupComplete() || runCatching { restrictions.holdsRestriction(KEY) }.getOrDefault(true)) return
            runCatching { restrictions.addRestriction(KEY) }.onFailure { return }
            prefs.edit().putBoolean(KEY_HELD, true).commit()
        }
        wait.check()
    }

    /** Lifts the hold once setup completed or the cap passed. */
    @Synchronized
    fun resume() {
        if (held() && (setupComplete() || wait.check() == 0L)) lift()
    }

    /** Lifts the hold now: nothing was hidden, or it is due. */
    @Synchronized
    fun lift() {
        if (!held()) return
        runCatching { restrictions.clearRestriction(KEY) }
            .onFailure { Log.w(TAG, "crash dialogs still held back: $it"); return }
        wait.end()
        prefs.edit().remove(KEY_HELD).commit()
    }

    private fun held() = prefs.getBoolean(KEY_HELD, false)

    companion object {
        /** Its own file: the clock's keys are [SetupWait]'s, as in the kiosk's wait. */
        const val PREFS = "setup_quiet"
        private const val TAG = "SetupQuiet"
        private const val KEY = UserManager.DISALLOW_SYSTEM_ERROR_DIALOGS
        private const val KEY_HELD = "held"
    }
}
