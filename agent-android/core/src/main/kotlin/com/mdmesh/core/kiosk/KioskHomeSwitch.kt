package com.mdmesh.core.kiosk

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** The Android side effects of entering/leaving kiosk, behind an interface so the orchestration is unit-testable. */
interface KioskHomeSwitch {
    /** Enable/disable the agent's HOME activity-alias (the persistent-preferred HOME while in kiosk). */
    fun setClaimEnabled(enabled: Boolean)
    /**
     * Bring the kiosk launcher forward (best-effort; the HOME claim covers the next HOME press). Starts the activity
     * itself, not the alias: the alias is enabled only once the launcher has locked.
     */
    fun showLauncher()
    /** Send the device to the OEM launcher after kiosk exit. */
    fun showOemHome()
    /** Start [pkg] afresh, its task cleared (any screen left on top of it goes). */
    fun relaunchCleared(pkg: String) {}
    /** Whether a HOME press opens the alias now: enabled and claimed. A disabled alias doesn't resolve. */
    fun ownsHome(): Boolean = false
}

class AndroidKioskHomeSwitch(private val context: Context, private val homeComponent: ComponentName) : KioskHomeSwitch {
    override fun setClaimEnabled(enabled: Boolean) {
        runCatching {
            val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            val pm = context.packageManager
            // Only a change: each write announces a HOME change, which some apps answer with their own UI (#344).
            if (pm.getComponentEnabledSetting(homeComponent) != state) {
                pm.setComponentEnabledSetting(homeComponent, state, PackageManager.DONT_KILL_APP)
            }
        }
    }
    override fun ownsHome(): Boolean = runCatching {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        resolved?.let { ComponentName(it.packageName, it.name) } == homeComponent
    }.getOrDefault(false)
    override fun showLauncher() {
        runCatching {
            val pm = context.packageManager
            val launcher = pm.getActivityInfo(homeComponent, PackageManager.MATCH_DISABLED_COMPONENTS).targetActivity
            context.startActivity(Intent().setClassName(context, launcher).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    override fun relaunchCleared(pkg: String) {
        // The agent's own app is never the kiosk's app (its status screen would open before the kiosk locks).
        if (pkg == context.packageName) return
        runCatching {
            context.packageManager.getLaunchIntentForPackage(pkg)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                ?.let(context::startActivity)
        }
    }
    override fun showOemHome() {
        runCatching { context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
