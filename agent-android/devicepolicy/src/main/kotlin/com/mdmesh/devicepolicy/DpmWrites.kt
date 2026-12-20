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
@Suppress("TooManyFunctions") // One small function per setting.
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

    // A null admin reads the value in force from every admin. Android 14 reads a Device Owner's own block as false
    // (it reads the admin's local policy, and a Device Owner's is global): a block is then always written, and an
    // allow still needs the value in force to be off, so the misread never skips a write it needed.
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

    /** The configured-networks lockdown, which exists from API 30; below that this does nothing. */
    fun networksLockdown(locked: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            write({ dpm.hasLockdownAdminConfiguredNetworks(admin) == locked }) {
                dpm.setConfiguredNetworksLockdownState(admin, locked)
            }
        }
    }

    /** Fixes [pkg]'s [permission] at [state], or lets it go with DEFAULT. False when Android refuses (a skip: true). */
    fun grantState(pkg: String, permission: String, state: Int): Boolean {
        var done = true
        write({ dpm.getPermissionGrantState(admin, pkg, permission) == state }) {
            done = dpm.setPermissionGrantState(admin, pkg, permission, state)
        }
        return done
    }

    /**
     * Hides or shows [pkg], and returns whether it now reads back as asked. Always writes, with no read first: Android
     * reports a package that isn't installed as hidden, so a read can't tell "already hidden" from "missing". The
     * setter's own result is false when nothing changed, so it is ignored.
     */
    fun applicationHidden(pkg: String, hidden: Boolean): Boolean {
        dpm.setApplicationHidden(admin, pkg, hidden)
        return dpm.isApplicationHidden(admin, pkg) == hidden
    }

    /**
     * Suspends or unsuspends [pkg] for our admin, and returns whether Android took it (nothing came back refused).
     * Always writes, with no read first: `isPackageSuspended` also sees other suspenders' (Digital Wellbeing).
     */
    fun packageSuspended(pkg: String, suspended: Boolean): Boolean =
        dpm.setPackagesSuspended(admin, arrayOf(pkg), suspended).isEmpty()

    /** The lock-task allowlist, in any order. API 24–25 can't read it back, so they always write. */
    fun lockTaskPackages(packages: Array<String>) =
        write({
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                dpm.getLockTaskPackages(admin).toSet() == packages.toSet()
        }) { dpm.setLockTaskPackages(admin, packages) }

    /**
     * Lock-task features exist from API 28; below that this does nothing. From Android 14, with an empty allowlist
     * there is no lock-task policy and the features read GLOBAL_ACTIONS, which is also what Android enforces then: a
     * NONE is written again, and a skip is never wrong. Entering sets the allowlist first.
     */
    fun lockTaskFeatures(features: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            write({ dpm.getLockTaskFeatures(admin) == features }) { dpm.setLockTaskFeatures(admin, features) }
        }
    }

    /**
     * Leaving lock task always writes: a wrong read here would keep the kiosk allowlisted, and its HOME would lock
     * the screen again. The allowlist empties, [ownPackage]'s HOME claim goes, then the features reset, in the order
     * the agent has always used.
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
        /**
         * The levels where the app's DpmReadBackTest passed on a Device Owner emulator: 30, 33, 34, 35 and 36, with 31
         * and 32 between two passing levels on the same code. A level is added only once that test passes on it
         * (24–29 haven't run). It trusts SDK_INT alone: later updates and device makers' builds weren't tested.
         */
        val VERIFIED_LEVELS: Set<Int> = (30..36).toSet()
    }
}
