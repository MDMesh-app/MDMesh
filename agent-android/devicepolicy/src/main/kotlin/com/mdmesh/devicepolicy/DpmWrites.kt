package com.mdmesh.devicepolicy

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.Build
import android.os.UserManager

/**
 * The [DevicePolicyManager] writes the agent can read back, in one place. Each write stores and syncs the device's
 * policy file, even when the value doesn't change, and on API 34+ it does so under the lock that starting lock task
 * also takes. So a setter here reads first and skips the write when the value is already in force: set by our admin
 * and, where the framework can say, from every source.
 *
 * It skips only on the API levels in [verifiedLevels], where a device test showed the getters read back what the
 * setters wrote. Everywhere else, and whenever a read throws, it writes. A setter throws what the framework throws:
 * callers keep their own error handling.
 */
class DpmWrites(
    val dpm: DevicePolicyManager,
    val admin: ComponentName,
    private val users: UserManager,
    private val verifiedLevels: Set<Int> = VERIFIED_LEVELS,
) {
    fun restriction(key: String, on: Boolean) =
        write({ dpm.getUserRestrictions(admin).getBoolean(key) == on && users.hasUserRestriction(key) == on }) {
            if (on) dpm.addUserRestriction(admin, key) else dpm.clearUserRestriction(admin, key)
        }

    // A null admin reads the value in force from every admin.
    fun cameraDisabled(disabled: Boolean) =
        write({ dpm.getCameraDisabled(admin) == disabled && dpm.getCameraDisabled(null) == disabled }) {
            dpm.setCameraDisabled(admin, disabled)
        }

    fun screenCaptureDisabled(disabled: Boolean) =
        write({ dpm.getScreenCaptureDisabled(admin) == disabled && dpm.getScreenCaptureDisabled(null) == disabled }) {
            dpm.setScreenCaptureDisabled(admin, disabled)
        }

    fun uninstallBlocked(pkg: String, blocked: Boolean) =
        write({ dpm.isUninstallBlocked(admin, pkg) == blocked }) { dpm.setUninstallBlocked(admin, pkg, blocked) }

    /** The lock-task allowlist, in any order. API 24–25 can't read it back, so they always write. */
    fun lockTaskPackages(packages: Array<String>) =
        write({
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                dpm.getLockTaskPackages(admin).toSet() == packages.toSet()
        }) { dpm.setLockTaskPackages(admin, packages) }

    /** Lock-task features exist from API 28; below that this does nothing. */
    fun lockTaskFeatures(features: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            write({ dpm.getLockTaskFeatures(admin) == features }) { dpm.setLockTaskFeatures(admin, features) }
        }
    }

    /**
     * Leaving lock task always writes: a wrong read here would keep the kiosk allowlisted, and its HOME would lock
     * the screen again. The allowlist empties, [ownPackage]'s HOME claim goes, then the features reset: resetting
     * them first would show HOME and the status bar while lock task is still on.
     */
    fun clearLockTask(ownPackage: String) {
        dpm.setLockTaskPackages(admin, emptyArray())
        dpm.clearPackagePersistentPreferredActivities(admin, ownPackage)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
        }
    }

    private inline fun write(isSet: () -> Boolean, set: () -> Unit) {
        if (Build.VERSION.SDK_INT in verifiedLevels && runCatching(isSet).getOrDefault(false)) return
        set()
    }

    companion object {
        /** None yet: a level is added only once the device test of every getter above passes on it. */
        val VERIFIED_LEVELS: Set<Int> = emptySet()
    }
}
