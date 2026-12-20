package com.mdmesh.policy

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager

/**
 * [pkg]'s info, or null when it is not installed. Only a [PackageManager.NameNotFoundException] means that: any other
 * failure of the lookup is thrown, so a package manager error is not taken for a missing app. An app the device owner
 * hid (`setApplicationHidden`) is still installed, but a plain lookup doesn't find it: MATCH_UNINSTALLED_PACKAGES
 * does, and FLAG_INSTALLED then tells it from an app removed for this user with its data kept.
 */
fun PackageManager.installedInfo(pkg: String): PackageInfo? = try {
    @Suppress("DEPRECATION")
    val info = getPackageInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
    val flags = info.applicationInfo?.flags
    info.takeUnless { flags != null && flags and ApplicationInfo.FLAG_INSTALLED == 0 }
} catch (_: PackageManager.NameNotFoundException) {
    null
}
