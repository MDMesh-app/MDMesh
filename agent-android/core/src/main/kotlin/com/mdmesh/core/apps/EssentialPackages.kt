package com.mdmesh.core.apps

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.provider.Settings
import android.telecom.TelecomManager
import com.mdmesh.policy.AppAccess

/**
 * The system apps a device can't do without while it is set up, each with the reason, read from the device itself
 * rather than from a list of names: the setup wizard, the last launcher ([noOtherLauncher]), every keyboard and
 * Settings app, provisioning (it may have saved the setup Wi-Fi, which a hidden app's networks lose), the package
 * installer, permission controller and package verifier, core system apps, device admins and the agent itself.
 *
 * Only system apps count: an app anyone can install could otherwise make itself one by declaring a HOME activity or a
 * keyboard. All of them, not only today's defaults, since during setup the default launcher is the wizard.
 */
// One small question per kind of essential app, as the reasons are listed.
@Suppress("TooManyFunctions")
class EssentialPackages(context: Context) {
    private val context = context.applicationContext
    private val pm get() = context.packageManager

    /**
     * Package name to the reason it must stay, the first reason where a package has several, for hiding [requested]
     * (a launcher among them stays only if it would be the last one). [notAsVerifier] is not kept for being a package
     * verifier (any other reason still keeps it).
     */
    fun reasons(requested: Collection<String>, notAsVerifier: String? = null): Map<String, String> {
        val found = LinkedHashMap<String, String>()
        fun add(reason: String, packages: Iterable<String>) = packages.forEach { found.putIfAbsent(it, reason) }
        add("the agent", listOf(context.packageName))
        val wizards = wizards()
        add("the setup wizard", wizards)
        val launchers = activities(home()).filter { it in requested }
        if (wizards.isEmpty()) add("a launcher, and the setup wizard isn't known", launchers)
        if (noOtherLauncher(requested, wizards)) add("a launcher, and no other would be left", launchers)
        add("a keyboard", system(pm.queryIntentServices(Intent(INPUT_METHOD), MATCH_ALL)))
        add("Settings", activities(Intent(Settings.ACTION_SETTINGS)))
        add("provisioning", PROVISIONING.flatMap { activities(Intent(it)) })
        add("the package installer", activities(Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(APK, APK_TYPE)))
        add("the permission controller", activities(Intent(REQUEST_PERMISSIONS)))
        val verify = Intent(Intent.ACTION_PACKAGE_NEEDS_VERIFICATION).setType(APK_TYPE)
        val verifiers = system(pm.queryBroadcastReceivers(verify, MATCH_ALL)).filter { it != notAsVerifier }
        add("the package verifier", verifiers)
        val core = pm.getInstalledApplications(0).filter { it.flags and PERSISTENT_SYSTEM == PERSISTENT_SYSTEM }
        add("a core system app", core.map { it.packageName })
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        add("a device admin", dpm?.activeAdmins.orEmpty().map { it.packageName })
        return found
    }

    /** Whether [pkg] is a system app with a HOME activity, on or off. Ask before hiding it: hidden, it has none. */
    fun isLauncher(pkg: String) = pkg in activities(home())

    /** Whether a system launcher other than [hidden] is left, by the rule of [noOtherLauncher]. */
    fun launcherLeft(hidden: Collection<String>) = !noOtherLauncher(hidden, wizards())

    // As Android finds it (PackageManagerService.getSetupWizardPackageName): MAIN + SETUP_WIZARD, on or off.
    private fun wizards() = activities(Intent(Intent.ACTION_MAIN).addCategory(CATEGORY_SETUP_WIZARD))

    /**
     * The apps in use now, also third-party ones: the launcher, the keyboard and the phone app. Apart from [reasons],
     * since during enrollment the launcher in use is the setup wizard. Nulls are skipped.
     */
    fun inUse(): Map<String, String> {
        val found = LinkedHashMap<String, String>()
        fun add(reason: String, packageName: String?) {
            if (!packageName.isNullOrBlank()) found.putIfAbsent(packageName, reason)
        }
        add("the launcher in use", homeInUse())
        val keyboard = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        add("the keyboard in use", keyboard?.substringBefore('/'))
        add("the phone app in use", context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage)
        return found
    }

