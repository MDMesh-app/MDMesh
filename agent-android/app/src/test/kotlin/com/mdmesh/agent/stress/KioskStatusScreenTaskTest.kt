package com.mdmesh.agent.stress

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import com.mdmesh.agent.StatusActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAppTask

/**
 * No status-screen task outlives a kiosk taking the screen (#314, Android 11): a launch would bring it forward with
 * its old window drawn before it closes.
 */
class KioskStatusScreenTaskTest : KioskHarness() {

    private fun task(activity: String): ActivityManager.AppTask = ShadowAppTask.newInstance().also {
        shadowOf(it).setTaskInfo(
            ActivityManager.RecentTaskInfo().apply {
                baseIntent = Intent().setComponent(ComponentName(app.packageName, activity))
            },
        )
    }

    private val status = task(StatusActivity::class.java.name)
    private val otherTask = task("com.mdmesh.agent.provisioning.AdminPolicyComplianceActivity")

    private fun removed(t: ActivityManager.AppTask) = shadowOf(t).isFinishedAndRemoved

    private fun appTasks(vararg tasks: ActivityManager.AppTask) =
        shadowOf(app.getSystemService(ActivityManager::class.java)).setAppTasks(tasks.toList())

    @Test fun enteringAKioskRemovesTheStatusScreenTaskOnly() {
        appTasks(status, otherTask)
        launch(null)
        assertFalse("no kiosk: the status screen stays", removed(status))

        saveKiosk(grid) // Return to kiosk on the device, or the console's kiosk.enter
        settle()

        assertTrue(removed(status))
        assertFalse(removed(otherTask))
    }

    @Test fun aTaskFromTheLauncherEntryIsRemovedToo() {
        val legacy = task("com.mdmesh.agent.MainActivity") // an older agent's status screen, or the entry's own task
        appTasks(legacy)
        launch(grid)
        assertTrue(removed(legacy))
    }

    @Test fun screenPinningIsNoKioskAndLeavesTheStatusScreen() {
        appTasks(status)
        shadowOf(app.getSystemService(ActivityManager::class.java))
            .setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_PINNED)
        launch(grid)
        assertFalse(removed(status))
    }

    @Test fun aStatusScreenOpenedBehindARunningKioskIsRemovedWhenTheKioskComesBack() {
        launch(single)
        appTasks(status)

        coverAndReturn()

        assertTrue(removed(status))
    }
}
