package com.mdmesh.agent.stress

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import com.mdmesh.agent.StatusActivity
import com.mdmesh.agent.admin.AdminReceiver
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

    private fun lockTask(state: Int) =
        shadowOf(app.getSystemService(ActivityManager::class.java)).setLockTaskModeState(state)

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

    /**
     * Upgrade: an older agent's status screen could enter lock task itself, so a lock this launcher finds already on
     * may have that task at its root. Removing it would end the kiosk.
     */
    @Test fun aLockFromAnOlderAgentKeepsItsStatusScreenTask() {
        val legacy = task("com.mdmesh.agent.MainActivity")
        appTasks(legacy)
        lockTask(ActivityManager.LOCK_TASK_MODE_LOCKED)
        launch(grid)
        coverAndReturn()
        assertFalse(removed(legacy))
    }

    /** Android 9+ sets the lock after startLockTask returns: the tasks go once the entering broadcast comes. */
    @Test fun theTasksGoOnceLockTaskIsEntered() {
        appTasks(status, otherTask)
        lockTask(ActivityManager.LOCK_TASK_MODE_LOCKED)
        AdminReceiver().onLockTaskModeEntering(app, Intent(), app.packageName)
        assertTrue(removed(status))
        assertFalse(removed(otherTask))
    }

    @Test fun screenPinningEnteredLeavesTheStatusScreen() {
        appTasks(status)
        lockTask(ActivityManager.LOCK_TASK_MODE_PINNED)
        AdminReceiver().onLockTaskModeEntering(app, Intent(), app.packageName)
        assertFalse(removed(status))
    }

    @Test fun screenPinningIsNoKioskAndLeavesTheStatusScreen() {
        appTasks(status)
        lockTask(ActivityManager.LOCK_TASK_MODE_PINNED)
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
