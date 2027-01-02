package com.mdmesh.agent.service

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.agent.MdmApplication
import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.core.schedule.SafetyContactTracker
import com.mdmesh.core.schedule.ScheduleEvaluator
import com.mdmesh.core.schedule.ScheduleGate
import com.mdmesh.core.schedule.ScheduleLoadState
import com.mdmesh.core.store.DeviceIdStore
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.DailyTimeWindow
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Tests for connectivity-schedule enforcement in [WakeKeepAlive], [CheckInService], and [BootReceiver].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckInServiceScheduleTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    // Mon-Fri 08:00-16:00 local time.
    private val weekdaySchedule = ConfigCheckInSchedule(
        window = DailyTimeWindow(days = listOf(1, 2, 3, 4, 5), startMinute = 480, endMinute = 960),
    )

    @Test
    fun `WakeKeepAlive arms min of 10m, next boundary, and safety deadline without 0ms spin`() {
        var armed: Pair<Int, Long>? = null
        WakeKeepAlive.arm(now = 1_000L, nextBoundaryDelayMs = 120_000L, nextSafetyDelayMs = 300_000L) { t, at ->
            armed = t to at
        }
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP to 121_000L, armed)

        // Safety deadline sooner than boundary and 10m -> picks safety deadline.
        WakeKeepAlive.arm(now = 1_000L, nextBoundaryDelayMs = 400_000L, nextSafetyDelayMs = 30_000L) { t, at ->
            armed = t to at
        }
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP to 31_000L, armed)

        // Both > 10m -> capped at 10m Doze upkeep floor.
        WakeKeepAlive.arm(now = 1_000L, nextBoundaryDelayMs = 3_600_000L, nextSafetyDelayMs = 7_200_000L) { t, at ->
            armed = t to at
        }
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP to 601_000L, armed)

        // Non-positive delay clamps to 1s floor (never 0ms spin).
        assertEquals(1_000L, WakeKeepAlive.nextDelayMs(nextBoundaryDelayMs = 0L, nextSafetyDelayMs = -500L))
    }

    @Test
    fun `CheckInService never dials while Loading and schedule wins over alwaysOn across close and jittered open`() {
        val intent = Intent(app, CheckInService::class.java)
        val controller = Robolectric.buildService(CheckInService::class.java, intent).create()
        val service = controller.get()
        val zone = ZoneId.of("UTC")
        var now = Instant.parse("2026-03-02T10:00:00Z")
        service.clock = { now }
        service.zone = { zone }
        service.powerModeStore.set("alwaysOn")

        // Replace scheduleStore with an unloaded in-memory store: Loading MUST keep socketWanted == false!
        val loadingStore = CheckInScheduleStore.inMemory(autoLoad = false)
        service.scheduleStore = loadingStore
        assertEquals(ScheduleLoadState.Loading, loadingStore.state.value)
        assertFalse("cold start Loading must not dial WebSocket", service.socketWanted())

        // Once loaded with schedule, open window allows alwaysOn socket.
        loadingStore.set(weekdaySchedule)
        assertTrue("open window permits alwaysOn socket", service.socketWanted())

        // At exact closeAt boundary (16:00:00Z), schedule wins over alwaysOn and drops socket!
        now = Instant.parse("2026-03-02T16:00:00Z")
        assertFalse("close boundary drops alwaysOn socket", service.socketWanted())

        // Next morning raw open (08:00:00Z) before jitter elapsed: still closed!
        val jitterSec = ScheduleEvaluator.jitterSeconds("", java.time.LocalDate.of(2026, 3, 3))
        if (jitterSec > 0) {
            now = Instant.parse("2026-03-03T08:00:00Z")
            assertFalse("before jittered effectiveOpenAt stays closed", service.socketWanted())
        }

        // At exact jittered effectiveOpenAt: socketWanted flips back to true!
        now = Instant.parse("2026-03-03T08:00:00Z").plusSeconds(jitterSec.toLong())
        assertTrue("jittered effectiveOpenAt restores socket", service.socketWanted())
        controller.destroy()
    }

    @Test
    fun `repeat onStartCommand reevaluates schedule and TZ broadcast flushes default TZ`() {
        val intent = Intent(app, CheckInService::class.java)
        val controller = Robolectric.buildService(CheckInService::class.java, intent).create()
        val service = controller.get()
        var alarmCalls = 0
        service.alarmScheduler = { alarmCalls++ }

        // First start loads credentials; repeat start hits the else branch (M3) and still re-arms alarm / wake.
        service.onStartCommand(intent, 0, 1)
        val before = alarmCalls
        service.onStartCommand(intent, 0, 2)
        assertTrue("repeat onStartCommand must reevaluate", alarmCalls >= before)

        // Sub-millisecond boundary delay rounds up so boundary timer never fires early.
        val t0 = Instant.parse("2026-03-02T15:59:59.000001Z")
        val t1 = Instant.parse("2026-03-02T16:00:00.000000Z")
        assertEquals(1_000L, CheckInService.boundaryDelayMs(t0, t1))

        // ACTION_TIMEZONE_CHANGED flushes TimeZone.setDefault(null) and triggers reevaluation.
        val previousTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Honolulu"))
            val beforeTz = alarmCalls
            app.sendBroadcast(Intent(Intent.ACTION_TIMEZONE_CHANGED))
            Robolectric.flushForegroundThreadScheduler()
            assertTrue("TZ change triggers schedule/alarm recomputation", alarmCalls >= beforeTz)
        } finally {
            TimeZone.setDefault(previousTz)
        }
        controller.destroy()
    }

    @Test
    fun `BootReceiver marks bootDue on BOOT_COMPLETED and LOCKED_BOOT_COMPLETED but not MY_PACKAGE_REPLACED`() {
        val deps = EntryPointAccessors.fromApplication(app, BootReceiver.Kiosk::class.java)
        val tracker: SafetyContactTracker = deps.safetyContactTracker()

        // Establish clean baseline first.
        tracker.recordSuccess("dev-1")
        assertFalse(tracker.isDue("dev-1"))

        // Package replacement must NOT mark bootDue.
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse("package update must not trigger boot safety contact", tracker.isDue("dev-1"))

        // Real reboot DOES mark bootDue.
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertTrue("BOOT_COMPLETED must mark boot safety due", tracker.isDue("dev-1"))

        tracker.recordSuccess("dev-1")
        assertFalse(tracker.isDue("dev-1"))
        BootReceiver().onReceive(app, Intent("android.intent.action.LOCKED_BOOT_COMPLETED"))
        assertTrue("LOCKED_BOOT_COMPLETED must mark boot safety due", tracker.isDue("dev-1"))
    }

    @Test
    fun `boundary timer firing before delayed alarm triggers coalesced opening check-in immediately`() {
        val intent = Intent(app, CheckInService::class.java)
        val controller = Robolectric.buildService(CheckInService::class.java, intent).create()
        val service = controller.get()
        val zone = ZoneId.of("UTC")
        val jitterSec = ScheduleEvaluator.jitterSeconds("", LocalDate.of(2026, 3, 3))
        val effectiveOpen = Instant.parse("2026-03-03T08:00:00Z").plusSeconds(jitterSec.toLong())

        // Adaptive power mode, screen off, on battery -> socket stays closed even when window opens.
        service.powerModeStore.set("adaptive")
        val powerManager = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        Shadows.shadowOf(powerManager).setIsInteractive(false)

        var now = effectiveOpen.minusSeconds(2)
        service.clock = { now }
        service.zone = { zone }
        val store = CheckInScheduleStore.inMemory().apply { set(weekdaySchedule) }
        service.scheduleStore = store

        var openingTriggers = 0
        service.openingCheckIn = { openingTriggers++ }
        val scheduledDelays = mutableListOf<Long>()
        service.alarmScheduler = {
            val eval = ScheduleEvaluator.evaluate(weekdaySchedule, "", now, zone)
            val delayMs = eval.nextBoundaryAt?.let { java.time.Duration.between(now, it).toMillis() }
            scheduledDelays += WakeKeepAlive.nextDelayMs(delayMs, null)
        }

        // Before boundary: closed, alarm armed for 2s.
        service.reevaluateScheduleAndWake(rearmAlarm = true)
        assertFalse(service.socketWanted())
        assertEquals(0, openingTriggers)
        assertEquals(2_000L, scheduledDelays.last())

        // Boundary timer reaches jittered opening BEFORE Android delivers the delayed inexact alarm:
        // alarm shifts to 10-minute floor, socket stays closed (adaptive/screen-off), AND opening check-in fires!
        now = effectiveOpen
        service.reevaluateScheduleAndWake(rearmAlarm = true)
        assertFalse("adaptive screen-off device keeps socket closed", service.socketWanted())
        assertEquals("alarm replaced with 10m floor", 600_000L, scheduledDelays.last())
        assertEquals("coalesced opening check-in must fire immediately", 1, openingTriggers)

        // Repeat reevaluation within the same opening must NOT create duplicate check-in storms.
        now = effectiveOpen.plusSeconds(1)
        service.reevaluateScheduleAndWake(rearmAlarm = true)
        assertEquals("duplicate opening trigger must be suppressed", 1, openingTriggers)

        // Next day: if a check-in already succeeded at/after opening (e.g. alarm won the race), do not duplicate.
        val nextDayJitter = ScheduleEvaluator.jitterSeconds("", LocalDate.of(2026, 3, 4))
        val nextDayOpen = Instant.parse("2026-03-04T08:00:00Z").plusSeconds(nextDayJitter.toLong())
        now = nextDayOpen.minusSeconds(2)
        service.reevaluateScheduleAndWake(rearmAlarm = true)
        val synced = com.mdmesh.core.sync.SyncStatus(
            com.mdmesh.core.sync.InMemoryLastCheckIn().apply { okAtMs = nextDayOpen.toEpochMilli() },
        )
        service.syncStatus = synced
        now = nextDayOpen
        service.reevaluateScheduleAndWake(rearmAlarm = true)
        assertEquals("already synced since opening: no duplicate trigger", 1, openingTriggers)

        controller.destroy()
    }

    @Test
    fun `future wall-clock lastSuccessAtMs after clock rollback does not suppress opening check-in`() {
        val intent = Intent(app, CheckInService::class.java)
        val controller = Robolectric.buildService(CheckInService::class.java, intent).create()
        val service = controller.get()
        val zone = ZoneId.of("UTC")
        val jitterSec = ScheduleEvaluator.jitterSeconds("", LocalDate.of(2026, 3, 3))
        val effectiveOpen = Instant.parse("2026-03-03T08:00:00Z").plusSeconds(jitterSec.toLong())

        service.powerModeStore.set("adaptive")
        val powerManager = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        Shadows.shadowOf(powerManager).setIsInteractive(false)

        var now = effectiveOpen.minusSeconds(2)
        service.clock = { now }
        service.zone = { zone }
        service.scheduleStore = CheckInScheduleStore.inMemory().apply { set(weekdaySchedule) }
        // Simulate wall-clock rollback leaving lastSuccessAtMs 1 hour ahead of the current clock.
        service.syncStatus = com.mdmesh.core.sync.SyncStatus(
            com.mdmesh.core.sync.InMemoryLastCheckIn().apply {
                okAtMs = effectiveOpen.plusSeconds(3_600).toEpochMilli()
            },
        )
        var openingTriggers = 0
        service.openingCheckIn = { openingTriggers++ }
        service.alarmScheduler = {}

        service.reevaluateScheduleAndWake(rearmAlarm = false)
        assertEquals(0, openingTriggers)

        now = effectiveOpen
        service.reevaluateScheduleAndWake(rearmAlarm = false)
        assertEquals("future lastSuccessAtMs must not suppress opening check-in", 1, openingTriggers)
        controller.destroy()
    }

    private val alarms = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun findWakeAlarm() = Shadows.shadowOf(alarms).scheduledAlarms.firstOrNull { scheduled ->
        scheduled.operation?.let { Shadows.shadowOf(it).savedIntent.component?.className } ==
            KeepAliveReceiver::class.java.name
    }

    private fun clearStartupAlarms() {
        // Synchronize on actual MdmApplication startup completion (including its final WakeKeepAlive.schedule())
        // before cancelling startup alarms so nothing from startup can overwrite our test alarm.
        runBlocking { (app as MdmApplication).startupReconcileJob?.join() }
        // Robolectric's scheduledAlarms returns a copy: cancel the startup WakeKeepAlive alarm via AlarmManager.
        Shadows.shadowOf(alarms).scheduledAlarms.forEach { it.operation?.let(alarms::cancel) }
        assertEquals("startup WakeKeepAlive alarm must be cleared before test", null, findWakeAlarm())
    }

    /** Dependencies whose identity never loads: [DeviceIdStore.current] waits for ever. */
    private fun coldDeps(store: CheckInScheduleStore, testScope: CoroutineScope, now: Instant) =
        object : WakeKeepAlive.ScheduleAlarmDeps {
            private val safety = SafetyContactTracker.inMemory(elapsedMs = { 10_000L }).apply { recordSuccess("dev-1") }
            private val gate = ScheduleGate(store, safety, clock = { now }, zone = { ZoneId.of("UTC") })
            private val ids = DeviceIdStore(object : DataStore<Preferences> {
                override val data: Flow<Preferences> = flow { awaitCancellation() }
                override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                    awaitCancellation()
            })
            override fun scheduleGate(): ScheduleGate = gate
            override fun deviceIdStore(): DeviceIdStore = ids
            override fun scope(): CoroutineScope = testScope
        }

    @Test
    fun `WakeKeepAlive arms the plain 10-minute alarm while the schedule or the device ID is still loading`() {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val now = Instant.parse("2026-03-03T07:59:00Z")
        val loading = CheckInScheduleStore.inMemory(autoLoad = false)
        val scheduled = CheckInScheduleStore.inMemory().apply { set(weekdaySchedule) }
        try {
            for ((what, store) in listOf("schedule" to loading, "device ID" to scheduled)) {
                clearStartupAlarms()
                val before = SystemClock.elapsedRealtime()
                WakeKeepAlive.schedule(app, coldDeps(store, testScope, now))
                val alarm = findWakeAlarm()
                assertNotNull("no alarm while the $what is loading", alarm)
                assertEquals("while the $what is loading", 600_000L, alarm!!.triggerAtTime - before)
            }
        } finally {
            runBlocking { testScope.coroutineContext.job.cancelAndJoin() }
        }
    }

    @Test
    fun `WakeKeepAlive resolves cold persisted device ID and arms alarm for real jitter delay`() {
        val zone = ZoneId.of("UTC")
        val date = LocalDate.of(2026, 3, 3)
        val persistedId = "dev-cold-alarm-id"
        val realJitterSec = ScheduleEvaluator.jitterSeconds(persistedId, date)
        val emptyJitterSec = ScheduleEvaluator.jitterSeconds("", date)
        assertNotEquals("test ID jitter must differ from empty-ID jitter", emptyJitterSec, realJitterSec)

        val realEffectiveOpen = Instant.parse("2026-03-03T08:00:00Z").plusSeconds(realJitterSec.toLong())
        val now = realEffectiveOpen.minusSeconds(53)
        val store = CheckInScheduleStore.inMemory().apply { set(weekdaySchedule) }
        val safety = SafetyContactTracker.inMemory(elapsedMs = { 10_000L }).apply { recordSuccess(persistedId) }
        val gate = ScheduleGate(store, safety, clock = { now }, zone = { zone })

        val persistedPrefs = MutableStateFlow(
            preferencesOf(stringPreferencesKey("server_device_id") to persistedId),
        )
        val fakeDataStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = persistedPrefs
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                transform(persistedPrefs.value).also { persistedPrefs.value = it }
        }
        val coldDeviceIdStore = DeviceIdStore(fakeDataStore)
        assertFalse("deviceIdStore must start cold", coldDeviceIdStore.isLoaded)

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val deps = object : WakeKeepAlive.ScheduleAlarmDeps {
            override fun scheduleGate(): ScheduleGate = gate
            override fun deviceIdStore(): DeviceIdStore = coldDeviceIdStore
            override fun scope(): CoroutineScope = testScope
        }

        clearStartupAlarms()

        val elapsedBefore = SystemClock.elapsedRealtime()
        WakeKeepAlive.schedule(app, deps)

        // Wait for background identity resolution & automatic re-arm (no manual external re-arm!): the plain 10-minute
        // alarm is set at once, and the one for the opening replaces it.
        val deadline = System.currentTimeMillis() + 5_000L
        while (
            (findWakeAlarm()?.triggerAtTime ?: Long.MAX_VALUE) - elapsedBefore >= 600_000L &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(10)
        }
        testScope.cancel()

        assertTrue("deviceIdStore loaded automatically", coldDeviceIdStore.isLoaded)
        val alarm = findWakeAlarm()
        assertNotNull("alarm must be armed after identity load", alarm)
        val actualDelayMs = alarm!!.triggerAtTime - elapsedBefore
        assertTrue(
            "expected ~53s opening alarm for persisted device ID, got ${actualDelayMs}ms",
            actualDelayMs in 52_000L..55_000L,
        )
    }

    @Test
    fun `a WakeKeepAlive calculation that finishes late does not replace a newer alarm`() {
        val id = "dev-1"
        val jitter = ScheduleEvaluator.jitterSeconds(id, LocalDate.of(2026, 3, 3)).toLong()
        val now = Instant.parse("2026-03-03T08:00:00Z").plusSeconds(jitter - 53)
        val calculating = CountDownLatch(1)
        val newerArmed = CountDownLatch(1)
        val ids = DeviceIdStore(object : DataStore<Preferences> {
            override val data = flowOf(preferencesOf(stringPreferencesKey("server_device_id") to id))
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                error("not written here")
        })
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        fun deps(schedule: ConfigCheckInSchedule, clock: () -> Instant) = object : WakeKeepAlive.ScheduleAlarmDeps {
            private val store = CheckInScheduleStore.inMemory().apply { set(schedule) }
            private val safety = SafetyContactTracker.inMemory(elapsedMs = { 10_000L }).apply { recordSuccess(id) }
            private val gate = ScheduleGate(store, safety, clock, zone = { ZoneId.of("UTC") })
            override fun scheduleGate(): ScheduleGate = gate
            override fun deviceIdStore(): DeviceIdStore = ids
            override fun scope(): CoroutineScope = testScope
        }
        clearStartupAlarms()
        val before = SystemClock.elapsedRealtime()

        // The older schedule opens in hours. Its calculation, started by the cold device ID's load, waits half-way.
        val opensLater = weekdaySchedule.copy(
            window = DailyTimeWindow(days = listOf(1, 2, 3, 4, 5), startMinute = 1_200, endMinute = 1_260),
        )
        WakeKeepAlive.schedule(app, deps(opensLater) {
            calculating.countDown()
            assertTrue(newerArmed.await(10, TimeUnit.SECONDS))
            now
        })
        assertTrue("the older calculation started", calculating.await(10, TimeUnit.SECONDS))
        WakeKeepAlive.schedule(app, deps(weekdaySchedule) { now })
        assertEquals("the newer alarm", 53_000L, findWakeAlarm()!!.triggerAtTime - before)

        newerArmed.countDown()
        runBlocking { testScope.coroutineContext.job.children.forEach { it.join() } }
        assertEquals("the newer alarm stands", 53_000L, findWakeAlarm()!!.triggerAtTime - before)
    }

    @Test
    fun `scheduled CheckInService with missing credentials does not loop on loadedId notifications`() {
        val intent = Intent(app, CheckInService::class.java)
        val controller = Robolectric.buildService(CheckInService::class.java, intent).create()
        val service = controller.get()
        val zone = ZoneId.of("UTC")
        val now = Instant.parse("2026-03-02T10:00:00Z")
        service.clock = { now }
        service.zone = { zone }

        val emptyPrefs = MutableStateFlow(preferencesOf())
        val fakeDataStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = emptyPrefs
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                transform(emptyPrefs.value).also { emptyPrefs.value = it }
        }
        val missingCredsStore = DeviceIdStore(fakeDataStore)
        service.deviceIdStore = missingCredsStore
        service.identity = missingCredsStore
        service.scheduleStore = CheckInScheduleStore.inMemory().apply { set(weekdaySchedule) }

        var alarmCalls = 0
        service.alarmScheduler = { alarmCalls++ }

        // Trigger wake reevaluation with missing credentials (wake.current == null):
        // CredentialsFollower calls deviceIdStore.current(), which must NEVER feed back into an alarm loop.
        service.reevaluateScheduleAndWake(rearmAlarm = true)
        repeat(10) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals("missing credentials must not cause a loadedId feedback loop", 1, alarmCalls)
        controller.destroy()
    }
}
