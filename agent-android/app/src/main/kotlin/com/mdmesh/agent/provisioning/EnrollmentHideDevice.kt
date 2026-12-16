package com.mdmesh.agent.provisioning

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.mdmesh.agent.admin.AdminReceiver
import com.mdmesh.core.apps.EssentialPackages
import com.mdmesh.core.kiosk.AndroidUserSetup
import com.mdmesh.core.kiosk.EnrollmentHiddenApps
import com.mdmesh.core.kiosk.HomeRecovery
import com.mdmesh.core.kiosk.SetupQuiet
import com.mdmesh.core.kiosk.SetupWizardRestart
import com.mdmesh.core.telemetry.EventLog
import com.mdmesh.proto.EventType
import kotlinx.coroutines.CoroutineScope

/** [EnrollmentHiddenApps.Device] as Device Owner. A hidden app still counts as installed (MATCH_UNINSTALLED). */
@Suppress("TooManyFunctions") // implements EnrollmentHiddenApps.Device, one function per device call
class EnrollmentHideDevice(private val ctx: Context, private val quiet: SetupQuiet) : EnrollmentHiddenApps.Device {
    private val dpm = ctx.getSystemService(DevicePolicyManager::class.java)
    private val admin = AdminReceiver.componentName(ctx)
    private val wizard = SetupWizardRestart(ctx)
    private val events = EventLog(ctx) // kept until the first check-in, which comes after enrollment

    override fun installed(pkg: String) = runCatching {
        ctx.packageManager.getPackageInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
    }.isSuccess
    override fun essential(requested: List<String>) = EssentialPackages(ctx).reasons(requested)
    override fun hide(pkg: String): Boolean {
        dpm.setApplicationHidden(admin, pkg, true)
        return isHidden(pkg)
    }
    override fun rememberLaunchers(targets: List<String>) = homeRecovery(ctx).rememberLaunchers(targets)
    override fun isHidden(pkg: String) = runCatching { dpm.isApplicationHidden(admin, pkg) }.getOrDefault(false)
    override fun due() = quiet.due()
    override fun restartWizard() = wizard.restart()
    override fun holdDialogs() = quiet.hold()
    override fun liftDialogs() = quiet.lift()
    override fun resumeDialogs() = quiet.resume()
    override fun log(message: String) {
        Log.i(TAG, message)
    }
    override fun report(detail: String) {
        log("not hidden: $detail")
        events.record(EventType.APPS_NOT_HIDDEN, detail)
    }

    companion object {
        private const val TAG = "EnrollmentHide"

        fun progress(ctx: Context) =
            EnrollmentHiddenApps.PrefsProgress(
                ctx.getSharedPreferences(EnrollmentHiddenApps.PrefsProgress.PREFS, Context.MODE_PRIVATE),
            )

        /** The launchers this hide hid, shown again if no other is left after setup: process start and heartbeat. */
        fun homeRecovery(ctx: Context): HomeRecovery {
            val dpm = ctx.getSystemService(DevicePolicyManager::class.java)
            val admin = AdminReceiver.componentName(ctx)
            return HomeRecovery(
                ctx,
                setupComplete = AndroidUserSetup(ctx)::isComplete,
                isHidden = { dpm.isApplicationHidden(admin, it) },
                unhide = { dpm.setApplicationHidden(admin, it, false) },
                report = { EventLog(ctx).record(EventType.LAUNCHERS_UNHIDDEN, it) },
            )
        }

        /** At process start: a hide sequence a process death cut short goes on (Android 12+ only ever starts one). */
        fun resume(ctx: Context, quiet: SetupQuiet, scope: CoroutineScope) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
            EnrollmentHiddenApps.resume(EnrollmentHideDevice(ctx, quiet), progress(ctx), scope)
        }
    }
}
