package com.mdmesh.kiosk

import android.app.ActivityManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** [LockTask]'s two readings of lock task mode: a kiosk (LOCKED only) and any lock task (screen pinning too). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LockTaskTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun reads(state: Int): Pair<Boolean, Boolean> {
        shadowOf(context.getSystemService(ActivityManager::class.java)).setLockTaskModeState(state)
        return LockTask.locked(context) to LockTask.on(context)
    }

    @Test fun `none is neither`() = assertEquals(false to false, reads(ActivityManager.LOCK_TASK_MODE_NONE))

    @Test fun `locked is both`() = assertEquals(true to true, reads(ActivityManager.LOCK_TASK_MODE_LOCKED))

    @Test fun `screen pinning is on but no kiosk`() =
        assertEquals(false to true, reads(ActivityManager.LOCK_TASK_MODE_PINNED))
}
