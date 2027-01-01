package com.mdmesh.agent.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import com.mdmesh.agent.provisioning.EnrollmentHideDevice
import com.mdmesh.core.config.ConfigApplier
import com.mdmesh.core.di.AgentScope
import com.mdmesh.core.install.InstallManager
import com.mdmesh.core.kiosk.AndroidUserSetup
import com.mdmesh.core.kiosk.SetupQuiet
import com.mdmesh.core.schedule.ScheduleGate
import com.mdmesh.core.store.DeviceIdStore
import com.mdmesh.core.sync.CheckInCoordinator
import com.mdmesh.core.sync.Heartbeat
import com.mdmesh.core.sync.PendingResults
import com.mdmesh.core.sync.SyncStatus
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.proto.EventType
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject

/**
 * Fired by the [WakeKeepAlive] doze-proof alarm. Does a single check-in (delivering any pending
 * commands during the Doze maintenance window) and reschedules the next alarm. Uses `goAsync`, released when the
 * check-in ends or at [Heartbeat.DEADLINE_MS]; a longer check-in carries on in the agent's scope under a bounded
 * wakelock. When a check-in is already running it hands the request to it (that one checks in once more when it
 * ends) instead of waiting for the lock.
 *
 * The check-in itself does not depend on the foreground service. The receiver also restarts that service if Android
 * stopped it (allowed from the background for a Device Owner; a refusal changes nothing else).
 *
 * It fires with or without a network, so it is also where a `wifiRadio` Off after which the device could not reach
 * the server is undone ([ConfigApplier.selfHealWifiRadio]). Wi-Fi still has to connect after that, so a healed
 * device usually reaches the server on a later check-in, not this one. A strict Private DNS host is undone the same
 * way ([ConfigApplier.selfHealPrivateDns]), with an event for the admin.
 *
 * It is also the clock of a kiosk waiting for the setup wizard ([AndroidUserSetup.resume]): the wait is released here
 * once its cap has passed, under this heartbeat's wakelock. So are crash dialogs held back during setup ([SetupQuiet]),
 * and the launchers the enrollment hid, if no other is left ([com.mdmesh.core.kiosk.HomeRecovery]).
 */
@AndroidEntryPoint
class KeepAliveReceiver : BroadcastReceiver() {

    @Inject lateinit var coordinator: CheckInCoordinator
    @Inject lateinit var configApplier: ConfigApplier
    @Inject lateinit var syncStatus: SyncStatus
    @Inject lateinit var installManager: InstallManager
    @Inject lateinit var userSetup: AndroidUserSetup
    @Inject lateinit var setupQuiet: SetupQuiet
    @Inject lateinit var scheduleGate: ScheduleGate
    @Inject lateinit var deviceIdStore: DeviceIdStore
    @Inject lateinit var pendingResults: PendingResults
    @Inject lateinit var eventSink: EventSink
    @Inject @AgentScope lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        // Re-arm the next alarm BEFORE the check-in (FLAG_UPDATE_CURRENT makes it idempotent):
        // if the check-in hangs or the process is killed mid-flight, the heartbeat chain survives.
        WakeKeepAlive.schedule(context)
        // Bring the foreground service back if an OEM killed it: it keeps this process (and any install the check-in
        // below starts) from being frozen or killed once the broadcast is released, and restores the instant channel.
        // Started "from heartbeat": no check-in of its own (the one below is it) and no grace window. A running
        // service only re-posts its notification; a Device Owner may start it from the background, and where that is
        // refused, nothing else changes.
        CheckInService.start(context, fromHeartbeat = true)
        val release = keepAlive()
        Heartbeat.launch(
            scope = scope,
            hooks = Heartbeat.Hooks(
                onError = { Log.w(TAG, "heartbeat check-in failed", it) }, // transient — the next heartbeat retries
                onLate = { Log.i(TAG, "heartbeat still running at its deadline; broadcast released, it goes on") },
                finish = release,
                keepAwake = { timeoutMs -> wakeLock(context, timeoutMs) },
            ),
        ) {
            runCatching { userSetup.resume() }.onFailure { Log.w(TAG, "setup wait check failed", it) }
            runCatching { setupQuiet.resume() }.onFailure { Log.w(TAG, "setup quiet check failed", it) }
            runCatching { EnrollmentHideDevice.homeRecovery(context).check() }
                .onFailure { Log.w(TAG, "launcher recovery check failed", it) }
            // Removes an APK leftover of this process once it is old enough (rate-limited), so that doesn't wait
            // for another install or a restart.
            Heartbeat.checkIn(
                coordinator,
                { Log.i(TAG, it) },
                tidy = { installManager.sweepLeftoverDownloads(ifDue = true) },
                shouldSkipCheckIn = {
                    val id = runCatching { deviceIdStore.current() }.getOrNull() ?: deviceIdStore.cachedId
                    scheduleGate.shouldSkipRedundantHeartbeat(id, pendingResults, eventSink)
                },
            ) {
                // Resolve persisted device identity before computing self-heal schedule context so a
                // cold-start null cache is never misinterpreted as an overdue safety baseline.
                val resolvedId = runCatching { deviceIdStore.current() }.getOrNull() ?: deviceIdStore.cachedId
                val identityLoaded = deviceIdStore.isLoaded
                val schedule = { scheduleGate.selfHealContext(resolvedId, identityLoaded = identityLoaded) }
                selfHeal("wifi radio") {
                    configApplier.selfHealWifiRadio(schedule) { syncStatus.lastSuccessAtMs }
                }
                selfHeal("private DNS") {
                    if (configApplier.selfHealPrivateDns(schedule) { syncStatus.lastSuccessAtMs }) {
                        Log.w(TAG, "private DNS self-heal: $PRIVATE_DNS_FALLBACK_DETAIL")
                        eventSink.record(EventType.PRIVATE_DNS_FALLBACK, PRIVATE_DNS_FALLBACK_DETAIL)
                    }
                }
            }
            // Recompute next alarm delay after check-in / late wake so boundary or safety changes take effect.
            runCatching { WakeKeepAlive.schedule(context) }
        }
    }

    /** Runs one heal check; a failing one never stops the next, nor the check-in after them. */
    private suspend fun selfHeal(what: String, check: suspend () -> Unit) {
        try {
            check()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "$what self-heal check failed", e)
        }
    }

    /** A partial wakelock that releases itself after [timeoutMs] at the latest; returns its release. */
    private fun wakeLock(context: Context, timeoutMs: Long): () -> Unit {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mdmesh:heartbeat").apply {
            setReferenceCounted(false)
            acquire(timeoutMs)
        }
        return { runCatching { if (lock.isHeld) lock.release() } }
    }

    private companion object {
        const val TAG = "KeepAliveReceiver"
        const val PRIVATE_DNS_FALLBACK_DETAIL =
            "No contact with the server; Private DNS set to automatic until the configuration is applied again"
    }
}
