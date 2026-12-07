package com.mdmesh.agent.provisioning

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.os.PersistableBundle
import com.mdmesh.agent.MdmApplication
import com.mdmesh.agent.admin.AdminReceiver
import com.mdmesh.agent.service.CheckInService
import com.mdmesh.core.action.ResetPasswordTokenStore
import com.mdmesh.core.apps.EssentialPackages
import com.mdmesh.core.config.ServerConfigStore
import com.mdmesh.core.kiosk.AndroidUserSetup
import com.mdmesh.core.kiosk.EnrollmentHiddenApps
import com.mdmesh.core.kiosk.SetupQuiet
import com.mdmesh.core.kiosk.SetupWizardRestart
import com.mdmesh.core.location.LocationPermissions
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.sync.CheckInWorker
import com.mdmesh.policy.PolicyManager
import com.mdmesh.policy.wifi.DpmHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles `ACTION_ADMIN_POLICY_COMPLIANCE`, launched right after provisioning.
 *
 * On Android 12+ (the modern provisioning contract) the `PROVISIONING_ADMIN_EXTRAS_BUNDLE`
 * — which carries our single-use enroll token and the deployment's server URL — is delivered
 * to THIS activity's intent, not to [AdminReceiver.onProfileProvisioningComplete]. So this is
 * where we capture both, persist them, and kick an immediate check-in so the device enrolls
 * within seconds — against the server the QR named, not the baked fallback (which in release
 * builds is a placeholder).
 */
class AdminPolicyComplianceActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ctx = applicationContext
        // Server URL first (synchronous SharedPreferences), so no check-in scheduled below can
        // ever run against the baked fallback. save() is a no-op for an absent/blank extra.
        ServerConfigStore(ctx).save(extrasString(AdminReceiver.EXTRA_SERVER_URL))
        // Before the first enroll: it reports the enrollment-specific id, which needs the org id. On Android 12+ this
        // activity can run before the admin receiver's callbacks that also set it.
        AdminReceiver.setStableOrganizationId(ctx)
        CheckInWorker.schedule(ctx) // periodic reconcile
        applyBaselinePolicy(ctx)

        val token = extrasString(AdminReceiver.EXTRA_ENROLL_TOKEN)
        if (!token.isNullOrBlank()) {
            // Independent scope so the save completes even though we finish() immediately;
            // the check-in is scheduled only after the token persists (avoids a race).
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    AgentDataStores.stores(ctx).enrollTokenStore().save(token)
                } finally {
                    // Even if the save failed: the check-in then reports "no enrollment code" on the device's screen
                    // instead of nothing happening at all.
                    CheckInWorker.scheduleNow(ctx)
                    // Open the instant channel now that the token is saved (its first sync enrolls); otherwise it
                    // only started from the app's screens or a reboot, and commands waited for the periodic check-in.
                    CheckInService.start(ctx)
                }
            }
        } else {
            CheckInWorker.scheduleNow(ctx)
            CheckInService.start(ctx)
        }

        hideEnrollmentApps(ctx)

        // TODO: enforce mandatory baseline policy here before returning RESULT_OK.
        setResult(RESULT_OK)
        finish()
    }

    /**
     * Before RESULT_OK, so the setup wizard has not yet reached the pages these apps add ([EnrollmentHiddenApps]).
     * Device-Owner status can lag this activity (see [applyBaselinePolicy]), so what could not be hidden is retried
     * for a few seconds in the background: the wizard still has Google's own pages to show first. Android 12 and later
     * only, the versions it was designed for: Android 10 and 11 log the key as ignored, and before 10 enrollment never
     * reaches this activity.
     */
    private fun hideEnrollmentApps(ctx: Context) {
        val packages = EnrollmentHiddenApps.parse(extrasString(EnrollmentHiddenApps.EXTRA), ctx.packageName)
        if (packages.isEmpty()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            Log.w(TAG, "${EnrollmentHiddenApps.EXTRA} ignored: below Android 12")
            return
        }
        val app = application as MdmApplication
        // Never in enrollment's way: whatever goes wrong here hides nothing, and setup goes on.
        runCatching { EnrollmentHiddenApps.start(packages, HideDevice(ctx, app.userSetup, app.setupQuiet), app.scope) }
            .onFailure { Log.w(TAG, "apps not hidden at enrollment", it) }
    }

    /** [EnrollmentHiddenApps.Device] as Device Owner. A hidden app still counts as installed (MATCH_UNINSTALLED). */
    private class HideDevice(
        private val ctx: Context,
        private val userSetup: AndroidUserSetup,
        private val quiet: SetupQuiet,
    ) : EnrollmentHiddenApps.Device {
        private val dpm = ctx.getSystemService(DevicePolicyManager::class.java)
        private val admin = AdminReceiver.componentName(ctx)
        private val wizard = SetupWizardRestart(ctx)

        override fun installed(pkg: String) = runCatching {
            ctx.packageManager.getPackageInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        }.isSuccess
        override fun essential() = EssentialPackages(ctx).reasons()
        override fun hide(pkg: String): Boolean {
            dpm.setApplicationHidden(admin, pkg, true)
            return isHidden(pkg)
        }
        override fun isHidden(pkg: String) = runCatching { dpm.isApplicationHidden(admin, pkg) }.getOrDefault(false)
        override fun setupComplete() = userSetup.isComplete()
        override fun restartWizard() = wizard.restart()
        override fun holdDialogs() = quiet.hold()
        override fun liftDialogs() = quiet.lift()
        override fun resumeDialogs() = quiet.resume()
        override fun log(message: String) { Log.i(TAG, message) }
    }

    /** Benign Device-Owner baseline: auto-grant runtime permissions to managed apps so they
     *  never prompt. Restrictive policies are pushed by the admin via commands, not here. */
    private fun applyBaselinePolicy(ctx: android.content.Context) {
        runCatching {
            val dpm = ctx.getSystemService(android.content.Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val handle = DpmHandle(dpm, AdminReceiver.componentName(ctx))
            PolicyManager(handle).setPermissionAutoGrant()
            // Provision the DO reset-password token once, so device.passcodeReset works later.
            ResetPasswordTokenStore(ctx, handle).ensureToken()
            // Silently grant the telemetry runtime permissions as Device Owner.
            // Location includes background (Android 10+): on this QR path nothing else grants it while the agent is
            // Device Owner. The collector repairs it later too (LocationPermissionAccess).
            // POST_NOTIFICATIONS (Android 13+) likewise, so alerts and the "MDMesh active" notification show. Best
            // effort: this can run before the agent reads as Device Owner (see CapabilityCollector). If it doesn't
            // take, NotificationPermissionAccess grants it when the next alert is shown or CheckInService next starts.
            (
                listOf(android.Manifest.permission.READ_PHONE_STATE, android.Manifest.permission.READ_PHONE_NUMBERS) +
                    LocationPermissions.forThisDevice() +
                    listOfNotNull(
                        android.Manifest.permission.POST_NOTIFICATIONS
                            .takeIf { android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU },
                    )
            ).forEach { perm ->
                runCatching {
                    dpm.setPermissionGrantState(
                        handle.admin, ctx.packageName, perm,
                        DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
                    )
                }
            }
            // Enable location services (DO) so Wi-Fi SSID telemetry is readable on Android 10+.
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    dpm.setLocationEnabled(handle.admin, true)
                }
            }
        }
    }

    @Suppress("DEPRECATION") // typed getParcelableExtra is API 33+; we support minSdk 24
    private fun extrasString(key: String): String? =
        intent.getParcelableExtra<PersistableBundle>(
            DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE,
        )?.getString(key)

    private companion object {
        const val TAG = "AdminPolicyCompliance"
    }
}
