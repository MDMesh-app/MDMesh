package com.mdmesh.agent.provisioning

import android.Manifest
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.PersistableBundle
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.agent.admin.AdminReceiver
import com.mdmesh.core.config.ServerConfigStore
import com.mdmesh.core.location.LocationPermissions
import com.mdmesh.core.provisioning.EnrollmentBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BaselinePolicyTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)
    private val admin = AdminReceiver.componentName(app)

    @Test
    fun `applyBaselinePolicy grants agent permissions, preserves prompt policy, and stays idempotent`() {
        shadowOf(dpm).setDeviceOwner(admin)

        applyBaselinePolicy(app)
        applyBaselinePolicy(app)

        val expectedPerms = listOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_PHONE_NUMBERS,
            Manifest.permission.POST_NOTIFICATIONS,
        ) + LocationPermissions.forThisDevice()

        expectedPerms.forEach { perm ->
            assertEquals(
                "permission $perm granted",
                DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
                dpm.getPermissionGrantState(admin, app.packageName, perm),
            )
        }
        assertEquals(
            DevicePolicyManager.PERMISSION_POLICY_PROMPT,
            dpm.getPermissionPolicy(admin),
        )
    }

    @Test
    fun `applyBaselinePolicy is a no-op when app is not Device Owner`() {
        applyBaselinePolicy(app)

        // Become Device Owner only after the call so getPermissionGrantState can read back
        // that nothing was granted while not Device Owner.
        shadowOf(dpm).setDeviceOwner(admin)
        assertEquals(
            DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT,
            dpm.getPermissionGrantState(admin, app.packageName, Manifest.permission.ACCESS_FINE_LOCATION),
        )
    }

    @Test
    fun `GetProvisioningModeActivity saves serverUrl via EnrollmentBundle and preserves extras`() {
        val extras = PersistableBundle().apply {
            putString(EnrollmentBundle.EXTRA_SERVER_URL, "  https://mdm.acme.test/path/  ")
            putString(EnrollmentBundle.EXTRA_ENROLL_TOKEN, "tok-123")
        }
        val intent = Intent(app, GetProvisioningModeActivity::class.java)
            .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, extras)

        val controller = Robolectric.buildActivity(GetProvisioningModeActivity::class.java, intent).create()
        val shadowActivity = shadowOf(controller.get())

        assertEquals("https://mdm.acme.test", ServerConfigStore(app).baseUrl())
        assertEquals(android.app.Activity.RESULT_OK, shadowActivity.resultCode)
        val resultExtras = EnrollmentBundle.adminExtras(shadowActivity.resultIntent)
        assertNotNull(resultExtras)
        assertEquals(
            EnrollmentBundle("https://mdm.acme.test/path/", "tok-123"),
            EnrollmentBundle.from(resultExtras),
        )
    }

    @Test
    fun `AdminReceiver onProfileProvisioningComplete applies baseline and saves serverUrl`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        shadowOf(dpm).setDeviceOwner(admin)
        val extras = PersistableBundle().apply {
            putString(AdminReceiver.EXTRA_SERVER_URL, "https://qr.acme.test/")
        }
        val intent = Intent().putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, extras)

        AdminReceiver().onProfileProvisioningComplete(app, intent)

        assertEquals("https://qr.acme.test", ServerConfigStore(app).baseUrl())
        assertEquals(
            DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
            dpm.getPermissionGrantState(admin, app.packageName, Manifest.permission.ACCESS_FINE_LOCATION),
        )
    }

    @Test
    fun `AdminReceiver extra constants delegate to EnrollmentBundle`() {
        assertEquals(EnrollmentBundle.EXTRA_SERVER_URL, AdminReceiver.EXTRA_SERVER_URL)
        assertEquals(EnrollmentBundle.EXTRA_ENROLL_TOKEN, AdminReceiver.EXTRA_ENROLL_TOKEN)
    }
}
