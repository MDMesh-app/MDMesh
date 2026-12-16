package com.mdmesh.core.apps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows.shadowOf

/** System apps and their activities on a Robolectric device, and the Lenovo's launchers; for Robolectric tests. */
abstract class LauncherFixture {
    protected val context = ApplicationProvider.getApplicationContext<Context>()
    protected val pm = shadowOf(context.packageManager)
    protected val apk = "application/vnd.android.package-archive"

    protected fun app(pkg: String, system: Boolean = true, persistent: Boolean = false) {
        val flags = (if (system) ApplicationInfo.FLAG_SYSTEM else 0) or
            (if (persistent) ApplicationInfo.FLAG_PERSISTENT else 0)
        pm.installPackage(
            PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply { packageName = pkg; this.flags = flags }
            },
        )
    }

    protected fun filter(action: String, vararg categories: String) =
        IntentFilter(action).apply { categories.forEach(::addCategory) }

    protected fun activity(pkg: String, filter: IntentFilter, system: Boolean = true, name: String = "$pkg.Main") =
        ComponentName(pkg, name).also { c ->
            if (pkg != context.packageName) app(pkg, system)
            pm.addActivityIfNotPresent(c)
            pm.addIntentFilterForActivity(c, filter)
        }

    protected fun home(priority: Int = 0) =
        filter(Intent.ACTION_MAIN, Intent.CATEGORY_HOME, Intent.CATEGORY_DEFAULT).apply { this.priority = priority }

    // The Lenovo Tab M10 3rd Gen (TB328XU) as alessfi read it on #377: the app promoter's HOME at priority 4, the stock
    // launcher's at the default 0, Settings' FallbackHome at -1000, and Google's setup wizard.
    protected val promoter = "com.aura.oobe.lenovo"
    protected val stock = "com.tblenovo.launcher"
    protected val oemSetup = "com.tblenovo.setup"
    protected val wizard = "com.google.android.setupwizard"

    protected fun lenovo(launcher: Boolean = true, wizardCategory: Boolean = true) {
        val wizardHome = home(priority = 5).apply { if (wizardCategory) addCategory(SETUP_WIZARD) }
        activity(wizard, wizardHome, name = "$wizard.SetupWizardActivity")
        activity(promoter, home(priority = 4), name = "$IRONSOURCE.ui.activities.LauncherPostOOBEActivity")
        if (launcher) activity(stock, home(), name = "com.android.searchlauncher.SearchLauncher")
        activity("com.android.settings", home(priority = -1000), name = "com.android.settings.FallbackHome")
        activity(oemSetup, filter("com.tblenovo.setup.action.NAVIGATION_MODE"))
    }

    protected companion object {
        const val SETUP_WIZARD = "android.intent.category.SETUP_WIZARD"
        const val IRONSOURCE = "com.ironsource.appmanager"
    }
}
