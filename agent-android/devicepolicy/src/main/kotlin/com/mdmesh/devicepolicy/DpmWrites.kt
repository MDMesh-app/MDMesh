package com.mdmesh.devicepolicy

import android.annotation.TargetApi
import android.app.admin.DevicePolicyManager
import android.app.admin.SystemUpdatePolicy
import android.content.ComponentName
import android.os.Build
import android.os.UserManager
import android.provider.Settings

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
// One function per gated DevicePolicyManager setter, enforced as the sole caller by config/detekt/dpm-writes.yml.
@Suppress("TooManyFunctions")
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

    /**
     * Hide ([disabled] = true) or restore the status bar. Android exposes no getter for this flag, so every call
     * writes directly and returns whether Android accepted it.
     */
    fun statusBarDisabled(disabled: Boolean): Boolean = dpm.setStatusBarDisabled(admin, disabled)

    /**
     * Sets or clears ([policy] = null) the Device Owner system update policy. [SystemUpdatePolicy] does not override
     * `equals`, so readback compares policy type, install window, and (API 28+) freeze periods structurally.
     */
    fun systemUpdatePolicy(policy: SystemUpdatePolicy?) {
        write({ sameSystemUpdatePolicy(dpm.systemUpdatePolicy, policy) }) {
            dpm.setSystemUpdatePolicy(admin, policy)
        }
    }

    private fun sameSystemUpdatePolicy(current: SystemUpdatePolicy?, desired: SystemUpdatePolicy?): Boolean =
        when {
            current == null || desired == null -> current == null && desired == null
            current.policyType != desired.policyType -> false
            current.policyType == SystemUpdatePolicy.TYPE_INSTALL_WINDOWED &&
                (current.installWindowStart != desired.installWindowStart ||
                    current.installWindowEnd != desired.installWindowEnd) -> false
            else -> Build.VERSION.SDK_INT < Build.VERSION_CODES.P ||
                Api28SystemUpdate.freezePairs(current) == Api28SystemUpdate.freezePairs(desired)
        }

    /**
     * Writes a Device-Owner global setting ([DevicePolicyManager.setGlobalSetting]). Android exposes no DPM getter
     * (settings are read through ContentResolver), so every call writes directly.
     */
    fun globalSetting(setting: String, value: String) {
        dpm.setGlobalSetting(admin, setting, value)
    }

    /**
     * Sets or clears ([name] = null) the organization name shown in Android management banners
     * (Device Owner API 26+).
     */
    fun organizationName(name: String?) {
        write({ dpm.getOrganizationName(admin)?.toString() == name }) {
            dpm.setOrganizationName(admin, name)
        }
    }

    /** Sets or clears ([text] = null) the Device Owner lock-screen notice (API 24+). */
    fun lockScreenInfo(text: String?) {
        write({ dpm.deviceOwnerLockScreenInfo?.toString() == text }) {
            dpm.setDeviceOwnerLockScreenInfo(admin, text)
        }
    }

    /** Sets or clears ([text] = null) the short support message shown on admin-blocked settings (API 24+). */
    fun shortSupportMessage(text: String?) {
        write({ dpm.getShortSupportMessage(admin)?.toString() == text }) {
            dpm.setShortSupportMessage(admin, text)
        }
    }

    /** Sets or clears ([text] = null) the long support message shown in Device Admin details (API 24+). */
    fun longSupportMessage(text: String?) {
        write({ dpm.getLongSupportMessage(admin)?.toString() == text }) {
            dpm.setLongSupportMessage(admin, text)
        }
    }

    /**
     * Enables or disables USB data signaling (API 31+, requires USB HAL 1.3). Below API 31 this does nothing.
     */
    fun usbDataSignalingEnabled(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            write({ dpm.isUsbDataSignalingEnabled() == enabled }) {
                dpm.setUsbDataSignalingEnabled(enabled)
            }
        }
    }

    /**
     * Disable ([disabled] = true) or re-enable the keyguard (lock screen). Android exposes no getter for this flag, so
     * every call writes directly and returns whether Android accepted it (returns false when a secure screen lock is
     * configured and [disabled] is true).
     */
    fun keyguardDisabled(disabled: Boolean): Boolean = dpm.setKeyguardDisabled(admin, disabled)

    /**
     * Writes a Device-Owner system setting ([DevicePolicyManager.setSystemSetting], API 28+). Below API 28 this is a
     * no-op; callers gate on API level before invoking.
     */
    fun systemSetting(setting: String, value: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Api28SystemSettings.setSystemSetting(dpm, admin, setting, value)
        }
    }

    /**
     * Sets the device timezone via [DevicePolicyManager.setTimeZone] (API 28+). Returns `false` below API 28 or when
     * Android rejects the timezone ID.
     */
    fun timeZone(timeZone: String): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Api28SystemSettings.setTimeZone(dpm, admin, timeZone)
        } else {
            false
        }

    /**
     * Enables or disables automatic network time. On API 30+ uses [DevicePolicyManager.setAutoTimeEnabled] with
     * readback skip via [DevicePolicyManager.getAutoTimeEnabled]; on API 24–29 writes [Settings.Global.AUTO_TIME].
     */
    fun autoTime(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            write({ Api30AutoTime.getAutoTimeEnabled(dpm, admin) == enabled }) {
                Api30AutoTime.setAutoTimeEnabled(dpm, admin, enabled)
            }
        } else {
            @Suppress("DEPRECATION")
            dpm.setGlobalSetting(admin, Settings.Global.AUTO_TIME, if (enabled) "1" else "0")
        }
    }

    /**
     * Enables or disables automatic network time zone. On API 30+ uses [DevicePolicyManager.setAutoTimeZoneEnabled]
     * with readback skip via [DevicePolicyManager.getAutoTimeZoneEnabled]; on API 24–29 writes
     * [Settings.Global.AUTO_TIME_ZONE].
     */
    fun autoTimeZone(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            write({ Api30AutoTime.getAutoTimeZoneEnabled(dpm, admin) == enabled }) {
                Api30AutoTime.setAutoTimeZoneEnabled(dpm, admin, enabled)
            }
        } else {
            @Suppress("DEPRECATION")
            dpm.setGlobalSetting(admin, Settings.Global.AUTO_TIME_ZONE, if (enabled) "1" else "0")
        }
    }

    /**
     * Sets the required screen-lock password complexity (API 31+). Below API 31 this does nothing.
     */
    fun requiredPasswordComplexity(complexity: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            write({ dpm.requiredPasswordComplexity == complexity }) {
                dpm.setRequiredPasswordComplexity(complexity)
            }
        }
    }

    /**
     * Sets the maximum time to lock in milliseconds (`0L` = no limit, API 24+).
     */
    fun maximumTimeToLock(timeMs: Long) {
        write({ dpm.getMaximumTimeToLock(admin) == timeMs }) {
            dpm.setMaximumTimeToLock(admin, timeMs)
        }
    }

    /**
     * Sets global Private DNS to opportunistic mode (API 29+) and returns the framework status code.
     */
    fun globalPrivateDnsModeOpportunistic(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return DevicePolicyManager.PRIVATE_DNS_SET_ERROR_FAILURE_SETTING
        }
        var status = DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
        write({ dpm.getGlobalPrivateDnsMode(admin) == DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC }) {
            status = dpm.setGlobalPrivateDnsModeOpportunistic(admin)
        }
        return status
    }

    /**
     * Sets global Private DNS to a specified DNS-over-TLS hostname (API 29+) and returns the framework status code.
     */
    fun globalPrivateDnsModeSpecifiedHost(host: String): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return DevicePolicyManager.PRIVATE_DNS_SET_ERROR_FAILURE_SETTING
        }
        var status = DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
        write({
            dpm.getGlobalPrivateDnsMode(admin) == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME &&
                dpm.getGlobalPrivateDnsHost(admin)?.equals(host, ignoreCase = true) == true
        }) {
            status = dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, host)
        }
        return status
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

