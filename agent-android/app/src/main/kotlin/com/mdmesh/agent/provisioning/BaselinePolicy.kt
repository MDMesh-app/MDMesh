package com.mdmesh.agent.provisioning

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import android.os.UserManager
import com.mdmesh.agent.admin.AdminReceiver
import com.mdmesh.core.action.ResetPasswordTokenStore
import com.mdmesh.core.location.LocationPermissions
import com.mdmesh.policy.wifi.DpmHandle

/**
 * Idempotent Device-Owner baseline setup shared across admin and provisioning entry points
 * ([AdminReceiver], [AdminPolicyComplianceActivity], and future ADB enrollment).
 *
 * Benign baseline only: sets the fleet organization id first (so `getEnrollmentSpecificId()` is
 * populated before the first enroll reports the hardware id), provisions the reset-password token,
 * silently grants the agent's own runtime permissions, enables location services (API 30+), and
 * protects the agent from force-stop / OEM app sleep (API 30+). Restrictive policies are pushed by
 * the admin via commands, never here.
 */
fun applyBaselinePolicy(context: Context) {
    val ctx = context.applicationContext
    setStableOrganizationId(ctx)
    grantAgentBaseline(ctx)
    protectAgentProcess(ctx)
}

/**
 * Sets a fleet-wide, constant organization id so [DevicePolicyManager.getEnrollmentSpecificId]
 * returns a stable per-device id across factory resets. Must be set before the first enroll reports
 * the hardware id, so every provisioning entry point calls it. Idempotent: it can only be set once
 * per owner session, so a repeat call throws and is swallowed. API 31+.
 */
fun setStableOrganizationId(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    runCatching {
        val ctx = context.applicationContext
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null && dpm.isDeviceOwnerApp(ctx.packageName)) {
            dpm.setOrganizationId(AdminReceiver.ORGANIZATION_ID)
        }
    }
}

private fun grantAgentBaseline(context: Context) {
    runCatching {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        val users = context.getSystemService(UserManager::class.java)
        val pkg = context.packageName
        if (dpm != null && users != null && dpm.isDeviceOwnerApp(pkg)) {
            val handle = DpmHandle(dpm, AdminReceiver.componentName(context), users)
            // Provision the DO reset-password token once, so device.passcodeReset works later.
            runCatching { ResetPasswordTokenStore(context, handle).ensureToken() }
            // Silently grant the agent's own telemetry, location (incl. background on Android 10+),
            // and notification (Android 13+) permissions as Device Owner. Best effort: during early
            // provisioning the agent may not yet read as Device Owner; collectors repair later too.
            baselinePermissions().forEach { perm ->
                runCatching {
                    handle.writes.grantState(pkg, perm, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
                }
            }
            // Enable location services (DO) so location and Wi-Fi SSID telemetry work on Android 10+.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { dpm.setLocationEnabled(handle.admin, true) }
            }
        }
    }
}

private fun baselinePermissions(): List<String> =
    listOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS) +
        LocationPermissions.forThisDevice() +
        listOfNotNull(
            Manifest.permission.POST_NOTIFICATIONS
                .takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU },
        )

/**
 * As Device Owner, exempts the agent itself from user/OEM "app control": force-stop, and the
 * background restrictions OEM battery managers (notably Samsung's app sleep) apply to unused apps.
 * A force-stopped app receives no broadcasts — not even `BOOT_COMPLETED` — which severs management
 * permanently until someone taps the app. API 30+; idempotent.
 */
private fun protectAgentProcess(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    runCatching {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null && dpm.isDeviceOwnerApp(context.packageName)) {
            dpm.setUserControlDisabledPackages(
                AdminReceiver.componentName(context),
                listOf(context.packageName),
            )
        }
    }
}
