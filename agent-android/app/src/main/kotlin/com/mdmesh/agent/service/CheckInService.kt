package com.mdmesh.agent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.mdmesh.agent.R
import com.mdmesh.core.action.NotificationPermissionAccess
import com.mdmesh.core.install.InstallManager
import com.mdmesh.core.install.UninstallAppsHoldHealer
import com.mdmesh.core.kiosk.KioskBackgroundPrefetchWorker
import com.mdmesh.core.power.PowerModeStore
import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.core.schedule.ScheduleEvaluator
import com.mdmesh.core.schedule.ScheduleGate
import com.mdmesh.core.schedule.ScheduleLoadState
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.store.DeviceIdStore
import com.mdmesh.core.store.DeviceIdentity
import com.mdmesh.core.store.KioskStateStore
import com.mdmesh.core.sync.CheckInCoordinator
import com.mdmesh.core.sync.CredentialsFollower
import com.mdmesh.core.sync.SyncStatus
import com.mdmesh.core.telemetry.EventLog
import com.mdmesh.core.transport.TransportManager
import com.mdmesh.core.transport.WakeSignal
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone
import javax.inject.Inject

/**
 * Foreground service that owns the **wake-to-sync** command channel.
 *
 * Power modes (see [PowerModeStore]):
 *  - **adaptive** (default, battery-saving): hold the WebSocket only while the screen is on or the
 *    device is charging; when idle on battery, drop the socket and rely on the cheap doze-proof
 *    heartbeat ([WakeKeepAlive]) for reconcile. Instant when you're using it, frugal when pocketed.
 *  - **alwaysOn**: keep the socket hot 24/7 for constant instant connectivity (higher battery cost).
 *
 * The socket decision is re-evaluated on screen, charger and network broadcasts, after a wake, when the start grace
 * ends, when the credentials change, and when the power mode changes (a `device.powerMode` command or a configuration's
 * Connectivity takes effect at once: [CredentialsFollower] follows [PowerModeStore.mode]).
 */
@AndroidEntryPoint
@Suppress("TooManyFunctions") // Foreground service lifecycle plus schedule boundary timers and wake re-evaluation.
class CheckInService : LifecycleService() {

    @Inject lateinit var coordinator: CheckInCoordinator
    @Inject lateinit var transport: TransportManager
    @Inject lateinit var identity: DeviceIdentity
    @Inject lateinit var powerModeStore: PowerModeStore
    @Inject lateinit var eventLog: EventLog
    @Inject lateinit var notificationPermission: NotificationPermissionAccess
    @Inject lateinit var installManager: InstallManager
    @Inject lateinit var uninstallAppsHoldHealer: UninstallAppsHoldHealer
    @Inject lateinit var syncStatus: SyncStatus
    @Inject lateinit var dataStores: AgentDataStores
    @Inject lateinit var scheduleStore: CheckInScheduleStore
    @Inject lateinit var scheduleGate: ScheduleGate
    @Inject lateinit var deviceIdStore: DeviceIdStore
    @Inject lateinit var kioskStateStore: KioskStateStore

    @VisibleForTesting internal var clock: () -> Instant = Instant::now
    @VisibleForTesting internal var zone: () -> ZoneId = ZoneId::systemDefault
    @VisibleForTesting internal var alarmScheduler: () -> Unit = { runCatching { WakeKeepAlive.schedule(this) } }
    @VisibleForTesting internal var openingCheckIn: () -> Unit = ::triggerOpeningCheckIn

