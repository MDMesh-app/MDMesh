package com.mdmesh.agent

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.mdmesh.agent.provisioning.EnrollmentHideDevice
import com.mdmesh.agent.service.AppAccessWatch
import com.mdmesh.agent.service.WakeKeepAlive
import com.mdmesh.core.config.ConfigApplier
import com.mdmesh.core.di.AgentScope
import com.mdmesh.core.kiosk.AndroidUserSetup
import com.mdmesh.core.kiosk.KioskGuard
import com.mdmesh.core.kiosk.SetupQuiet
import com.mdmesh.core.sync.CheckInWorker
import com.mdmesh.core.sync.KioskGuardWorker
import com.mdmesh.kiosk.OverlayAccess
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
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
    @Inject lateinit var configApplier: Lazy<ConfigApplier>
    @Inject @AgentScope lateinit var scope: CoroutineScope

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        CheckInWorker.schedule(this)   // periodic reconcile (WorkManager floor)
        CheckInWorker.scheduleOnProcessStart(this) // prompt check-in on every cold start (install, reboot, kill)
        WakeKeepAlive.schedule(this)   // doze-proof reconcile heartbeat
        // Overlay access is read again once per process, and whenever a kiosk app's changes (KioskGuard).
        OverlayAccess(this).watch { pkg -> if (kioskGuard.overlayAccessChanged(pkg)) KioskGuardWorker.schedule(this) }
        KioskGuardWorker.schedule(this)
        // A kiosk still waiting for the setup wizard (a killed process, a reboot): off the main thread.
        scope.launch { runCatching { userSetup.resume() }.onFailure { Log.w("MdmApplication", "setup wait", it) } }
        // Crash dialogs held back since enrollment, lifted once setup completed or the wait's cap passed.
        scope.launch { runCatching { setupQuiet.resume() }.onFailure { Log.w("MdmApplication", "setup quiet", it) } }
        // An app installed or reinstalled while the agent runs gets its app access rule again (Android 8+ sends
        // PACKAGE_ADDED to no manifest receiver). One installed while it was dead is caught by KioskGuardWorker.
        AppAccessWatch(this) { pkg ->
            scope.launch {
                runCatching { configApplier.get().recheckAppAccess(pkg) }
                    .onFailure { Log.w("MdmApplication", "app access recheck", it) }
            }
        }.start()
        // The wizard restarts after enrollment hid an OEM's setup apps, if a process death cut them short.
        scope.launch {
            runCatching { EnrollmentHideDevice.resume(this@MdmApplication, setupQuiet, scope) }
                .onFailure { Log.w("MdmApplication", "enrollment hide", it) }
            runCatching { EnrollmentHideDevice.homeRecovery(this@MdmApplication).check() }
                .onFailure { Log.w("MdmApplication", "launcher recovery", it) }
        }
    }
}
