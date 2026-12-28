package com.mdmesh.kiosk

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.IntentFilter
import android.os.Build
import android.os.UserManager
import com.mdmesh.devicepolicy.DpmWrites

/**
 * Real [KioskController] backed by the native lock-task APIs.
 *
 * Writes through [DpmWrites] (no `DpmHandle`: `:kiosk` doesn't depend on `:policy`), which
 * skips a value already set. The agent's own package is kept on the allowlist so the kiosk
 * launcher can run, and scopes the persistent-HOME claim.
 *
 * SDK floors:
 * - lock-task allowlisting / persistent HOME: API 21 (module minSdk is 24, so always met).
 * - [DevicePolicyManager.setLockTaskFeatures]: API 28 (P), guarded in [DpmWrites].
 *
 * Every entry point checks [DevicePolicyManager.isDeviceOwnerApp] first and returns
 * [KioskResult.Unsupported] when the agent is not the Device Owner. Framework calls
 * are wrapped so a [SecurityException] (or any throwable) becomes
 * [KioskResult.Failed] rather than propagating.
 */
class LockTaskKioskController(private val writes: DpmWrites) : KioskController {
    private val dpm = writes.dpm
    private val admin = writes.admin

    override fun enter(homeComponent: ComponentName, allowedPackages: List<String>, features: Int): KioskResult {
        val ownPackage = homeComponent.packageName
        if (!dpm.isDeviceOwnerApp(ownPackage)) return KioskResult.Unsupported
        return runGuarded {
            // Own package must stay allowlisted so the kiosk launcher can run.
            val allowlist = (allowedPackages + ownPackage).distinct().toTypedArray()
            writes.lockTaskPackages(allowlist)
            writes.lockTaskFeatures(features)
        }
    }

    override fun claimHome(homeComponent: ComponentName): KioskResult {
        if (!dpm.isDeviceOwnerApp(homeComponent.packageName)) return KioskResult.Unsupported
        return runGuarded {
            val homeFilter = IntentFilter(android.content.Intent.ACTION_MAIN).apply {
                addCategory(android.content.Intent.CATEGORY_HOME)
                addCategory(android.content.Intent.CATEGORY_DEFAULT)
            }
            dpm.addPersistentPreferredActivity(admin, homeFilter, homeComponent)
        }
    }

    /**
     * [exit] needs the agent's own package to release the persistent-HOME claim.
     * Resolve it from the admin component, which is always in the agent's package.
     */
    override fun exit(): KioskResult {
        val ownPackage = admin.packageName
        if (!dpm.isDeviceOwnerApp(ownPackage)) return KioskResult.Unsupported
        return runGuarded {
            writes.clearLockTask(ownPackage)
        }
    }

    override fun setVolumeLocked(locked: Boolean): KioskResult {
        if (!dpm.isDeviceOwnerApp(admin.packageName)) return KioskResult.Unsupported
        return runGuarded {
            writes.restriction(UserManager.DISALLOW_ADJUST_VOLUME, locked)
        }
    }

    override fun setSafeModeBlocked(blocked: Boolean): KioskResult {
        if (!dpm.isDeviceOwnerApp(admin.packageName)) return KioskResult.Unsupported
        return runGuarded {
            writes.restriction(UserManager.DISALLOW_SAFE_BOOT, blocked)
        }
    }

    override fun setStatusBarDisabled(disabled: Boolean): KioskResult {
        if (!dpm.isDeviceOwnerApp(admin.packageName)) return KioskResult.Unsupported
        return runGuarded {
            check(writes.statusBarDisabled(disabled)) { "setStatusBarDisabled($disabled) refused" }
        }
    }

    override fun isLocked(context: Context): Boolean = LockTask.locked(context)

    // Any failure, the Device Owner check's included, is unknown (null), never "nothing allowed".
    override fun allowedPackages(): List<String>? = runCatching {
        when {
            !dpm.isDeviceOwnerApp(admin.packageName) -> emptyList()
            // getLockTaskPackages() was added in API 26 (O); on 24/25 the method doesn't exist.
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O -> emptyList()
            else -> dpm.getLockTaskPackages(admin).toList()
        }
    }.getOrNull()

    /** Run [block]; convert success to [KioskResult.Ok] and any throwable to [KioskResult.Failed]. */
    private inline fun runGuarded(block: () -> Unit): KioskResult =
        try {
            block()
            KioskResult.Ok
        } catch (t: Throwable) {
            KioskResult.Failed(t.message ?: t.javaClass.simpleName)
        }
}