    @Volatile private var started = false
    @Volatile private var interactiveUntil = 0L
    /** The credentials the wake socket dials with; built in onCreate, before any start reads the identity. */
    @VisibleForTesting internal lateinit var wake: CredentialsFollower
    @Volatile private var fastSyncJob: Job? = null
    @Volatile private var boundaryTimerJob: Job? = null
    @Volatile private var openingCheckInJob: Job? = null
    @Volatile private var lastScheduleOpen: Boolean? = null
    @Volatile private var lastOpeningTriggeredAt: Instant? = null
    // Reachability grace: hold the socket for a window after service start even on idle
    // battery, so a device that just booted / self-updated is instantly commandable — a reboot
    // usually means an operator is acting on it. After the window, adaptive gating resumes.
    // Not when the service is revived after Android stopped it (see StartPlan.of).
    @Volatile private var graceUntil = 0L

    @Suppress("DEPRECATION")
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action
            if (action == Intent.ACTION_TIMEZONE_CHANGED) {
                // Flush the cached JVM default TimeZone so ZoneId.systemDefault() picks up the OS change.
                TimeZone.setDefault(null)
            }
            DeviceEvents.eventFor(action, isInitialStickyBroadcast)?.let { event ->
                runCatching { eventLog.record(event) }
            }
            val timeOrZoneChanged = action == Intent.ACTION_TIME_CHANGED ||
                action == Intent.ACTION_TIMEZONE_CHANGED ||
                action == Intent.ACTION_DATE_CHANGED
            if (timeOrZoneChanged) {
                reevaluateScheduleAndWake(rearmAlarm = true)
            } else {
                wake.reevaluate() // also for the initial sticky one: brings the socket up as soon as the service starts
            }
        }
    }

    // A device that gets its network back reconnects the wake socket now instead of sitting out its backoff.
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = transport.onNetworkAvailable()
    }

    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        // First, as the receivers below use it. For the service's lifetime, a check-in that saves new credentials (the
        // one that enrolls a device a start found unenrolled, or one that recovers the secret the server holds) moves
        // the wake socket onto them at once.
        wake = CredentialsFollower(
            lifecycleScope, syncStatus.successes, identity, transport, ::socketWanted, powerModeStore.mode, ::onWake,
        )
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(android.net.ConnectivityManager.CONNECTIVITY_ACTION)
            addAction(Intent.ACTION_BATTERY_LOW)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }
        ContextCompat.registerReceiver(this, powerReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        // Observe durable schedule loads/changes and system time-zone config updates so socket, boundary timers,
        // and Doze alarms react immediately without waiting for the next heartbeat.
        lifecycleScope.launch {
            scheduleStore.state.collect { state ->
                if (state !is ScheduleLoadState.Loading) {
                    reevaluateScheduleAndWake(rearmAlarm = true)
                }
            }
        }
        lifecycleScope.launch {
            scheduleStore.environmentChanges.collect {
                reevaluateScheduleAndWake(rearmAlarm = true)
            }
        }
        lifecycleScope.launch {
            deviceIdStore.loadedId.collect { id ->
                if (!id.isNullOrBlank() && scheduleStore.state.value is ScheduleLoadState.Scheduled) {
                    reevaluateScheduleAndWake(rearmAlarm = true)
                }
            }
        }
        // Best effort: the system caps callbacks per app (API 30+ throws past it); the backoff still retries.
        runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }
            .onFailure { Log.w(TAG, "network callback not registered", it) }
        // An APK a dead process left behind would otherwise wait for the next install.
        lifecycleScope.launch { installManager.sweepLeftoverDownloads() }
        // A managed app uninstall killed mid-flight would otherwise leave DISALLOW_UNINSTALL_APPS lifted.
        lifecycleScope.launch { uninstallAppsHoldHealer.healIfStale() }
        // Read every store now: a corrupt one is recovered (and reported) at start, not when a command needs it, and
        // the mirrors of an agent upgraded from one without them are seeded (#220).
        lifecycleScope.launch { dataStores.check() }
    }

    private val connectivity: ConnectivityManager
        get() = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (!startAsForeground()) {
            // Nothing else runs: no socket, no check-in of its own. The scheduled check-ins (worker, heartbeat) go on
            // without the service.
            stopSelf()
            return START_NOT_STICKY
        }
        val first = !started
        started = true
        // Also when started again without credentials: the first sync can run before provisioning has saved the
        // enroll token, and then it is retried now rather than at the next cycle.
        val plan = StartPlan.of(
            first = first,
            starter = StartPlan.Starter.of(
                hasIntent = intent != null,
                fromHeartbeat = intent?.getBooleanExtra(EXTRA_FROM_HEARTBEAT, false) == true,
            ),
            hasCredentials = wake.current != null,
        )
        if (plan.grace) {
            graceUntil = System.currentTimeMillis() + REACHABILITY_GRACE_MS
            lifecycleScope.launch {
                delay(REACHABILITY_GRACE_MS + 1_000L)
                wake.reevaluate() // drop back to adaptive gating once the grace window lapses
            }
        }
        if (plan.loadCredentials) {
            lifecycleScope.launch {
                if (plan.initialSync) {
                    runCatching { coordinator.runOnce() } // initial sync
                        .onFailure { Log.w(TAG, "initial check-in failed", it) }
                }
                // Read identity AFTER the initial sync: on a fresh device that runOnce just
                // enrolled, so reading before it would leave blank credentials and no socket
                // until the process restarts.
                wake.load()
                // Not enrolled yet (e.g. revived before the first enrollment, so no check-in of its own): the
                // credentials follower built in onCreate picks them up as soon as a check-in saves them.
                reevaluateScheduleAndWake(rearmAlarm = true)
            }
        } else {
            // Re-evaluate socket, boundary timer, and alarm on every start when credentials already exist (M3).
            reevaluateScheduleAndWake(rearmAlarm = true)
        }
        return START_STICKY
    }

    /**
     * Hold the socket only when the schedule store is loaded, the connectivity schedule is effectively open, and
     * power rules want it. Schedule wins over alwaysOn, screen-on, charging, and start grace; outside-window
     * exceptions permit HTTP only, never the WebSocket.
     */
    @VisibleForTesting
    internal fun socketWanted(): Boolean =
        isScheduleEffectiveOpen() &&
            (powerModeStore.isAlwaysOn() || isInteractive() || isCharging() || System.currentTimeMillis() < graceUntil)

    private fun evaluateSchedule(now: Instant = clock()): ScheduleEvaluator.ScheduleEvaluation? =
        when (val s = scheduleStore.state.value) {
            ScheduleLoadState.Loading -> null
            ScheduleLoadState.Unscheduled -> ScheduleEvaluator.ScheduleEvaluation.Unscheduled
            is ScheduleLoadState.Scheduled -> {
                val id = wake.current?.deviceId ?: deviceIdStore.cachedId.orEmpty()
                ScheduleEvaluator.evaluateOrUnscheduled(s.schedule, id, now, zone)
            }
        }

    @VisibleForTesting
    internal fun isScheduleEffectiveOpen(): Boolean = evaluateSchedule()?.effectiveOpen == true

    @VisibleForTesting
    internal fun reevaluateScheduleAndWake(rearmAlarm: Boolean = true) {
        val now = clock()
        val eval = evaluateSchedule(now)
        val isOpen = eval?.effectiveOpen == true
        val wasOpen = lastScheduleOpen
        if (eval != null) {
            lastScheduleOpen = isOpen
        }
        if (!isOpen) {
            // Stop fast-sync loops cleanly without cancelling an in-flight command.
            interactiveUntil = 0L
        }
        armBoundaryTimer(eval)
        wake.reevaluate()
        if (rearmAlarm) {
            alarmScheduler()
        }
        if (wasOpen == false && isOpen) {
            maybeTriggerOpeningCheckIn(eval, now)
            lifecycleScope.launch {
                runCatching { kioskStateStore.load()?.theme?.backgroundImage }
                    .getOrNull()
                    ?.let { image -> KioskBackgroundPrefetchWorker.follow(this@CheckInService, image) }
            }
        }
    }

    /**
     * Triggers a coalesced check-in on closed-to-open transitions so an adaptive battery/screen-off device
     * makes prompt opening contact even when the service boundary timer fires before Android's inexact alarm
     * (and replaces that alarm with the 10-minute floor). Deduplicated per opening instant and skipped only
     * if a check-in has already succeeded during this opening (never treating a future wall-clock timestamp
     * after a clock rollback as having satisfied the opening).
     */
    @Synchronized
    private fun maybeTriggerOpeningCheckIn(eval: ScheduleEvaluator.ScheduleEvaluation?, now: Instant) {
        val openingAt = eval?.currentOpening?.effectiveOpenAt
        val lastSuccess = syncStatus.lastSuccessAtMs
        val nowMs = now.toEpochMilli()
        val alreadySynced = openingAt != null && (
            scheduleGate.hasSatisfiedOpening(openingAt) ||
                (lastSuccess != null && lastSuccess >= openingAt.toEpochMilli() && lastSuccess <= nowMs)
            )
        val alreadyTriggered = openingAt != null && lastOpeningTriggeredAt == openingAt
        if (alreadySynced || alreadyTriggered) return
        lastOpeningTriggeredAt = openingAt
        openingCheckIn()
    }

    @Synchronized
    private fun triggerOpeningCheckIn() {
        if (openingCheckInJob?.isActive == true) return
        openingCheckInJob = lifecycleScope.launch {
            runCatching { coordinator.runOrHandOff() }
                .onFailure { Log.w(TAG, "opening check-in failed", it) }
        }
    }

    @Synchronized
    private fun armBoundaryTimer(eval: ScheduleEvaluator.ScheduleEvaluation?) {
        boundaryTimerJob?.cancel()
        boundaryTimerJob = null
        val nextBoundary = eval?.nextBoundaryAt ?: return
        val delayMs = boundaryDelayMs(clock(), nextBoundary)
        boundaryTimerJob = lifecycleScope.launch {
            delay(delayMs)
            reevaluateScheduleAndWake(rearmAlarm = true)
        }
    }

    private suspend fun onWake(signal: WakeSignal) {
        when (signal.kind) {
            "interactive" -> {
                interactiveUntil = System.currentTimeMillis() + (signal.ttlSec ?: 120) * 1000L
                startFastSync()
            }
            else -> runCatching { coordinator.runOnce() }
                .onFailure { Log.w(TAG, "wake check-in failed", it) }
        }
        reevaluateScheduleAndWake(rearmAlarm = true)
    }

    /** Start the 2.5s fast-sync loop unless one is already running — repeat "interactive"
     *  signals only extend [interactiveUntil], they must not stack extra loops. */
    @Synchronized
    private fun startFastSync() {
        if (!isScheduleEffectiveOpen()) return
        if (fastSyncJob?.isActive == true) return
        fastSyncJob = lifecycleScope.launch {
            var consecutiveFailures = 0
            while (System.currentTimeMillis() < interactiveUntil && isScheduleEffectiveOpen()) {
                runCatching { coordinator.runOnce() }
                    .onSuccess { consecutiveFailures = 0 }
                    .onFailure {
                        Log.w(TAG, "fast-sync check-in failed", it)
                        // Server unreachable — stop burning battery; the periodic floor covers.
                        if (++consecutiveFailures >= 3) return@launch
                    }
                if (!isScheduleEffectiveOpen()) return@launch
                delay(2_500L)
            }
        }
    }

    private fun isInteractive(): Boolean =
        (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive

    private fun isCharging(): Boolean {
        val batt = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = batt?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    override fun onDestroy() {
        boundaryTimerJob?.cancel()
        boundaryTimerJob = null
        runCatching { unregisterReceiver(powerReceiver) }
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        transport.stop()
        super.onDestroy()
    }

    /** False when Android refuses the foreground (see [foregroundAllowed]) or the channel its notification needs. */
    private fun startAsForeground(): Boolean {
        // Every start path (launcher, kiosk, boot, provisioning) comes through here, so the "MDMesh active"
        // notification shows on Android 13+ even when the agent was enrolled by QR and its screen never opened.
        // Not worth the service: without it the notification may not show.
        runCatching { notificationPermission.ensure() }.onFailure { Log.w(TAG, "notification permission", it) }
        if (!ensureChannel(this)) return false
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.checkin_notification_title))
            .setContentText(getString(R.string.checkin_notification_text))
            .setSmallIcon(R.drawable.ic_stat_mdmesh)
            .setColor(ContextCompat.getColor(this, R.color.mdm_notification_ink))
            .setOngoing(true)
            .build()

        // specialUse on 34+ (allowed from BOOT_COMPLETED, unlike dataSync on Android 15);
        // dataSync on 29..33 where specialUse doesn't exist and boot starts are unrestricted.
        return foregroundAllowed(
            start = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            },
            onRefused = { Log.w(TAG, "not allowed to run in the foreground; stopping", it) },
        )
    }

    companion object {
        /**
         * Start the instant command channel from outside the app's screens (provisioning). A Device Owner may start a
         * foreground service from the background; if an OEM refuses anyway, the scheduled check-ins still run.
         * So they do without the notification channel. That is checked before the start: once started this way, a
         * service that stops without going to the foreground ends the process.
         */
        fun start(context: Context, fromHeartbeat: Boolean = false) {
            if (!ensureChannel(context)) return
            val intent = Intent(context, CheckInService::class.java).putExtra(EXTRA_FROM_HEARTBEAT, fromHeartbeat)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        /**
         * Whether the channel of the service's notification exists, created when missing. Android ends the process of a
         * service that goes to the foreground without it, later and where nothing here can catch it.
         */
        private fun ensureChannel(context: Context): Boolean = runCatching {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.checkin_notification_channel),
                        NotificationManager.IMPORTANCE_LOW,
                    ),
                )
            }
            checkNotNull(manager.getNotificationChannel(CHANNEL_ID)) { "not created" }
        }.onFailure { Log.w(TAG, "no notification channel; not running in the foreground", it) }.isSuccess

        /** Started by the heartbeat to revive the service: see [StartPlan.of]. */
        private const val EXTRA_FROM_HEARTBEAT = "com.mdmesh.agent.extra.FROM_HEARTBEAT"

        private const val TAG = "CheckInService"
        private const val CHANNEL_ID = "mdm_checkin"
        private const val NOTIFICATION_ID = 1001

        /** Post-(re)start window during which the socket is held regardless of power mode. */
        private const val REACHABILITY_GRACE_MS = 10L * 60L * 1000L
        private const val BOUNDARY_MIN_DELAY_MS = 100L
        private const val NANOS_PER_MS = 1_000_000

        internal fun boundaryDelayMs(now: Instant, boundary: Instant): Long {
            val diff = Duration.between(now, boundary)
            if (diff.isNegative || diff.isZero) return BOUNDARY_MIN_DELAY_MS
            val millis = diff.toMillis()
            return if (diff.nano % NANOS_PER_MS != 0) millis + 1L else millis
        }
    }
}

/**
 * Runs [start] (the service's `startForeground`); false when Android refuses it: a background start it does not allow
 * (ForegroundServiceStartNotAllowedException is an IllegalStateException) or a missing foreground-service permission.
 * The service is started from the background (boot, the heartbeat), so a refusal must not end the process.
 */
internal inline fun foregroundAllowed(start: () -> Unit, onRefused: (Exception) -> Unit): Boolean =
    try {
        start()
        true
    } catch (e: IllegalStateException) {
        onRefused(e)
        false
    } catch (e: SecurityException) {
        onRefused(e)
        false
    }
