package com.mdmesh.core.apps

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.provider.Settings

/**
 * The system apps a device can't do without while it is set up, each with the reason, read from the device itself
 * rather than from a list of names: the setup wizard, every launcher, keyboard and Settings app, provisioning (it may
 * have saved the setup Wi-Fi, which a hidden app's networks lose), the package installer, permission controller and
 * package verifier, core system apps, device admins and the agent itself.
 *
 * Only system apps count: an app anyone can install could otherwise make itself one by declaring a HOME activity or a
 * keyboard. All of them, not only today's defaults, since during setup the default launcher is the wizard.
 */
class EssentialPackages(context: Context) {
    private val context = context.applicationContext
    private val pm get() = context.packageManager

    /** Package name to the reason it must stay; the first reason where a package has several. */
    fun reasons(): Map<String, String> {
        val found = LinkedHashMap<String, String>()
        fun add(reason: String, packages: Iterable<String>) = packages.forEach { found.putIfAbsent(it, reason) }
        add("the agent", listOf(context.packageName))
        add("the setup wizard", activities(home().addCategory(CATEGORY_SETUP_WIZARD)))
        add("a launcher", activities(home()))
        add("a keyboard", system(pm.queryIntentServices(Intent(INPUT_METHOD), MATCH_ALL)))
        add("Settings", activities(Intent(Settings.ACTION_SETTINGS)))
        add("provisioning", PROVISIONING.flatMap { activities(Intent(it)) })
        add("the package installer", activities(Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(APK, APK_TYPE)))
        add("the permission controller", activities(Intent(REQUEST_PERMISSIONS)))
        val verify = Intent(Intent.ACTION_PACKAGE_NEEDS_VERIFICATION).setType(APK_TYPE)
        add("the package verifier", system(pm.queryBroadcastReceivers(verify, MATCH_ALL)))
        val core = pm.getInstalledApplications(0).filter { it.flags and PERSISTENT_SYSTEM == PERSISTENT_SYSTEM }
        add("a core system app", core.map { it.packageName })
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        add("a device admin", dpm?.activeAdmins.orEmpty().map { it.packageName })
        return found
    }

    private fun activities(intent: Intent) = system(pm.queryIntentActivities(intent, MATCH_ALL))

    private fun system(found: List<ResolveInfo>): List<String> = found.mapNotNull { r ->
        val app = (r.activityInfo ?: r.serviceInfo)?.applicationInfo ?: return@mapNotNull null
        app.packageName.takeIf { app.flags and ApplicationInfo.FLAG_SYSTEM != 0 }
    }.distinct()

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
        const val PERSISTENT_SYSTEM = ApplicationInfo.FLAG_PERSISTENT or ApplicationInfo.FLAG_SYSTEM

        /** QR and NFC provisioning, and the Android 13+ role holder that may run it instead. */
        val PROVISIONING = listOf(
            DevicePolicyManager.ACTION_PROVISION_MANAGED_DEVICE,
            "android.app.action.PROVISION_MANAGED_DEVICE_FROM_TRUSTED_SOURCE",
            "android.app.action.ROLE_HOLDER_PROVISION_MANAGED_DEVICE_FROM_TRUSTED_SOURCE",
        )
    }
}
