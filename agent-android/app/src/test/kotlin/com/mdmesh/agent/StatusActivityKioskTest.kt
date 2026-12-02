package com.mdmesh.agent

import android.app.ActivityManager
import android.app.Application
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** The status screen never stays open inside a kiosk. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StatusActivityKioskTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun lockTask(state: Int) =
        shadowOf(app.getSystemService(ActivityManager::class.java)).setLockTaskModeState(state)

    @Test fun `opened inside a kiosk it closes before showing anything`() {
        lockTask(ActivityManager.LOCK_TASK_MODE_LOCKED)
        val activity = Robolectric.buildActivity(StatusActivity::class.java).setup().get()
        assertTrue(activity.isFinishing)
        assertNull(activity.findViewById<View>(R.id.status_device_id))
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun `brought back to the front inside a kiosk it closes`() {
        val controller = Robolectric.buildActivity(StatusActivity::class.java).setup()
        controller.pause().stop()
        lockTask(ActivityManager.LOCK_TASK_MODE_LOCKED)
        controller.restart().start().resume()
        assertTrue(controller.get().isFinishing)
    }

    @Test fun `outside a kiosk, after an exit or with a pinned screen, it opens`() {
        for (state in listOf(ActivityManager.LOCK_TASK_MODE_NONE, ActivityManager.LOCK_TASK_MODE_PINNED)) {
            lockTask(state)
            val activity = Robolectric.buildActivity(StatusActivity::class.java).setup().get()
            assertFalse(activity.isFinishing)
            assertNotNull(activity.findViewById<View>(R.id.status_device_id))
        }
    }

    @Test fun `the launcher entry opens nothing inside a kiosk and the status screen outside one`() {
        lockTask(ActivityManager.LOCK_TASK_MODE_LOCKED)
        val inKiosk = Robolectric.buildActivity(LaunchActivity::class.java).create().get()
        assertTrue(inKiosk.isFinishing)
        assertNull(shadowOf(app).nextStartedActivity)

        for (state in listOf(ActivityManager.LOCK_TASK_MODE_NONE, ActivityManager.LOCK_TASK_MODE_PINNED)) {
            lockTask(state)
            val outside = Robolectric.buildActivity(LaunchActivity::class.java).create().get()
            assertTrue(outside.isFinishing)
            assertEquals(StatusActivity::class.java.name, shadowOf(app).nextStartedActivity?.component?.className)
        }
    }

    /**
     * Android refuses the finish when the entry's task is the root of a lock (an older agent's status screen could
     * lock it). The entry then stays open, drawing nothing, behind the kiosk; a window-less one would crash on resume.
     */
    @Test fun `a refused finish leaves the entry open behind the kiosk`() {
        lockTask(ActivityManager.LOCK_TASK_MODE_LOCKED)
        val controller = Robolectric.buildActivity(LaunchActivity::class.java).create()
        ReflectionHelpers.setField(controller.get(), "mFinished", false) // what a refused finish leaves
        controller.start().resume()
        assertEquals(KioskLauncherActivity::class.java.name, shadowOf(app).nextStartedActivity?.component?.className)
    }
}
