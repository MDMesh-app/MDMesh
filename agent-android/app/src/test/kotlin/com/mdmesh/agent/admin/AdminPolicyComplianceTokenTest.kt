package com.mdmesh.agent.admin

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.PersistableBundle
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.agent.provisioning.AdminPolicyComplianceActivity
import com.mdmesh.agent.service.catchingUncaught
import com.mdmesh.agent.stress.StoreCorruption
import com.mdmesh.core.store.AgentDataStores
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The QR's enrollment token, on Android 12+: a save the storage refuses is logged, and the device still checks in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AdminPolicyComplianceTokenTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val storage by lazy { StoreCorruption(app) }

    @Before fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val dpm = app.getSystemService(DevicePolicyManager::class.java)
        shadowOf(dpm).setDeviceOwner(AdminReceiver.componentName(app))
    }

    private fun checkInQueued() = WorkManager.getInstance(app).getWorkInfosForUniqueWork("mdm-checkin-now").get()
        .isNotEmpty()

    @Test fun `a token save that fails ends no process and still queues the check-in`() {
        storage.unreadable(AgentDataStores.ENROLL)
        val extras = PersistableBundle().apply { putString(AdminReceiver.EXTRA_ENROLL_TOKEN, "enroll-token") }
        val intent = Intent(app, AdminPolicyComplianceActivity::class.java)
            .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, extras)

        val uncaught = catchingUncaught {
            Robolectric.buildActivity(AdminPolicyComplianceActivity::class.java, intent).create()
            storage.eventually("the check-in queued") { checkInQueued() }
        }

        assertNull(uncaught)
    }
}
