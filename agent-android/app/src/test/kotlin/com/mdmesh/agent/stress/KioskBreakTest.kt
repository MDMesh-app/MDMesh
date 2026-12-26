package com.mdmesh.agent.stress

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.provider.Settings
import com.mdmesh.agent.admin.AdminReceiver
import com.mdmesh.agent.service.BootReceiver
import com.mdmesh.core.kiosk.SetupWait
import com.mdmesh.core.store.SharedPrefsConfigStateStore
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.KioskApplyPayload
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowActivity
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * The kiosk launcher and a configuration's kiosk that waits for the setup wizard: whatever starts the launcher (the
 * system restarting HOME, which it starts locked at boot, or any app), it never locks over the wizard, while a kiosk
 * entered on purpose this run stays in.
 */
class KioskBreakTest : KioskHarness() {

    @Before fun setupUnfinished() {
        Settings.Secure.putInt(app.contentResolver, "user_setup_complete", 0)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7) // the entry mark outlives a process
    }

    private fun configure(k: KioskApplyPayload?) {
        val store = SharedPrefsConfigStateStore(app)
        if (k == null) store.clear() else store.save(ConfigApplyPayload(revision = "r".repeat(64), kiosk = k))
    }

    private fun homeClaim() =
        app.packageManager.getComponentEnabledSetting(ComponentName(app, "com.mdmesh.agent.KioskHomeAlias"))

    private fun lockTask(state: Int) =
        shadowOf(app.getSystemService(ActivityManager::class.java)).setLockTaskModeState(state)

    /**
     * A configuration's kiosk is saved (an older agent entered it, or Enter kiosk during setup before a reboot) and
     * waits for the setup wizard. Anything that starts the kiosk launcher now must not lock over the wizard.
     */
    @Test fun launcherStartedWhileTheKioskWaitsForSetupDoesNotLock() {
        configure(grid)
        launch(grid)
        assertEquals(
            "lock task over an unfinished setup wizard",
            ActivityManager.LOCK_TASK_MODE_NONE, lockTaskState(),
        )
    }

    /** At boot the system starts the kiosk HOME already locked: the launcher leaves it and releases HOME. */
    @Test fun launcherStartedLockedByTheSystemLeavesForSetup() {
        configure(grid)
        lockTask(ActivityManager.LOCK_TASK_MODE_LOCKED)

        launch(grid)

        assertEquals(ActivityManager.LOCK_TASK_MODE_NONE, lockTaskState())
        assertTrue("the launcher closes, so HOME falls to the wizard", activity.isFinishing)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, homeClaim())
    }

    /** On a device the lock can still read as on just after the launcher stops it: HOME is released all the same. */
    @Config(shadows = [LockLagShadow::class])
    @Test fun launcherLeavingForSetupReleasesHomeWhileTheLockStillReadsOn() {
        configure(grid)
        lockTask(ActivityManager.LOCK_TASK_MODE_LOCKED)

        launch(grid)

        assertTrue(activity.isFinishing)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, homeClaim())
    }

    /** Enter kiosk from the console over an unfinished setup locks, and stays locked when HOME comes back. */
    @Test fun kioskEnteredOnPurposeStaysInAcrossProcessDeath() {
        configure(grid)
        val applier = EntryPointAccessors.fromApplication(app, BootReceiver.Kiosk::class.java).kioskApplier()
        assertEquals(KioskResult.Ok, runBlocking { applier.enter(grid) })

        launch(grid)
        assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, lockTaskState())
        processDeathRestore()

        assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, lockTaskState())
    }

    /** Once the wait reaches its cap, the launcher locks over the wizard (setup never reported finished). */
    @Test fun launcherLocksOnceTheWaitReachesItsCap() {
        configure(grid)
        launch(grid)
        assertEquals(ActivityManager.LOCK_TASK_MODE_NONE, lockTaskState())

        ShadowSystemClock.advanceBy(Duration.ofMillis(SetupWait.CAP_MS))
        launch(grid)

        assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, lockTaskState())
    }

    /**
     * A launcher that locks with its app not allowlisted (a check that failed while the wait had cleared the
     * allowlist, or a stale kiosk after a racing exit) would start screen pinning, which is no kiosk: it stays
     * unlocked.
     */
    @Test fun launcherNeverPinsWhenItsAppIsNotAllowlisted() {
        val applier = EntryPointAccessors.fromApplication(app, BootReceiver.Kiosk::class.java).kioskApplier()
        assertEquals(KioskResult.Ok, runBlocking { applier.enter(grid) }) // on purpose: the check passes at once
        app.getSystemService(DevicePolicyManager::class.java)
            .setLockTaskPackages(ComponentName(app, AdminReceiver::class.java), emptyArray())

        launch(grid)

        assertEquals(ActivityManager.LOCK_TASK_MODE_NONE, lockTaskState())
    }

    /** `stopLockTask` that leaves the state as it was, like the moment before the system applies it. */
    @Implements(Activity::class)
    class LockLagShadow : ShadowActivity() {
        @Implementation override fun stopLockTask() = Unit
    }
}
