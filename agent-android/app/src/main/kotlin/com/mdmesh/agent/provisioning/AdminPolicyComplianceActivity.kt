package com.mdmesh.agent.provisioning

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.util.Log
import com.mdmesh.agent.MdmApplication
import com.mdmesh.agent.service.CheckInService
import com.mdmesh.agent.service.launchLogged
import com.mdmesh.core.config.ServerConfigStore
import com.mdmesh.core.kiosk.EnrollmentHiddenApps
import com.mdmesh.core.provisioning.EnrollmentBundle
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.store.SharedPrefsConfigStateStore
import com.mdmesh.core.sync.CheckInWorker
import com.mdmesh.core.sync.EnrollmentLock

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
        val extras = EnrollmentBundle.adminExtras(intent)
        val bundle = EnrollmentBundle.from(extras)
        // Server URL first (synchronous SharedPreferences), so no check-in scheduled below can
        // ever run against the baked fallback. saveServerUrl() is a no-op for an absent/blank extra.
        bundle.saveServerUrl(ServerConfigStore(ctx))
        // Before the first enroll: it reports the enrollment-specific id, which needs the org id. On Android 12+ this
        // activity can run before the admin receiver's callbacks that also set it.
        setStableOrganizationId(ctx)
        // A new device: the kiosk guard grants every app MDMesh installs. Before any check-in, which would decide it.
        runCatching { SharedPrefsConfigStateStore(ctx).saveGrantAllManaged(true) }
        CheckInWorker.schedule(ctx) // periodic reconcile
        applyBaselinePolicy(ctx)

        if (bundle.enrollToken != null) {
            // On the agent's scope, so the save completes after this activity finishes; the check-in is scheduled only
            // after the token persists (avoids a race). A failed save is logged, never left to end the process.
            (application as MdmApplication).scope.launchLogged(TAG, "saving the enrollment token") {
                try {
                    EnrollmentLock.withLock {
                        bundle.saveEnrollToken(AgentDataStores.stores(ctx).enrollTokenStore())
                    }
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

        hideEnrollmentApps(ctx, extras)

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
    private fun hideEnrollmentApps(ctx: Context, extras: PersistableBundle?) {
        val packages = EnrollmentHiddenApps.parse(extras?.getString(EnrollmentHiddenApps.EXTRA), ctx.packageName)
        if (packages.isEmpty()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            Log.w(TAG, "${EnrollmentHiddenApps.EXTRA} ignored: below Android 12")
            return
        }
        val app = application as MdmApplication
        // Never in enrollment's way: whatever goes wrong here hides nothing, and setup goes on.
        runCatching {
            val device = EnrollmentHideDevice(ctx, app.setupQuiet)
            EnrollmentHiddenApps.start(packages, device, EnrollmentHideDevice.progress(ctx), app.scope)
        }
            .onFailure { Log.w(TAG, "apps not hidden at enrollment", it) }
    }

    private companion object {
        const val TAG = "AdminPolicyCompliance"
    }
}
