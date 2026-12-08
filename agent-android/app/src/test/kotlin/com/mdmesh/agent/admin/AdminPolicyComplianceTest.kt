package com.mdmesh.agent.admin

import android.app.Application
import android.app.admin.DevicePolicyManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.agent.provisioning.AdminPolicyComplianceActivity
import com.mdmesh.core.store.SharedPrefsConfigStateStore
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Enrollment leaves the device asking before an app gets a permission; MDMesh's own apps are granted later. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AdminPolicyComplianceTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)

    @Before fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        shadowOf(dpm).setDeviceOwner(AdminReceiver.componentName(app))
    }

    @Test fun `enrollment never makes the device auto-grant, and grants every app MDMesh installs`() {
        Robolectric.buildActivity(AdminPolicyComplianceActivity::class.java).create()
        assertEquals(
            DevicePolicyManager.PERMISSION_POLICY_PROMPT,
            dpm.getPermissionPolicy(AdminReceiver.componentName(app)),
        )
        assertEquals(true, SharedPrefsConfigStateStore(app).grantAllManaged)
    }
}
