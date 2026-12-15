package com.mdmesh.core.install

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.testing.FailingPackageLookup
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * An app the device owner hid is still installed: the version gate sees its version, and uninstall finds it. One
 * removed for this user with its data kept is not.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [FailingPackageLookup::class])
class InstalledVersionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = InstallManager(context, InstallResultBus(), OkHttpClient(), InstallIntegrityPolicy())

    @After fun lookupWorks() {
        FailingPackageLookup.failing = null
    }

    private fun installed(versionCode: Long) {
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                packageName = PKG
                longVersionCode = versionCode
                applicationInfo = ApplicationInfo().apply {
                    packageName = PKG
                    flags = ApplicationInfo.FLAG_INSTALLED
                }
            },
        )
    }

    private fun hidden() {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(context, "com.example.Admin")
        shadowOf(dpm).setDeviceOwner(admin)
        assertTrue(dpm.setApplicationHidden(admin, PKG, true))
    }

    private fun install(versionCode: Long) =
        InstallRequest(url = "http://lan/app.apk", packageName = PKG, versionCode = versionCode)

    @Test fun `a hidden app at the requested version is skipped`() = runTest {
        installed(20L)
        hidden()
        assertEquals(
            InstallOutcome.Skipped("already at requested version code 20"),
            manager.install(install(20L)),
        )
    }

    @Test fun `a hidden app's version blocks a downgrade`() = runTest {
        installed(20L)
        hidden()
        assertEquals(
            InstallOutcome.Failure(null, "downgrade blocked for $PKG: uninstall the current version first"),
            manager.install(install(10L)),
        )
    }

    @Test fun `an app removed for this user with its data kept is not installed`() = runTest {
        installed(20L)
        shadowOf(context.packageManager).deletePackage(PKG)
        assertEquals(InstallOutcome.Skipped("not installed: $PKG"), manager.uninstall(PKG))
    }

    @Test fun `a lookup that fails answers not installed, as before the lookup told them apart`() = runTest {
        installed(20L)
        FailingPackageLookup.failing = PKG
        assertEquals(InstallOutcome.Skipped("not installed: $PKG"), manager.uninstall(PKG))
    }

    private companion object {
        const val PKG = "com.example.hidden"
    }
}
