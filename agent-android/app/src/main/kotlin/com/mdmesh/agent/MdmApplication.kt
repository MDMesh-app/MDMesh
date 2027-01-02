package com.mdmesh.agent

import android.app.Application
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.mdmesh.agent.provisioning.EnrollmentHideDevice
import com.mdmesh.agent.service.WakeKeepAlive
import com.mdmesh.core.di.AgentScope
import com.mdmesh.core.kiosk.AndroidUserSetup
import com.mdmesh.core.kiosk.KioskGuard
import com.mdmesh.core.kiosk.SetupQuiet
import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.core.schedule.ScheduleLoadState
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.store.DeviceIdStore
import com.mdmesh.core.sync.CheckInWorker
import com.mdmesh.core.sync.KioskGuardWorker
import com.mdmesh.kiosk.OverlayAccess
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Hilt application root. Also supplies the Hilt-aware [HiltWorkerFactory] so
 * WorkManager can construct injected workers ([CheckInWorker]), and schedules the
 * periodic check-in on startup.
 */
@HiltAndroidApp
class MdmApplication : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var userSetup: AndroidUserSetup
    @Inject lateinit var setupQuiet: SetupQuiet
    @Inject lateinit var kioskGuard: KioskGuard
    @Inject lateinit var scheduleStore: CheckInScheduleStore
    @Inject lateinit var configStateStore: ConfigStateStore
    @Inject lateinit var deviceIdStore: DeviceIdStore
    @Inject @AgentScope lateinit var scope: CoroutineScope

    @VisibleForTesting
    internal var startupReconcileJob: Job? = null
        private set

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            // Without it, WorkManager ends the process when it can't open its database (a full disk, a corrupt
            // file). The wake alarm and the check-in service work without WorkManager.
            .setInitializationExceptionHandler { Log.e(TAG, "WorkManager could not start", it) }
            .build()

    override fun onCreate() {
        super.onCreate()
        val handledBeforeReconcile = CheckInWorker.currentStartupHandledSeq
        // The alarm first, and each step on its own: whatever fails after it, the device still wakes to check in.
        guarded("wake alarm schedule") { WakeKeepAlive.schedule(this) }
        guarded("periodic check-in schedule") { CheckInWorker.schedule(this) } // periodic reconcile (WorkManager floor)
        // Overlay access is read again once per process, and whenever a kiosk app's changes (KioskGuard).
        guarded("overlay access watch") {
            OverlayAccess(this).watch { pkg ->
                guarded("overlay access change") { // on a binder thread
                    if (kioskGuard.overlayAccessChanged(pkg)) KioskGuardWorker.schedule(this)
                }
            }
        }
        guarded("kiosk guard schedule") { KioskGuardWorker.schedule(this) }
        scope.launch {
            deviceIdStore.loadedId.collect { id ->
                if (!id.isNullOrBlank() && scheduleStore.state.value is ScheduleLoadState.Scheduled) {
                    runCatching { WakeKeepAlive.schedule(this@MdmApplication) }
                        .onFailure { Log.w(TAG, "wake alarm schedule on identity load", it) }
                }
            }
        }
        startupReconcileJob = scope.launch(Dispatchers.IO) {
            runStartupReconcile(handledBeforeReconcile)
        }
        // A kiosk still waiting for the setup wizard (a killed process, a reboot): off the main thread.
        scope.launch { runCatching { userSetup.resume() }.onFailure { Log.w(TAG, "setup wait", it) } }
        // Crash dialogs held back since enrollment, lifted once setup completed or the wait's cap passed.
        scope.launch { runCatching { setupQuiet.resume() }.onFailure { Log.w(TAG, "setup quiet", it) } }
        // The wizard restarts after enrollment hid an OEM's setup apps, if a process death cut them short.
        scope.launch {
            runCatching { EnrollmentHideDevice.resume(this@MdmApplication, setupQuiet, scope) }
                .onFailure { Log.w(TAG, "enrollment hide", it) }
            runCatching { EnrollmentHideDevice.homeRecovery(this@MdmApplication).check() }
                .onFailure { Log.w(TAG, "launcher recovery", it) }
        }
    }

    /** Runs one startup step; a failing one is logged and never stops the next, nor the process. */
    private inline fun guarded(what: String, step: () -> Unit) {
        runCatching(step).onFailure { Log.w(TAG, what, it) }
    }

    @VisibleForTesting
    internal suspend fun runStartupReconcile(handledBeforeReconcile: Long) {
        // Reconcile schedule copies against delivered/saved config history BEFORE queuing the startup
        // check-in or arming WakeKeepAlive for the schedule (until then only its plain 10-minute alarm is set), so an
        // empty schedule store cannot open a temporary unrestricted contact window on cold start.
        runCatching { scheduleStore.reconcileWithConfig(configStateStore) }
            .onFailure { Log.w(TAG, "schedule reconciliation", it) }
        if (scheduleStore.state.value is ScheduleLoadState.Scheduled && !deviceIdStore.isLoaded) {
            runCatching { deviceIdStore.current() }
                .onFailure { Log.w(TAG, "identity load for schedule", it) }
        }
        // Unique `mdm-checkin-start` work with KEEP (never REPLACE, never retry-backed-off) so active
        // enrollment workers are never cancelled, offline restarts coalesce to 1, and stale retry backoff
        // on `mdm-checkin-now` never delays startup contact. Passing `handledBeforeReconcile` suppresses
        // duplicate root enqueue when a waiting `START_NAME` worker already handled this process's startup.
        runCatching { CheckInWorker.scheduleAfterStartupReconcile(this@MdmApplication, handledBeforeReconcile) }
            .onFailure { Log.w(TAG, "start check-in schedule", it) }
        runCatching { WakeKeepAlive.schedule(this@MdmApplication) }
            .onFailure { Log.w(TAG, "wake alarm schedule", it) }
    }

    private companion object {
        const val TAG = "MdmApplication"
    }
}
