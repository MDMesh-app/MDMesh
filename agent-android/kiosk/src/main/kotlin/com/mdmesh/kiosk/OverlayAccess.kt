package com.mdmesh.kiosk

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Whether a kiosk app asks for and was granted Display over other apps; only then are overlays let through in kiosk.
 * Read raw, as `DISALLOW_CREATE_WINDOWS` makes the ordinary read "ignored" for all. Android 9 has no raw read: none is.
 */
class OverlayAccess(private val context: Context) {
    fun grantedToAny(apps: Collection<String>): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && apps.any(::granted)

    private fun granted(pkg: String): Boolean = runCatching {
        val pm = context.packageManager
        val info = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
        if (info.requestedPermissions?.contains(Manifest.permission.SYSTEM_ALERT_WINDOW) != true) return false
        val uid = info.applicationInfo?.uid ?: return false
        val ops = context.getSystemService(AppOpsManager::class.java)
        when (ops.unsafeCheckOpRawNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, uid, pkg)) {
            AppOpsManager.MODE_ALLOWED -> true
            AppOpsManager.MODE_DEFAULT ->
                pm.checkPermission(Manifest.permission.SYSTEM_ALERT_WINDOW, pkg) == PackageManager.PERMISSION_GRANTED
            else -> false
        }
    }.getOrDefault(false)

    /** Calls [onChange] whenever any app's overlay access changes, for as long as the process lives. */
    fun watch(onChange: () -> Unit) {
        runCatching {
            context.getSystemService(AppOpsManager::class.java)
                .startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, null) { _, _ -> onChange() }
        }
    }
}
