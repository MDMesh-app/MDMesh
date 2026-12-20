package com.mdmesh.core.policy

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Build
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.testing.FailingPackageLookup
import com.mdmesh.policy.AppAccess
import com.mdmesh.policy.AppPermissionOutcome
import com.mdmesh.policy.DeviceOwnerAppAccess
import com.mdmesh.policy.DeviceOwnerAppRuntimePermissions
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDevicePolicyManager
import org.robolectric.util.ReflectionHelpers

/**
 * Hiding and suspending through the real [DeviceOwnerAppAccess] on Robolectric's device policy manager, which here
 * records each write and can refuse one. (`:policy` has no Robolectric, so the test lives in `:core`.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [DeviceOwnerAppAccessTest.Recording::class, FailingPackageLookup::class])
class DeviceOwnerAppAccessTest {
    @Implements(DevicePolicyManager::class)
    class Recording : ShadowDevicePolicyManager() {
        @Implementation
        override fun setApplicationHidden(admin: ComponentName?, packageName: String?, hidden: Boolean): Boolean {
            writes += "${if (hidden) "hide" else "show"} $packageName"
            throwing?.let { throw it }
            return super.setApplicationHidden(admin, packageName, hidden)
        }

        @Implementation
        override fun setPackagesSuspended(
            admin: ComponentName?,
            packageNames: Array<String>?,
            suspended: Boolean,
        ): Array<String> {
            writes += "${if (suspended) "suspend" else "unsuspend"} ${packageNames?.single()}"
            throwing?.let { throw it }
            if (refused) return packageNames.orEmpty().toList().toTypedArray()
            return super.setPackagesSuspended(admin, packageNames, suspended)
        }

        companion object {
            val writes = mutableListOf<String>()
            var throwing: Exception? = null
            var refused = false
        }
    }

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(app, "com.mdmesh.agent.admin.AdminReceiver")
    private val handle = DpmHandle(dpm, admin, app.getSystemService(UserManager::class.java))
    private val access = DeviceOwnerAppAccess(app, handle)
    private val sdk = Build.VERSION.SDK_INT

    @Before fun owner() {
        shadowOf(dpm).setDeviceOwner(admin)
        Recording.writes.clear()
        Recording.throwing = null
        Recording.refused = false
        FailingPackageLookup.failing = null
    }

    @After fun restoreSdk() = atSdk(sdk)

    private fun atSdk(level: Int) = ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", level)

    private fun install(pkg: String, flags: Int = ApplicationInfo.FLAG_INSTALLED) {
        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply { packageName = pkg; this.flags = flags }
            },
        )
    }

    @Test fun `it is supported only while the agent is Device Owner`() {
        assertTrue(access.supported)
        shadowOf(dpm).setDeviceOwner(null)
        assertFalse("read on every call, as Device Owner arrives after the process starts", access.supported)
    }

    @Test fun `a hidden app is still installed, a missing one or one removed for this user is not`() {
        install(APP)
        assertTrue(access.installed(APP))
        assertTrue(access.setHidden(APP, true))
        assertTrue("hidden is not gone", access.installed(APP))
        assertFalse(access.installed("com.example.missing"))

        install(GONE)
        shadowOf(app.packageManager).deletePackage(GONE) // removed for the user, its data kept
        assertFalse(access.installed(GONE))
    }

    @Test fun `a lookup that fails for any other reason is thrown, not taken for a missing app`() {
        install(APP)
        FailingPackageLookup.failing = APP
        val thrown = runCatching { access.installed(APP) }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
        assertFalse("another app is still answered", access.installed("com.example.missing"))
    }

    @Test fun `showing and unsuspending a missing app is answered, not thrown`() {
        assertFalse(access.setHidden("com.example.missing", false))
        assertFalse(access.setSuspended("com.example.missing", false))
        assertEquals(listOf("show com.example.missing", "unsuspend com.example.missing"), Recording.writes)
    }

    @Test fun `hiding and showing read back`() {
        install(APP)
        assertFalse(access.isHidden(APP))
        assertTrue(access.setHidden(APP, true))
        assertTrue(access.isHidden(APP))
        assertTrue(access.setHidden(APP, false))
        assertFalse(access.isHidden(APP))
    }

    @Test fun `each hide is written even when the app is already hidden`() {
        install(APP)
        access.setHidden(APP, true)
        assertTrue("nothing changed, and still asked", access.setHidden(APP, true))
        assertEquals(listOf("hide $APP", "hide $APP"), Recording.writes)
    }

    @Test fun `suspending and unsuspending are written and taken`() {
        install(APP)
        assertTrue(access.setSuspended(APP, true))
        assertTrue(dpm.isPackageSuspended(admin, APP))
        assertTrue(access.setSuspended(APP, false))
        assertFalse(dpm.isPackageSuspended(admin, APP))
        assertEquals(listOf("suspend $APP", "unsuspend $APP"), Recording.writes)
    }

    @Test fun `Android handing the package back from a suspend is a refusal`() {
        install(APP)
        Recording.refused = true
        assertFalse(access.setSuspended(APP, true))
        assertFalse(dpm.isPackageSuspended(admin, APP))
    }

    @Test fun `a SecurityException or an IllegalArgumentException is a refusal, not a crash`() {
        install(APP)
        for (e in listOf(SecurityException("no"), IllegalArgumentException("not allowed"))) {
            Recording.throwing = e
            assertFalse(access.setHidden(APP, true))
            assertFalse(access.setSuspended(APP, true))
        }
    }

    @Test fun `any other exception is not hidden as a refusal`() {
        install(APP)
        Recording.throwing = IllegalStateException("binder died")
        val thrown = runCatching { access.setHidden(APP, true) }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
    }

    @Test fun `below Android 9 the Play Store is never suspended, and Android isn't asked`() {
        install(AppAccess.PLAY_STORE)
        install(APP)
        atSdk(Build.VERSION_CODES.O_MR1)
        assertFalse(access.setSuspended(AppAccess.PLAY_STORE, true))
        assertEquals(emptyList<String>(), Recording.writes)
        assertTrue("another app is still suspended there", access.setSuspended(APP, true))
        assertEquals(listOf("suspend $APP"), Recording.writes)
    }

    @Test fun `below Android 9 a suspended Play Store can still be lifted, and it can still be hidden`() {
        install(AppAccess.PLAY_STORE)
        atSdk(Build.VERSION_CODES.O_MR1)
        assertTrue(access.setSuspended(AppAccess.PLAY_STORE, false))
        assertTrue(access.setHidden(AppAccess.PLAY_STORE, true))
        assertEquals(listOf("unsuspend ${AppAccess.PLAY_STORE}", "hide ${AppAccess.PLAY_STORE}"), Recording.writes)
    }

    @Test fun `from Android 9 the Play Store is asked, and Android may refuse`() {
        install(AppAccess.PLAY_STORE)
        atSdk(Build.VERSION_CODES.P)
        Recording.refused = true
        assertFalse(access.setSuspended(AppAccess.PLAY_STORE, true))
        assertEquals(listOf("suspend ${AppAccess.PLAY_STORE}"), Recording.writes)
    }

    @Test fun `a permission rule for a hidden app is Hidden, for a missing one NotInstalled`() {
        val permissions = DeviceOwnerAppRuntimePermissions(app, handle)
        val camera = "android.permission.CAMERA"
        install(APP)
        access.setHidden(APP, true)
        assertEquals(AppPermissionOutcome.Hidden, permissions.set(APP, camera, "deny"))
        assertEquals(AppPermissionOutcome.NotInstalled, permissions.set("com.example.missing", camera, "deny"))

        install(GONE)
        shadowOf(app.packageManager).deletePackage(GONE)
        assertEquals(AppPermissionOutcome.NotInstalled, permissions.set(GONE, camera, "deny"))
    }

    private companion object {
        const val APP = "com.example.app"
        const val GONE = "com.example.gone"
    }
}
