package com.mdmesh.kiosk

import android.Manifest
import android.app.AppOpsManager
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the guard and the kiosk HOME read of Display over other apps, from app ops as a device keeps it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OverlayAccessTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val ops = context.getSystemService(AppOpsManager::class.java)
    private val access = OverlayAccess(context)

    private fun install(pkg: String, uid: Int, requests: Boolean = true, granted: Boolean = false) {
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply { packageName = pkg; this.uid = uid }
                if (requests) {
                    requestedPermissions = arrayOf(Manifest.permission.SYSTEM_ALERT_WINDOW)
                    requestedPermissionsFlags = intArrayOf(if (granted) PackageInfo.REQUESTED_PERMISSION_GRANTED else 0)
                }
            },
        )
    }

    private fun mode(pkg: String, uid: Int, mode: Int) =
        shadowOf(ops).setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, uid, pkg, mode)

    @Test fun `allowed is granted, ignored is not, and default follows the permission`() {
        install("com.allowed", 10_001)
        mode("com.allowed", 10_001, AppOpsManager.MODE_ALLOWED)
        install("com.ignored", 10_002, granted = true)
        mode("com.ignored", 10_002, AppOpsManager.MODE_IGNORED)
        install("com.default", 10_003, granted = true)
        mode("com.default", 10_003, AppOpsManager.MODE_DEFAULT)
        install("com.defaultdenied", 10_004)
        mode("com.defaultdenied", 10_004, AppOpsManager.MODE_DEFAULT)
        assertTrue(access.grantedToAny(listOf("com.allowed")))
        assertFalse(access.grantedToAny(listOf("com.ignored")))
        assertTrue(access.grantedToAny(listOf("com.default")))
        assertFalse(access.grantedToAny(listOf("com.defaultdenied")))
        assertTrue(access.grantedToAny(listOf("com.ignored", "com.allowed")))
    }

    @Test fun `an app that doesn't ask for the access has none, even when app ops allows it`() {
        install("com.quiet", 10_005, requests = false)
        mode("com.quiet", 10_005, AppOpsManager.MODE_ALLOWED)
        assertFalse(access.requestedByAny(listOf("com.quiet", "com.missing")))
        assertFalse(access.grantedToAny(listOf("com.quiet", "com.missing")))
        install("com.asks", 10_006)
        assertTrue(access.requestedByAny(listOf("com.quiet", "com.asks")))
    }

    @Test fun `the restriction reads as the agent's own access ignored`() {
        assertFalse(access.restricted())
        mode(context.packageName, Process.myUid(), AppOpsManager.MODE_IGNORED)
        assertTrue(access.restricted())
    }

    @Test @Config(sdk = [28])
    fun `Android 9 has no raw read, so no app has access`() {
        install("com.allowed", 10_001, granted = true)
        mode("com.allowed", 10_001, AppOpsManager.MODE_ALLOWED)
        assertFalse(access.grantedToAny(listOf("com.allowed")))
    }

    @Test fun `a watch hears each change with its app, until closed`() {
        install("com.kiosk", 10_007)
        val heard = mutableListOf<String?>()
        val watch = access.watch { heard += it }
        mode("com.kiosk", 10_007, AppOpsManager.MODE_ALLOWED)
        watch.close()
        mode("com.kiosk", 10_007, AppOpsManager.MODE_IGNORED)
        assertEquals(listOf<String?>("com.kiosk"), heard)
    }
}
