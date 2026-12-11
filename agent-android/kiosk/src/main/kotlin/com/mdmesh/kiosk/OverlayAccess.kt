package com.mdmesh.kiosk

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process

private const val SAW = Manifest.permission.SYSTEM_ALERT_WINDOW

/** What the kiosk guard reads of Display over other apps ([OverlayAccess] on a device). */
interface OverlayReads {
    fun grantedToAny(apps: Collection<String>): Boolean
    fun requestedByAny(apps: Collection<String>): Boolean

    /** Whether app ops applies `DISALLOW_CREATE_WINDOWS` now, blinding [grantedToAny] for all but priv-apps. */
    fun restricted(): Boolean

    object None : OverlayReads {
        override fun grantedToAny(apps: Collection<String>) = false
        override fun requestedByAny(apps: Collection<String>) = false
        override fun restricted() = false
    }
}

/**
 * Whether kiosk apps ask for, and were granted, Display over other apps. Read raw; while `DISALLOW_CREATE_WINDOWS`
 * applies, every read but a priv-app's says "ignored". Android 9 has no raw read: no app has access there.
 */
class OverlayAccess(private val context: Context) : OverlayReads {
    override fun grantedToAny(apps: Collection<String>): Boolean = apps.any(::granted)

    override fun requestedByAny(apps: Collection<String>): Boolean = apps.any(::requested)

    override fun restricted(): Boolean = mode(Process.myUid(), context.packageName) == AppOpsManager.MODE_IGNORED

    private fun requested(pkg: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS).requestedPermissions?.contains(SAW)
    }.getOrNull() == true

    private fun granted(pkg: String): Boolean = requested(pkg) && runCatching {
        val pm = context.packageManager
        when (mode(pm.getPackageUid(pkg, 0), pkg)) {
            AppOpsManager.MODE_ALLOWED -> true
            AppOpsManager.MODE_DEFAULT -> pm.checkPermission(SAW, pkg) == PackageManager.PERMISSION_GRANTED
            else -> false
        }
    }.getOrDefault(false)

    private fun mode(uid: Int, pkg: String): Int? = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        context.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpRawNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, uid, pkg)
    }.getOrNull()

    /**
     * Calls [onChange] with the app each change of overlay access names, on a binder thread, until closed; a
     * restriction's change names none (null).
     */
    fun watch(onChange: (String?) -> Unit): AutoCloseable {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val listener = AppOpsManager.OnOpChangedListener { _, pkg -> onChange(pkg) }
        runCatching { ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, null, listener) }
        return AutoCloseable { runCatching { ops.stopWatchingMode(listener) } }
    }
}

/**
 * Keeps a window's hide-overlays flag in step with the kiosk apps' overlay access: [hide] when there is a kiosk and
 * none of its apps has the access. While [start]ed it is set again on each change, the guard's lift and re-set of
 * its restriction included: a read is blind under the restriction, so the flag set before a lift is stale after it.
 */
class OverlayHide(
    private val reads: OverlayReads,
    /** [OverlayAccess.watch], each change delivered on the thread [hide] runs on. */
    private val watch: ((String?) -> Unit) -> AutoCloseable,
    private val hide: (Boolean) -> Unit,
) {
    private var watching: AutoCloseable? = null

    /** Sets the flag for the kiosk's apps (null: no kiosk), now and on each change until [stop]. */
    fun start(apps: () -> Collection<String>?) {
        stop()
        update(apps())
        watching = watch { update(apps()) }
    }

    fun update(apps: Collection<String>?) = hide(apps != null && !reads.grantedToAny(apps))

    fun stop() {
        watching?.close()
        watching = null
    }
}
