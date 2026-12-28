package com.mdmesh.agent.admin

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.mdmesh.agent.StatusActivity
import com.mdmesh.agent.provisioning.applyBaselinePolicy
import com.mdmesh.agent.service.CheckInService
import com.mdmesh.agent.service.runAsync
import com.mdmesh.core.config.ServerConfigStore
import com.mdmesh.core.provisioning.EnrollmentBundle
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.sync.CheckInWorker
import com.mdmesh.core.sync.EnrollmentLock
import com.mdmesh.core.sync.KioskGuardWorker

/**
 * Device-admin / Device-Owner receiver — the component named when binding the DPC
 * (`dpm set-device-owner com.mdmesh.agent/com.mdmesh.agent.admin.AdminReceiver`).
 *
 * Keep this thin: it reacts to admin lifecycle events and delegates real work to the
 * injected graph. The signing certificate of the app that owns this receiver is what
 * the DO binding is tied to — see the release signing note in `app/build.gradle.kts`.
 */
class AdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        // Admin (and, when provisioned this way, Device Owner) is now active.
        applyBaselinePolicy(context)
        CheckInWorker.schedule(context)
    }

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        super.onProfileProvisioningComplete(context, intent)
        // Fully-managed provisioning finished. Set the org id FIRST so getEnrollmentSpecificId()
        // is populated before the first check-in reports the hardware id (see HardwareIdCollector).
        applyBaselinePolicy(context)
        // Capture the server URL from the QR bundle BEFORE any check-in, so one prebuilt APK can
        // serve any deployment (it falls back to the baked URL only when absent — dev/ADB).
        val bundle = EnrollmentBundle.fromProvisioningIntent(intent)
        bundle.saveServerUrl(ServerConfigStore(context.applicationContext))
        // Capture the single-use enroll token handed in via the QR provisioning bundle, then
        // trigger an immediate check-in so the device enrolls within seconds rather than on the
        // periodic cycle.
        CheckInWorker.schedule(context)

        if (bundle.enrollToken == null) {
            // On Android 12+ the token reaches AdminPolicyComplianceActivity instead, which starts the service once
            // it is saved; starting it here would only race that save.
            CheckInWorker.scheduleNow(context)
            return
        }
        // EnrollTokenStore.save is suspend; keep the receiver alive while it persists.
        runAsync("saving the enrollment token") {
            try {
                EnrollmentLock.withLock {
                    bundle.saveEnrollToken(AgentDataStores.stores(context).enrollTokenStore())
                }
            } finally {
                CheckInWorker.scheduleNow(context)
                CheckInService.start(context)
            }
        }
    }

    /**
     * Lock task entered, by whatever path: the kiosk guard (KioskGuard: overlays, permission prompts, kiosk app
     * protection) is armed before every kiosk entry; this is the backstop where every path meets.
     */
    override fun onLockTaskModeEntering(context: Context, intent: Intent, pkg: String) {
        super.onLockTaskModeEntering(context, intent, pkg)
        lockTaskChanged(context)
        // Android 9+ sets the lock a moment after the kiosk launcher asks, so the status screen's tasks are closed
        // here. Only that launcher starts lock task on this agent, so the lock's root is its task, never one of these.
        if (StatusActivity.inKiosk(context)) StatusActivity.removeTasks(context)
    }

    /** Lock task left: the guard is disarmed once nothing keeps the device in kiosk (an exit may wait on this). */
    override fun onLockTaskModeExiting(context: Context, intent: Intent) {
        super.onLockTaskModeExiting(context, intent)
        lockTaskChanged(context)
    }

    /**
     * Android notifies Device Owner when an OTA system update is downloaded/pending. Queue a single non-blocking
     * check-in so the console reflects the pending update telemetry promptly.
     */
    override fun onSystemUpdatePending(context: Context, intent: Intent, receivedTime: Long) {
        super.onSystemUpdatePending(context, intent, receivedTime)
        runAsync("queuing a check-in for pending system update") { CheckInWorker.scheduleAfterCurrentOnce(context) }
    }

    /**
     * The kiosk guard follows lock task, and so does the console: the kiosk running or not is reported at the next
     * check-in, queued here. A burst of changes (a relock loop) gives one check-in.
     */
    private fun lockTaskChanged(context: Context) {
        KioskGuardWorker.schedule(context)
        runAsync("queuing a check-in") { CheckInWorker.scheduleAfterCurrentOnce(context) }
    }

    companion object {
        /** Key in the QR `PROVISIONING_ADMIN_EXTRAS_BUNDLE` carrying the enroll token. */
        const val EXTRA_ENROLL_TOKEN = EnrollmentBundle.EXTRA_ENROLL_TOKEN

        /** Key carrying the server base URL, so one prebuilt APK serves any deployment. */
        const val EXTRA_SERVER_URL = EnrollmentBundle.EXTRA_SERVER_URL

        /** Constant fleet org id feeding the factory-reset-stable enrollment-specific id. */
        const val ORGANIZATION_ID = "mdmesh-fleet"

        /** Delegates to [com.mdmesh.agent.provisioning.setStableOrganizationId]. */
        fun setStableOrganizationId(context: Context) =
            com.mdmesh.agent.provisioning.setStableOrganizationId(context)

        /** This agent's admin component, used wherever a [ComponentName] is needed. */
        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, AdminReceiver::class.java)
    }
}
