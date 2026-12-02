package com.mdmesh.agent

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.mdmesh.agent.provisioning.FileProvisioning
import com.mdmesh.agent.service.CheckInService
import com.mdmesh.agent.ui.DialogSlot
import com.mdmesh.agent.ui.MdmDialog
import com.mdmesh.agent.ui.StatusScreen
import com.mdmesh.core.action.NotificationPermissionAccess
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * MDMesh agent status screen. Never shown inside a kiosk: it opens through [LaunchActivity], which draws nothing and
 * doesn't open it while a kiosk is active, and it closes itself when a kiosk is active anyway.
 *
 * Shows the real managed state — Device-Owner status, server-issued device id, kiosk state,
 * and the server URL — so a person looking at the device can see it's managed by MDMesh.
 * The state lives in [StatusViewModel] (one [com.mdmesh.agent.ui.StatusUiState]); [StatusScreen] draws it.
 */
@AndroidEntryPoint
class StatusActivity : ComponentActivity() {

    @Inject lateinit var notificationPermission: NotificationPermissionAccess

    private val model: StatusViewModel by viewModels()
    /** The Return to kiosk confirmation; reopened after a rotation. */
    private val dialogs = DialogSlot("dialog")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (closedOverKiosk()) return
        setContentView(R.layout.activity_status)
        val screen = StatusScreen(this, onReturn = ::confirmReturnToKiosk, onCopy = model::copy)
        screen.render(model.state.value)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.state.collect(screen::render)
            }
        }
        // Grant our own POST_NOTIFICATIONS as Device Owner BEFORE starting the foreground
        // service, so the "MDMesh active" notification is visible on Android 13+.
        notificationPermission.ensure()
        // NOTE: we intentionally do NOT pop the battery-optimization request dialog here. As a
        // foreground-service Device Owner we survive Doze well enough, and that full-screen system
        // dialog used to sit on top and pause the kiosk launcher, so a kiosk.enter wouldn't take
        // visible effect until the user dismissed it. There is no public Device-Owner API to grant
        // the Doze exemption silently, so the safest behaviour is to not interrupt.
        // Start the near-real-time command channel (foreground poll loop). Starting from the
        // launcher activity keeps us in the foreground-start allowance on Android 12+.
        ContextCompat.startForegroundService(this, Intent(this, CheckInService::class.java))
        // Reopen the confirmation a rotation closed, if returning is still possible (the button says so).
        dialogs.restore(savedInstanceState)
        if (dialogs.takeRestored() == DIALOG_RETURN && model.state.value.kiosk.returnEnabled) confirmReturnToKiosk()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        dialogs.save(outState)
    }

    override fun onResume() {
        super.onResume()
        if (closedOverKiosk()) return
        model.refresh()
        // `adb shell am start` after pushing enroll.json reaches a running agent here (Application.onCreate is past).
        FileProvisioning.importInBackground(this)
    }

    /**
     * Closes this screen when the device is locked in a kiosk: a start from inside the app, or a kiosk entered while it
     * opened. It runs before the content is drawn, though Android may have drawn the starting window by then; launches
     * go through [LaunchActivity], which has none. This screen is the root of its own task (singleTask, own affinity),
     * so closing it and its task hands the front back to the kiosk.
     */
    private fun closedOverKiosk(): Boolean {
        val locked = inKiosk(this)
        if (locked) finishAndRemoveTask()
        // A finish the platform refuses (the task is the kiosk's root) draws the screen rather than an empty window.
        return locked && isFinishing
    }

    override fun onStop() {
        super.onStop()
        // Leaving the screen (not rotating): an old return failure no longer applies when the person comes back.
        if (!isChangingConfigurations) model.screenLeft()
    }

    override fun onDestroy() {
        dialogs.dismiss()
        super.onDestroy()
    }

    /** Ask first: returning locks the device, and some kiosks have no exit on the device at all. */
    private fun confirmReturnToKiosk() {
        if (model.state.value.kiosk.returning || dialogs.showing != null) return
        val kiosk = model.configuredKiosk() ?: return model.refresh()
        val prompt = KioskReturnPrompt.of(kiosk)
        val spec = MdmDialog.Spec(
            title = getString(prompt.title),
            message = getString(prompt.message),
            confirm = getString(prompt.confirm),
            cancel = getString(R.string.action_cancel),
            // No exit on the device: an alert-tone lock in the header and a danger confirm.
            icon = if (prompt.danger) R.drawable.ic_v2_lock else 0,
            danger = prompt.danger,
        )
        val dialog = MdmDialog.create(this, spec) {
            it.dismiss()
            model.returnToKiosk(kiosk)
        }
        dialogs.show(DIALOG_RETURN, dialog)
    }

    companion object {
        private const val DIALOG_RETURN = "return"
        private const val TAG = "StatusActivity"

        /**
         * Removes this screen's tasks; for a kiosk that has taken the screen ([KioskLauncherActivity]). A task left
         * behind the kiosk is brought forward by the next launch (an app drawer, an OEM sidebar) with its old window,
         * which shows until [onResume] closes it: about a second on Android 11. Without one, a launch shows nothing
         * ([LaunchActivity]). Matched by the task's root: this screen, or the launcher entry (a task from an agent
         * before this screen had its own affinity). Only under a lock the kiosk launcher started: removing the lock's
         * root task ends the lock.
         */
        fun removeTasks(context: Context) {
            val tasks = runCatching { context.getSystemService(ActivityManager::class.java)?.appTasks }
                .onFailure { Log.w(TAG, "status screen tasks not listed", it) }
                .getOrNull() ?: return
            for (task in tasks) {
                // A task that ended meanwhile throws; it's gone either way.
                runCatching {
                    if (task.taskInfo.baseIntent?.component?.className in ROOTS) task.finishAndRemoveTask()
                }
            }
        }

        /** A kiosk is active: lock task LOCKED. Screen pinning (PINNED) is not a kiosk. */
        fun inKiosk(context: Context): Boolean =
            context.getSystemService(ActivityManager::class.java)?.lockTaskModeState ==
                ActivityManager.LOCK_TASK_MODE_LOCKED

        /** The activities a status-screen task can have at its root: this screen and the launcher entry's alias. */
        private val ROOTS = setOf(StatusActivity::class.java.name, "com.mdmesh.agent.MainActivity")
    }
}
