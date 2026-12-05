package com.mdmesh.kiosk

import android.app.ActivityManager
import android.content.Context

/** The device's lock task mode (`ActivityManager.lockTaskModeState`), read one way everywhere. */
object LockTask {

    /** A kiosk: lock task LOCKED. Screen pinning (PINNED) is not one. */
    fun locked(context: Context): Boolean = state(context) == ActivityManager.LOCK_TASK_MODE_LOCKED

    /** Any lock task, screen pinning included: not NONE. No ActivityManager (never on a device) reads as on. */
    fun on(context: Context): Boolean = state(context) != ActivityManager.LOCK_TASK_MODE_NONE

    private fun state(context: Context): Int? =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.lockTaskModeState
}
