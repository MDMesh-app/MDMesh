package com.mdmesh.agent.admin

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import com.mdmesh.agent.StatusActivity
import com.mdmesh.agent.service.CheckInService
import com.mdmesh.agent.service.runAsync
import com.mdmesh.core.config.ServerConfigStore
import com.mdmesh.core.location.LocationPermissions
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.sync.CheckInWorker
import com.mdmesh.core.sync.KioskGuardWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock

/**
 * Device-admin / Device-Owner receiver — the component named when binding the DPC
 * (`dpm set-device-owner com.mdmesh.agent/.admin.AdminReceiver`).
 *
 * Keep this thin: it reacts to admin lifecycle events and delegates real work to the
 * injected graph. The signing certificate of the app that owns this receiver is what
 * the DO binding is tied to — see the release signing note in `app/build.gradle.kts`.
 */
@Suppress("TooManyFunctions")
class AdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        // Admin (and, when provisioned this way, Device Owner) is now active.
        setStableOrganizationId(context)
        grantLocationAccess(context)
        protectAgentProcess(context)
        val hasQrBundle = intent.hasExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE)
        if (hasQrBundle) markQrProvisioned(context)
        applyNonQrProvisioning(context, allowBuildDefaults = !hasQrBundle)
        CheckInWorker.schedule(context)
    }

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        super.onProfileProvisioningComplete(context, intent)
        markQrProvisioned(context)
        // Fully-managed provisioning finished. Set the org id FIRST so getEnrollmentSpecificId()
        // is populated before the first check-in reports the hardware id (see HardwareIdCollector).
        setStableOrganizationId(context)
        grantLocationAccess(context)
        protectAgentProcess(context)
        // Capture the server URL from the QR bundle BEFORE any check-in, so one prebuilt APK can
        // serve any deployment (it falls back to the baked URL only when absent — dev/ADB).
        ServerConfigStore(context.applicationContext).save(extrasString(intent, EXTRA_SERVER_URL))
        // Capture the single-use enroll token handed in via the QR provisioning bundle, then
        // trigger an immediate check-in so the device enrolls within seconds rather than on the
        // periodic cycle.
        CheckInWorker.schedule(context)

        val token = extrasToken(intent)
        if (token.isNullOrBlank()) {
            // On Android 12+ the token reaches AdminPolicyComplianceActivity instead, which starts the service once
            // it is saved; starting it here would only race that save.
            CheckInWorker.scheduleNow(context)
            return
        }
        // EnrollTokenStore.save is suspend; keep the receiver alive while it persists.
        runAsync("saving the enrollment token") {
            try {
                AgentDataStores.stores(context).enrollTokenStore().save(token)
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
     * The kiosk guard follows lock task, and so does the console: the kiosk running or not is reported at the next
     * check-in, queued here. A burst of changes (a relock loop) gives one check-in.
     */
    private fun lockTaskChanged(context: Context) {
        KioskGuardWorker.schedule(context)
        runAsync("queuing a check-in") { CheckInWorker.scheduleAfterCurrentOnce(context) }
    }

    /**
     * As Device Owner, silently grant location permission (incl. background) and turn location
     * services on, so the agent can report device location for telemetry without any user prompt.
     */
    private fun grantLocationAccess(context: Context) {
        runCatching {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return
            val pkg = context.packageName
            if (!dpm.isDeviceOwnerApp(pkg)) return
            val admin = componentName(context)
            LocationPermissions.forThisDevice().forEach { perm ->
                runCatching {
                    dpm.setPermissionGrantState(
                        admin, pkg, perm, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
                    )
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { dpm.setLocationEnabled(admin, true) }
            }
        }
    }

    /**
     * As Device Owner, exempt the agent itself from user/OEM "app control": force-stop, and the
     * background restrictions OEM battery managers (notably Samsung's app sleep) apply to unused
     * apps. A force-stopped app receives NO broadcasts — not even BOOT_COMPLETED — which severs
     * management permanently until someone taps the app. API 30+; idempotent.
     */
    private fun protectAgentProcess(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return
            if (!dpm.isDeviceOwnerApp(context.packageName)) return
            dpm.setUserControlDisabledPackages(componentName(context), listOf(context.packageName))
        }
    }

    private fun extrasToken(intent: Intent): String? = extrasString(intent, EXTRA_ENROLL_TOKEN)

    @Suppress("DEPRECATION") // typed getParcelableExtra is API 33+; we support minSdk 24
    private fun extrasString(intent: Intent, key: String): String? {
        val bundle = intent.getParcelableExtra<PersistableBundle>(
            DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE,
        )
        return bundle?.getString(key)
    }

    companion object {
        /** Key in the QR `PROVISIONING_ADMIN_EXTRAS_BUNDLE` carrying the enroll token. */
        const val EXTRA_ENROLL_TOKEN = "com.mdmesh.ENROLL_TOKEN"

        /** Key carrying the server base URL, so one prebuilt APK serves any deployment. */
        const val EXTRA_SERVER_URL = "com.mdmesh.SERVER_URL"

        /** Constant fleet org id feeding the factory-reset-stable enrollment-specific id. */
        const val ORGANIZATION_ID = "mdmesh-fleet"
        
        /** Key carrying comma-separated package names to hide on activation. */
        const val EXTRA_HIDE_PACKAGES = "com.mdmesh.HIDE_PACKAGES"


        /**
         * Set a fleet-wide, constant organization id so [DevicePolicyManager.getEnrollmentSpecificId]
         * returns a stable per-device id. The enrollment-specific id is derived from this org id + our
         * DPC package + a hardware identifier, and — unlike `ANDROID_ID` — is **stable across factory
         * resets**, which is what lets the server de-duplicate a wiped-and-re-enrolled device. Using one
         * constant id for the whole fleet keeps each physical device's id stable while still differing
         * between devices. It must be set before the first enroll reports the hardware id, so every
         * provisioning entry point calls it. Idempotent: it can only be set once per owner session, so a
         * repeat call throws and is swallowed. API 31+.
         */
        fun setStableOrganizationId(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
            runCatching {
                val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                if (dpm != null && dpm.isDeviceOwnerApp(context.packageName)) dpm.setOrganizationId(ORGANIZATION_ID)
            }
        }

        /** This agent's admin component, used wherever a [ComponentName] is needed. */
        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, AdminReceiver::class.java)
        
        /**
         * Supports headless / non-QR provisioning (e.g. AOSP / GrapheneOS via `dpm set-device-owner`):
         * reads parameters from Managed Configurations (`getApplicationRestrictions`) first, falling
         * back to optional build-time defaults (`BuildConfig`) when baked into a custom build.
         */
        private fun markQrProvisioned(context: Context) {
            context.applicationContext.getSharedPreferences("non_qr_provisioning", Context.MODE_PRIVATE)
                .edit().putBoolean("qr_provisioned", true).apply()
        }

        fun applyNonQrProvisioning(context: Context, allowBuildDefaults: Boolean = true): kotlinx.coroutines.Job? {
            val appCtx = context.applicationContext
            val dpm = appCtx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            val pkg = appCtx.packageName
            if (dpm == null || !dpm.isDeviceOwnerApp(pkg)) return null
            setStableOrganizationId(appCtx)
            val admin = componentName(appCtx)

            return CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    val shouldSchedule = com.mdmesh.core.sync.EnrollmentManager.mutex.withLock {
                        applyNonQrLocked(appCtx, dpm, admin, pkg, allowBuildDefaults)
                    }
                    if (shouldSchedule) {
                        CheckInWorker.scheduleNow(appCtx)
                        CheckInService.start(appCtx)
                    }
                }.onFailure { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                }
            }
        }

        private fun hideConfiguredPackages(
            dpm: DevicePolicyManager,
            admin: ComponentName,
            pkg: String,
            hidePackages: String?,
        ) {
            hidePackages?.split(',')
                ?.map(String::trim)
                ?.filter { it.isNotEmpty() && it != pkg }
                ?.forEach { target -> runCatching { dpm.setApplicationHidden(admin, target, true) } }
        }

        @Suppress("CyclomaticComplexMethod")
        private suspend fun applyNonQrLocked(
            appCtx: Context,
            dpm: DevicePolicyManager,
            admin: ComponentName,
            pkg: String,
            allowBuildDefaults: Boolean,
        ): Boolean {
            val prefs = appCtx.getSharedPreferences("non_qr_provisioning", Context.MODE_PRIVATE)
            val useBuildDefaults = allowBuildDefaults && !prefs.getBoolean("qr_provisioned", false)
            val restrictions = runCatching { dpm.getApplicationRestrictions(admin, pkg) }.getOrNull()
            fun resolve(key: String, fallback: String): String? =
                restrictions?.getString(key)?.takeIf { it.isNotBlank() }
                    ?: fallback.takeIf { useBuildDefaults && it.isNotBlank() }

            val managedUrl = restrictions?.getString(EXTRA_SERVER_URL)?.takeIf { it.isNotBlank() }
            val enrollToken = resolve(EXTRA_ENROLL_TOKEN, com.mdmesh.agent.BuildConfig.MDM_ENROLL_TOKEN)
            val hidePackages = resolve(EXTRA_HIDE_PACKAGES, com.mdmesh.agent.BuildConfig.MDM_HIDE_PACKAGES)
            hideConfiguredPackages(dpm, admin, pkg, hidePackages)

            val stores = AgentDataStores.stores(appCtx)
            val isEnrolled = !stores.deviceIdStore().deviceId.first().isNullOrBlank()
            val serverStore = ServerConfigStore(appCtx)
            val prevUrl = serverStore.baseUrl()

            return if (isEnrolled || (managedUrl != null && !serverStore.save(managedUrl))) {
                false
            } else {
                val urlChanged = managedUrl != null && serverStore.baseUrl() != prevUrl
                val tokenStore = stores.enrollTokenStore()
                val lastApplied = prefs.getString("last_applied_token", null)
                val canApplyToken = tokenStore.token().isNullOrBlank() ||
                    (lastApplied != null && lastApplied != enrollToken)
                val tokenChanged = if (!enrollToken.isNullOrBlank() && canApplyToken) {
                    prefs.edit().putString("last_applied_token", enrollToken).commit()
                    tokenStore.save(enrollToken)
                    true
                } else {
                    false
                }
                tokenChanged || (urlChanged && !tokenStore.token().isNullOrBlank())
            }
        }
    }
}
