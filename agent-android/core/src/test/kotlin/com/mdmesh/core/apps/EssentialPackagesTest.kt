package com.mdmesh.core.apps

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class EssentialPackagesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val pm = shadowOf(context.packageManager)
    private val apk = "application/vnd.android.package-archive"

    private fun app(pkg: String, system: Boolean = true, persistent: Boolean = false) {
        val flags = (if (system) ApplicationInfo.FLAG_SYSTEM else 0) or
            (if (persistent) ApplicationInfo.FLAG_PERSISTENT else 0)
        pm.installPackage(
            PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply { packageName = pkg; this.flags = flags }
            },
        )
    }

    private fun filter(action: String, vararg categories: String) =
        IntentFilter(action).apply { categories.forEach(::addCategory) }

    private fun activity(pkg: String, filter: IntentFilter, system: Boolean = true) {
        app(pkg, system)
        val c = ComponentName(pkg, "$pkg.Main")
        pm.addActivityIfNotPresent(c)
        pm.addIntentFilterForActivity(c, filter)
    }

    private fun home() = filter(Intent.ACTION_MAIN, Intent.CATEGORY_HOME, Intent.CATEGORY_DEFAULT)

    private fun reasons() = EssentialPackages(context).reasons()

    @Test fun `each kind of setup-essential system app is found, with its reason`() {
        activity("com.google.android.setupwizard", home().apply { addCategory("android.intent.category.SETUP_WIZARD") })
        activity("com.android.launcher3", home())
        app("com.android.inputmethod.latin")
        ComponentName("com.android.inputmethod.latin", "Ime").let {
            pm.addServiceIfNotPresent(it)
            pm.addIntentFilterForService(it, filter("android.view.InputMethod"))
        }
        activity("com.android.settings", filter(Settings.ACTION_SETTINGS))
        activity("com.android.managedprovisioning", filter(DevicePolicyManager.ACTION_PROVISION_MANAGED_DEVICE))
        activity(
            "com.android.packageinstaller",
            filter(Intent.ACTION_INSTALL_PACKAGE).apply { addDataScheme("content"); addDataType(apk) },
        )
        activity("com.android.permissioncontroller", filter("android.content.pm.action.REQUEST_PERMISSIONS"))
        app("com.android.vending")
        ComponentName("com.android.vending", "Verifier").let {
            pm.addReceiverIfNotPresent(it)
            val verify = filter(Intent.ACTION_PACKAGE_NEEDS_VERIFICATION).apply { addDataType(apk) }
            pm.addIntentFilterForReceiver(it, verify)
        }
        app("com.android.phone", persistent = true)
        app("com.other.admin")
        shadowOf(context.getSystemService(DevicePolicyManager::class.java))
            .setActiveAdmin(ComponentName("com.other.admin", "Admin"))

        assertEquals(
            mapOf(
                context.packageName to "the agent",
                "com.google.android.setupwizard" to "the setup wizard",
                "com.android.launcher3" to "a launcher",
                "com.android.inputmethod.latin" to "a keyboard",
                "com.android.settings" to "Settings",
                "com.android.managedprovisioning" to "provisioning",
                "com.android.packageinstaller" to "the package installer",
                "com.android.permissioncontroller" to "the permission controller",
                "com.android.vending" to "the package verifier",
                "com.android.phone" to "a core system app",
                "com.other.admin" to "a device admin",
            ),
            reasons().filterKeys { it != "android" },
        )
    }

    @Test fun `an installed app can't make itself essential, and an OEM setup app isn't`() {
        activity("com.example.launcher", home(), system = false)
        app("com.example.ime", system = false)
        ComponentName("com.example.ime", "Ime").let {
            pm.addServiceIfNotPresent(it)
            pm.addIntentFilterForService(it, filter("android.view.InputMethod"))
        }
        app("com.example.persistent", system = false, persistent = true)
        app("com.tblenovo.setup")

        val reasons = reasons()
        for (p in listOf("com.example.launcher", "com.example.ime", "com.example.persistent", "com.tblenovo.setup")) {
            assertFalse(p, p in reasons)
        }
    }
}
