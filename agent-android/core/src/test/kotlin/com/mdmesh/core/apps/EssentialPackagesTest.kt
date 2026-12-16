package com.mdmesh.core.apps

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class EssentialPackagesTest : LauncherFixture() {
    private fun reasons(vararg requested: String) = EssentialPackages(context).reasons(requested.toList())

    private val last = "a launcher, and no other would be left"

    @Test fun `each kind of setup-essential system app is found, with its reason`() {
        activity("com.google.android.setupwizard", home().apply { addCategory(SETUP_WIZARD) })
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

        val reasons = reasons("com.example.launcher")
        for (p in listOf("com.example.launcher", "com.example.ime", "com.example.persistent", "com.tblenovo.setup")) {
            assertFalse(p, p in reasons)
        }
    }

    @Test fun `on the Lenovo, the promoter and the OEM setup app can be hidden, since the stock launcher is left`() {
        lenovo()
        val reasons = reasons(oemSetup, promoter)
        assertFalse(promoter in reasons)
        assertFalse(oemSetup in reasons)
    }

    @Test fun `with both of an OEM's launchers listed, neither is hidden, and the other apps still are`() {
        lenovo()
        val reasons = reasons(oemSetup, promoter, stock)
        assertEquals(last, reasons[promoter])
        assertEquals(last, reasons[stock])
        assertFalse(oemSetup in reasons)
    }

    @Test fun `the promoter stays when only the wizard and FallbackHome would be left`() {
        lenovo(launcher = false)
        assertEquals(last, reasons(promoter)[promoter])
    }

    @Test fun `a launcher turned off on the device doesn't count as left`() {
        lenovo()
        context.packageManager.setComponentEnabledSetting(
            ComponentName(stock, "com.android.searchlauncher.SearchLauncher"),
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            0,
        )
        assertEquals(last, reasons(promoter)[promoter])
    }

    @Test fun `the agent's own HOME doesn't count as left, even preinstalled as a system app`() {
        lenovo(launcher = false)
        app(context.packageName)
        activity(context.packageName, home(), name = "${context.packageName}.KioskHomeAlias")
        assertEquals(last, reasons(promoter)[promoter])
    }

    @Test fun `with no setup wizard Android knows, a launcher is never hidden`() {
        lenovo(wizardCategory = false)
        val reasons = reasons(oemSetup, promoter)
        assertEquals("a launcher, and the setup wizard isn't known", reasons[promoter])
        assertFalse(oemSetup in reasons)
    }

}