    /**
     * The apps with a HOME activity, third-party ones too, while the agent is the home app (a kiosk): the launcher the
     * user has chosen can't be told then, since HOME resolves to the agent. Empty otherwise. The caller leaves out the
     * apps it has already restricted, so what was hidden before the kiosk stays so.
     */
    fun launchersBehindKiosk(): Set<String> {
        if (homeInUse() != context.packageName) return emptySet()
        return pm.queryIntentActivities(home(), MATCH_ALL).mapNotNull { it.activityInfo?.packageName }
            .toSet() - context.packageName
    }

    /**
     * What stays visible when the admin hides or suspends apps ([requested]): the apps in use, Google Play services and
     * [reasons], except that the Play Store may be hidden for being the package verifier. The only caller is the app
     * access section.
     */
    fun forAppAccess(requested: Collection<String>): Map<String, String> =
        inUse() + (PLAY_SERVICES to "Google Play services") + reasons(requested, notAsVerifier = AppAccess.PLAY_STORE)

    /**
     * Whether hiding [requested] would leave no other system launcher, so those with a HOME activity (on or off) must
     * stay: all or none, since no "main" launcher is picked and HOME is never resolved. Other launchers count only if
     * on now and not hidden (queried without [MATCH_ALL]; a HOME turned off may never come back, as the wizard's
     * doesn't), and not the wizard's, the agent's, a requested app's, or one at a negative priority: Settings'
     * FallbackHome (-1000) is a placeholder that waits for a real launcher.
     */
    private fun noOtherLauncher(requested: Collection<String>, wizards: List<String>): Boolean {
        val skip = wizards + requested + context.packageName
        return systemOnly(pm.queryIntentActivities(home(), 0))
            .none { it.priority >= 0 && it.activityInfo.packageName !in skip }
    }

    private fun homeInUse(): String? =
        pm.resolveActivity(home(), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName

    private fun activities(intent: Intent) = system(pm.queryIntentActivities(intent, MATCH_ALL))

    private fun system(found: List<ResolveInfo>): List<String> =
        systemOnly(found).mapNotNull { it.component()?.packageName }.distinct()

    private fun systemOnly(found: List<ResolveInfo>) = found.filter { r ->
        val app = r.component()?.applicationInfo
        app != null && app.flags and ApplicationInfo.FLAG_SYSTEM != 0
    }

    private fun ResolveInfo.component(): ComponentInfo? = activityInfo ?: serviceInfo

    private fun home() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    private companion object {
        /** A launcher or wizard turns its HOME activity off once it isn't wanted; it still counts. */
        const val MATCH_ALL = PackageManager.MATCH_DISABLED_COMPONENTS

        /** `Intent.CATEGORY_SETUP_WIZARD`, `PackageManager.ACTION_REQUEST_PERMISSIONS`: system APIs. */
        const val CATEGORY_SETUP_WIZARD = "android.intent.category.SETUP_WIZARD"
        const val REQUEST_PERMISSIONS = "android.content.pm.action.REQUEST_PERMISSIONS"
        const val INPUT_METHOD = "android.view.InputMethod"
        const val APK_TYPE = "application/vnd.android.package-archive"
        val APK: Uri = Uri.parse("content://setup/app.apk")
        const val PLAY_SERVICES = "com.google.android.gms"
        const val PERSISTENT_SYSTEM = ApplicationInfo.FLAG_PERSISTENT or ApplicationInfo.FLAG_SYSTEM

        /** QR and NFC provisioning, and the Android 13+ role holder that may run it instead. */
        val PROVISIONING = listOf(
            DevicePolicyManager.ACTION_PROVISION_MANAGED_DEVICE,
            "android.app.action.PROVISION_MANAGED_DEVICE_FROM_TRUSTED_SOURCE",
            "android.app.action.ROLE_HOLDER_PROVISION_MANAGED_DEVICE_FROM_TRUSTED_SOURCE",
        )
    }
}
