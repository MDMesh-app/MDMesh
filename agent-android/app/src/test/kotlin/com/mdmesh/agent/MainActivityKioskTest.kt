package com.mdmesh.agent

import android.app.ActivityManager
import android.app.Application
import android.view.View
import androidx.test.core.app.ApplicationProvider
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

/** The status screen never stays open inside a kiosk. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityKioskTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun lockTask(state: Int) =
        shadowOf(app.getSystemService(ActivityManager::class.java)).setLockTaskModeState(state)

    @Test fun `opened inside a kiosk it closes before showing anything`() {
        lockTask(ActivityManager.LOCK_TASK_MODE_LOCKED)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(activity.isFinishing)
        assertNull(activity.findViewById<View>(R.id.status_device_id))
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun `brought back to the front inside a kiosk it closes`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        controller.pause().stop()
        lockTask(ActivityManager.LOCK_TASK_MODE_LOCKED)
        controller.restart().start().resume()
        assertTrue(controller.get().isFinishing)
    }

    @Test fun `outside a kiosk, after an exit or with a pinned screen, it opens`() {
        for (state in listOf(ActivityManager.LOCK_TASK_MODE_NONE, ActivityManager.LOCK_TASK_MODE_PINNED)) {
            lockTask(state)
            val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
            assertFalse(activity.isFinishing)
            assertNotNull(activity.findViewById<View>(R.id.status_device_id))
        }
    }
}
