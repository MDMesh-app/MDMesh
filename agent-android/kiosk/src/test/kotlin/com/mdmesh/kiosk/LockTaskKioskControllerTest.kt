package com.mdmesh.kiosk

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.devicepolicy.DpmWrites
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDevicePolicyManager

/** The controller's lock-task and restriction writes reach DevicePolicyManager, and the exit undoes the entry. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [LockTaskKioskControllerTest.RecordingDpm::class])
class LockTaskKioskControllerTest {
    @Implements(DevicePolicyManager::class)
    class RecordingDpm : ShadowDevicePolicyManager() {
        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setStatusBarDisabled(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
            disabled: Boolean,
        ): Boolean {
            statusBarCalls += disabled
            if (throwOnStatusBar) throw SecurityException("not device owner")
            return !refuseStatusBar
        }

        companion object {
            val statusBarCalls = mutableListOf<Boolean>()
            var refuseStatusBar = false
            var throwOnStatusBar = false
        }
    }

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)
    private val users = app.getSystemService(UserManager::class.java)
    private val admin = ComponentName(app, "com.mdmesh.agent.admin.AdminReceiver")
    private val controller = LockTaskKioskController(DpmWrites(dpm, admin, users))
    private val home = ComponentName(app, "com.mdmesh.agent.KioskHomeAlias")

    @Before fun owner() {
        shadowOf(dpm).setDeviceOwner(admin)
        RecordingDpm.statusBarCalls.clear()
        RecordingDpm.refuseStatusBar = false
        RecordingDpm.throwOnStatusBar = false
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

    @Test fun `statusBarDisabled routes through DpmWrites and handles refusal, SecurityException, and non-DO`() {
        assertEquals(KioskResult.Ok, controller.setStatusBarDisabled(true))
        assertEquals(KioskResult.Ok, controller.setStatusBarDisabled(false))
        assertEquals(listOf(true, false), RecordingDpm.statusBarCalls)

        RecordingDpm.refuseStatusBar = true
        val refused = controller.setStatusBarDisabled(false)
        assertTrue(refused is KioskResult.Failed)

        RecordingDpm.refuseStatusBar = false
        RecordingDpm.throwOnStatusBar = true
        val thrown = controller.setStatusBarDisabled(false)
        assertEquals(KioskResult.Failed("not device owner"), thrown)

        RecordingDpm.statusBarCalls.clear()
        RecordingDpm.throwOnStatusBar = false
        shadowOf(dpm).setDeviceOwner(null)
        assertEquals(KioskResult.Unsupported, controller.setStatusBarDisabled(false))
        assertEquals(emptyList<Boolean>(), RecordingDpm.statusBarCalls)
    }
}