/** Isolated API 28+ reader so API 24-27 runtimes never load FreezePeriod or java.time.MonthDay. */
@TargetApi(Build.VERSION_CODES.P)
private object Api28SystemUpdate {
    private const val FEB = 2
    private const val FEB_LEAP_DAY = 29
    private const val FEB_NON_LEAP_DAY = 28

    fun freezePairs(policy: SystemUpdatePolicy): Set<Pair<Pair<Int, Int>, Pair<Int, Int>>> =
        policy.freezePeriods.map { fp ->
            canonical(fp.start.monthValue, fp.start.dayOfMonth) to canonical(fp.end.monthValue, fp.end.dayOfMonth)
        }.toSet()

    private fun canonical(month: Int, day: Int): Pair<Int, Int> =
        if (month == FEB && day == FEB_LEAP_DAY) FEB to FEB_NON_LEAP_DAY else month to day
}

/** Isolated API 28+ DevicePolicyManager setters so API 24–27 runtimes never verify against missing methods. */
@TargetApi(Build.VERSION_CODES.P)
private object Api28SystemSettings {
    fun setSystemSetting(dpm: DevicePolicyManager, admin: ComponentName, setting: String, value: String) {
        dpm.setSystemSetting(admin, setting, value)
    }

    fun setTimeZone(dpm: DevicePolicyManager, admin: ComponentName, timeZone: String): Boolean =
        dpm.setTimeZone(admin, timeZone)
}

/** Isolated API 30+ automatic time helpers so API 24–29 runtimes never verify against missing methods. */
@TargetApi(Build.VERSION_CODES.R)
private object Api30AutoTime {
    fun getAutoTimeEnabled(dpm: DevicePolicyManager, admin: ComponentName): Boolean = dpm.getAutoTimeEnabled(admin)

    fun setAutoTimeEnabled(dpm: DevicePolicyManager, admin: ComponentName, enabled: Boolean) {
        dpm.setAutoTimeEnabled(admin, enabled)
    }

    fun getAutoTimeZoneEnabled(dpm: DevicePolicyManager, admin: ComponentName): Boolean =
        dpm.getAutoTimeZoneEnabled(admin)

    fun setAutoTimeZoneEnabled(dpm: DevicePolicyManager, admin: ComponentName, enabled: Boolean) {
        dpm.setAutoTimeZoneEnabled(admin, enabled)
    }
}
