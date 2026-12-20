package com.mdmesh.policy

import android.content.Context
import android.os.Build
import com.mdmesh.policy.wifi.DpmHandle

/** Hiding and suspending apps by package name, used only by the additive `config.apply.appAccess` section. */
interface AppAccess {
    /** Whether this device can do it now: the agent is Device Owner (which arrives after the process started). */
    val supported: Boolean

    /** Whether [pkg] is installed, a hidden app included. */
    fun installed(pkg: String): Boolean

    fun isHidden(pkg: String): Boolean

    /** The setters return false when Android refused. */
    fun setHidden(pkg: String, hidden: Boolean): Boolean
    fun setSuspended(pkg: String, suspended: Boolean): Boolean

    companion object {
        /** Normally the package verifier, which Android won't let a Device Owner suspend. */
        const val PLAY_STORE = "com.android.vending"
    }
}

/** Safe fallback for JVM wiring and tests before the Device Owner implementation is supplied. */
object UnsupportedAppAccess : AppAccess {
    override val supported = false
    override fun installed(pkg: String) = false
    override fun isHidden(pkg: String) = false
    override fun setHidden(pkg: String, hidden: Boolean) = false
    override fun setSuspended(pkg: String, suspended: Boolean) = false
}

/** Android Device Owner implementation. */
class DeviceOwnerAppAccess(context: Context, private val handle: DpmHandle) : AppAccess {
    private val pm = context.packageManager

    override val supported: Boolean get() = handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun installed(pkg: String) = pm.installedInfo(pkg) != null

    override fun isHidden(pkg: String) = handle.dpm.isApplicationHidden(handle.admin, pkg)

    override fun setHidden(pkg: String, hidden: Boolean) =
        refusedAsFalse { handle.writes.applicationHidden(pkg, hidden) }

    override fun setSuspended(pkg: String, suspended: Boolean): Boolean {
        // Below Android 9 Android also refuses to unsuspend the verifier, so a suspension could never be undone.
        if (suspended && pkg == AppAccess.PLAY_STORE && Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return refusedAsFalse { handle.writes.packageSuspended(pkg, suspended) }
    }

    private inline fun refusedAsFalse(write: () -> Boolean): Boolean = try {
        write()
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}
