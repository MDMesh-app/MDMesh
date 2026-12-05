package com.mdmesh.agent

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.mdmesh.agent.admin.AdminReceiver
import com.mdmesh.agent.service.WakeKeepAlive
import com.mdmesh.core.di.AgentScope
import com.mdmesh.core.kiosk.AndroidUserSetup
import com.mdmesh.core.sync.CheckInWorker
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
        // A kiosk still waiting for the setup wizard (a killed process, a reboot): off the main thread.
        scope.launch { runCatching { userSetup.resume() }.onFailure { Log.w("MdmApplication", "setup wait", it) } }
        AdminReceiver.applyNonQrProvisioning(this)
        registerReceiver(
            object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: android.content.Context, intent: android.content.Intent) {
                    AdminReceiver.applyNonQrProvisioning(ctx, allowBuildDefaults = false)
                }
            },
            android.content.IntentFilter(android.content.Intent.ACTION_APPLICATION_RESTRICTIONS_CHANGED),
        )
    }
}
