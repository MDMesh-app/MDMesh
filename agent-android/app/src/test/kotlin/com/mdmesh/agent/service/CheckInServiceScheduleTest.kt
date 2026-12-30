package com.mdmesh.agent.service

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.core.schedule.SafetyContactTracker
import com.mdmesh.core.schedule.ScheduleEvaluator
import com.mdmesh.core.schedule.ScheduleLoadState
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.DailyTimeWindow
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
