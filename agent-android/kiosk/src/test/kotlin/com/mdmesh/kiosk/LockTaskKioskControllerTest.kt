package com.mdmesh.kiosk

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.devicepolicy.DpmWrites
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The controller's lock-task and restriction writes reach DevicePolicyManager, and the exit undoes the entry. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LockTaskKioskControllerTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)
    private val users = app.getSystemService(UserManager::class.java)
    private val admin = ComponentName(app, "com.mdmesh.agent.admin.AdminReceiver")
    private val controller = LockTaskKioskController(DpmWrites(dpm, admin, users))
    private val home = ComponentName(app, "com.mdmesh.agent.KioskHomeAlias")

    @Before fun owner() {
        shadowOf(dpm).setDeviceOwner(admin)
    }

    @Test fun `entry allowlists the kiosk and our package, and exit clears the allowlist and features`() {
        val features = DevicePolicyManager.LOCK_TASK_FEATURE_HOME
        assertEquals(KioskResult.Ok, controller.enter(home, listOf("com.kiosk"), features))
        assertEquals(setOf("com.kiosk", app.packageName), dpm.getLockTaskPackages(admin).toSet())
        assertEquals(features, dpm.getLockTaskFeatures(admin))

        assertEquals(KioskResult.Ok, controller.exit())
        assertEquals(emptyList<String>(), dpm.getLockTaskPackages(admin).toList())
        assertEquals(DevicePolicyManager.LOCK_TASK_FEATURE_NONE, dpm.getLockTaskFeatures(admin))
    }

    @Test fun `volume and Safe Mode are blocked and allowed again`() {
        controller.setVolumeLocked(true)
        controller.setSafeModeBlocked(true)
        assertEquals(true, users.hasUserRestriction(UserManager.DISALLOW_ADJUST_VOLUME))
        assertEquals(true, users.hasUserRestriction(UserManager.DISALLOW_SAFE_BOOT))
        controller.setVolumeLocked(false)
        controller.setSafeModeBlocked(false)
        assertEquals(false, users.hasUserRestriction(UserManager.DISALLOW_ADJUST_VOLUME))
        assertEquals(false, users.hasUserRestriction(UserManager.DISALLOW_SAFE_BOOT))
    }
}
