package com.mdmesh.core.schedule

import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.config.ConfigApplier
import com.mdmesh.core.config.standardSections
import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskHomeSwitch
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.telemetry.EventLog
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.StubKioskController
import com.mdmesh.policy.PermissionGrantLock
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.UnsupportedAppRuntimePermissions
import com.mdmesh.policy.systemsettings.SystemSettingsControl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.ConfigSystemSettings
import com.mdmesh.proto.DailyTimeWindow
import com.mdmesh.proto.EventType
import com.mdmesh.proto.TelemetryEventDto
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

/**
 * Tests for [CheckInScheduleStore] durability, mirrored corruption recovery, startup reconciliation,
 * [CheckInScheduleSection] via [ConfigApplier], [SystemSettingsSection] TZ hook, and [EventLog]
 * urgent kiosk event probing across queued and in-flight buffers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckInScheduleStoreTest {

    private class RecordingEventSink : EventSink {
        val recorded = mutableListOf<Pair<String, String?>>()
        override fun record(type: String, detail: String?) {
            recorded += type to detail
        }
        override fun drain(max: Int): List<TelemetryEventDto> = emptyList()
        override fun restore(events: List<TelemetryEventDto>) = Unit
    }

    private object NoHome : KioskHomeSwitch {
        override fun setClaimEnabled(enabled: Boolean) = Unit
        override fun showLauncher() = Unit
        override fun showOemHome() = Unit
    }

    private val weekdaySchedule = ConfigCheckInSchedule(
        window = DailyTimeWindow(days = listOf(5, 1, 3), startMinute = 435, endMinute = 945),
    )
    private val canonicalWeekday = ConfigCheckInSchedule(
        window = DailyTimeWindow(days = listOf(1, 3, 5), startMinute = 435, endMinute = 945),
    )

    @Test
    fun `cold start stays Loading until loadBlocking finishes, then distinguishes Unscheduled`() {
        val store = CheckInScheduleStore.inMemory(autoLoad = false)
        assertEquals(ScheduleLoadState.Loading, store.state.value)
        assertEquals(ScheduleLoadState.Unscheduled, store.loadBlocking())
        assertEquals(ScheduleLoadState.Unscheduled, store.state.value)
    }

    @Test
    fun `set and clear write mirror and primary with monotonic generation and notify observers`() {
        val primary = CheckInScheduleStore.InMemoryStorage()
        val mirror = CheckInScheduleStore.InMemoryStorage()
        var notifications = 0
        val store = CheckInScheduleStore(primary, mirror, onChanged = { notifications++ })

        assertTrue(store.set(weekdaySchedule))
        assertEquals(1L, store.currentGeneration())
        assertEquals(ScheduleLoadState.Scheduled(canonicalWeekday), store.state.value)
        assertEquals(primary.record, mirror.record)
        assertEquals(1, notifications)

        assertTrue(store.clear())
        assertEquals(2L, store.currentGeneration())
        assertEquals(ScheduleLoadState.Unscheduled, store.state.value)
        assertEquals(primary.record, mirror.record)
        assertEquals(2, notifications)
    }

    @Test
    fun `crash between mirror write and primary write heals primary from newer mirror on restart`() {
        val primary = CheckInScheduleStore.InMemoryStorage()
        val mirror = CheckInScheduleStore.InMemoryStorage()
        val writer = CheckInScheduleStore(primary, mirror)
        assertTrue(writer.set(weekdaySchedule))

        // Simulate a release that committed mirror (gen 2) then crashed before primary updated.
        primary.failWrites = true
        assertFalse(writer.clear())
        primary.failWrites = false

        val restarted = CheckInScheduleStore(primary, mirror)
        assertEquals(ScheduleLoadState.Unscheduled, restarted.loadBlocking())
        assertEquals(2L, restarted.currentGeneration())
        assertEquals(mirror.record, primary.record)
    }

    @Test
    fun `primary corruption restores from mirror, records recovery event, and marks config stale`() {
        val primary = CheckInScheduleStore.InMemoryStorage()
        val mirror = CheckInScheduleStore.InMemoryStorage()
        val configStore = InMemoryConfigStateStore()
        configStore.save(ConfigApplyPayload(revision = "r1", configurationId = 1, checkInSchedule = canonicalWeekday))
        val events = RecordingEventSink()

        val initial = CheckInScheduleStore(primary, mirror, configStore, events)
        assertTrue(initial.set(canonicalWeekday))

        // Corrupt primary checksum.
        primary.record = primary.record.copy(checksum = "deadbeef")

        val recovered = CheckInScheduleStore(primary, mirror, configStore, events)
        assertEquals(ScheduleLoadState.Scheduled(canonicalWeekday), recovered.loadBlocking())
        assertEquals(mirror.record, primary.record)
        assertTrue(events.recorded.any { it.first == EventType.STORAGE_RECOVERED })
        assertEquals("config store marked stale for resync", ConfigStateStore.STALE_REVISION, configStore.revision())
    }

    @Test
    fun `mirror corruption repairs quietly from intact primary without marking config stale`() {
        val primary = CheckInScheduleStore.InMemoryStorage()
        val mirror = CheckInScheduleStore.InMemoryStorage()
        val configStore = InMemoryConfigStateStore()
        configStore.save(ConfigApplyPayload(revision = "r1", configurationId = 1, checkInSchedule = canonicalWeekday))
        val events = RecordingEventSink()

        val initial = CheckInScheduleStore(primary, mirror, configStore, events)
        assertTrue(initial.set(canonicalWeekday))
        mirror.record = mirror.record.copy(payload = "{corrupt")

        val repaired = CheckInScheduleStore(primary, mirror, configStore, events)
        assertEquals(ScheduleLoadState.Scheduled(canonicalWeekday), repaired.loadBlocking())
        assertEquals(primary.record, mirror.record)
        assertTrue("no recovery event needed", events.recorded.isEmpty())
        assertEquals("r1", configStore.revision())
    }

    @Test
    fun `unrecoverable dual corruption fails open as Unscheduled, records event, and marks config stale`() {
        val primary = CheckInScheduleStore.InMemoryStorage()
        val mirror = CheckInScheduleStore.InMemoryStorage()
        val configStore = InMemoryConfigStateStore()
        configStore.save(ConfigApplyPayload(revision = "r2", configurationId = 1, checkInSchedule = canonicalWeekday))
        val events = RecordingEventSink()

        primary.record = CheckInScheduleStore.RawRecord(
            hasAnyKeys = true,
            generation = 3L,
            state = "scheduled",
            payload = "{bad}",
            checksum = "bad",
        )
        mirror.record = CheckInScheduleStore.RawRecord(
            hasAnyKeys = true,
            generation = 3L,
            state = "scheduled",
            payload = "{bad}",
            checksum = "bad",
        )

        val store = CheckInScheduleStore(primary, mirror, configStore, events)
        assertEquals(ScheduleLoadState.Unscheduled, store.loadBlocking())
        assertTrue(events.recorded.any { it.first == EventType.STORAGE_RECOVERED })
        assertEquals("config store marked stale", ConfigStateStore.STALE_REVISION, configStore.revision())
    }

    @Test
    fun `startup reconciliation heals orphaned schedules and missing schedules from config history`() {
        val configStore = InMemoryConfigStateStore()
        val store = CheckInScheduleStore.inMemory(configStateStore = configStore)

        // Orphaned schedule when config has none -> cleared.
        assertTrue(store.set(canonicalWeekday))
        configStore.save(ConfigApplyPayload(revision = "r-none", configurationId = 1, checkInSchedule = null))
        store.reconcileWithConfig(configStore)
        assertEquals(ScheduleLoadState.Unscheduled, store.state.value)

        // Delivered config carries a schedule while store is empty -> healed.
        configStore.delivered = ConfigApplyPayload(
            revision = "r-sched",
            configurationId = 1,
            checkInSchedule = weekdaySchedule,
        )
        store.reconcileWithConfig(configStore)
        assertEquals(ScheduleLoadState.Scheduled(canonicalWeekday), store.state.value)
    }

    @Test
    fun `ConfigApplier applies, releases, and retries failed release of checkInSchedule`() = runTest {
        val primary = CheckInScheduleStore.InMemoryStorage()
        val mirror = CheckInScheduleStore.InMemoryStorage()
        val scheduleStore = CheckInScheduleStore(primary, mirror)
        val configStore = InMemoryConfigStateStore()
        val kiosk = KioskApplier(
            StubKioskController(),
            InMemoryKioskStateStore(),
            NoHome,
            ComponentName("a", "b"),
        ) { false }
        val applier = ConfigApplier(
            toggles = fixedToggles(),
            kiosk = kiosk,
            store = configStore,
            sections = standardSections(
                setLocationMode = {},
                setPowerMode = {},
                store = configStore,
                appPermissions = UnsupportedAppRuntimePermissions,
                grantLock = PermissionGrantLock(),
                installs = PendingInstalls(),
                checkInSchedule = scheduleStore,
            ),
        )

        val applyPayload = ConfigApplyPayload(revision = "r1", configurationId = 1, checkInSchedule = weekdaySchedule)
        val applied = applier.apply(applyPayload)
        assertEquals("applied", applied.outcomes["checkInSchedule"])
        assertEquals(ScheduleLoadState.Scheduled(canonicalWeekday), scheduleStore.state.value)

        // Simulate failed durable release: section stays unreleased and retries on the next apply!
        mirror.failWrites = true
        val releasePayload = ConfigApplyPayload(revision = "r2", configurationId = 1, checkInSchedule = null)
        val failedRelease = applier.apply(releasePayload)
        assertTrue(failedRelease.outcomes["checkInSchedule"].orEmpty().startsWith("failed: "))
        assertTrue("checkInSchedule" in configStore.unreleased)
        assertEquals(ScheduleLoadState.Scheduled(canonicalWeekday), scheduleStore.state.value)

        mirror.failWrites = false
        val retryPayload = ConfigApplyPayload(revision = "r3", configurationId = 1, checkInSchedule = null)
        val retriedRelease = applier.apply(retryPayload)
        assertFalse("successful release reports no failure key", retriedRelease.outcomes.containsKey("checkInSchedule"))
        assertTrue("unreleased cleared after successful retry", configStore.unreleased.isEmpty())
        assertEquals(ScheduleLoadState.Unscheduled, scheduleStore.state.value)
    }

    @Test
    fun `SystemSettingsSection notifies schedule store when time zone is applied`() = runTest {
        var envChanged = 0
        val scheduleStore = CheckInScheduleStore.inMemory(onChanged = { envChanged++ })
        val control = object : SystemSettingsControl {
            override fun isSupported() = true
            override fun applyScreenTimeout(seconds: Int) = PolicyOutcome.Applied
            override fun applyTimeZone(timeZone: String) = PolicyOutcome.Applied
            override fun applyAutoTime(enabled: Boolean) = PolicyOutcome.Applied
            override fun applyAutoBrightness(enabled: Boolean) = PolicyOutcome.Applied
            override fun applyBrightness(percent: Int) = PolicyOutcome.Applied
            override fun applyKeepScreenOn(enabled: Boolean) = PolicyOutcome.Applied
            override fun releaseKeepScreenOn() = PolicyOutcome.Applied
        }
        val configStore = InMemoryConfigStateStore()
        val kiosk = KioskApplier(
            StubKioskController(),
            InMemoryKioskStateStore(),
            NoHome,
            ComponentName("a", "b"),
        ) { false }
        val applier = ConfigApplier(
            toggles = fixedToggles(),
            kiosk = kiosk,
            store = configStore,
            sections = standardSections(
                setLocationMode = {},
                setPowerMode = {},
                store = configStore,
                appPermissions = UnsupportedAppRuntimePermissions,
                grantLock = PermissionGrantLock(),
                installs = PendingInstalls(),
                systemSettings = control,
                checkInSchedule = scheduleStore,
            ),
        )
        var emitted = false
        val collectJob = launch {
            scheduleStore.environmentChanges.first()
            emitted = true
        }
        val previousTz = TimeZone.getDefault()
        try {
            val payload = ConfigApplyPayload(
                revision = "r-tz",
                configurationId = 1,
                system = ConfigSystemSettings(timeZone = "America/Denver"),
            )
            val result = applier.apply(payload)
            assertEquals("applied", result.outcomes["system.timeZone"])
            assertEquals(1, envChanged)
        } finally {
            collectJob.cancel()
            TimeZone.setDefault(previousTz)
        }
        assertTrue(emitted || envChanged == 1)
    }

    @Test
    fun `mirrored SharedPreferences persist and EventLog detects queued and in-flight urgent events`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val configStore = InMemoryConfigStateStore()
        val eventLog = EventLog(context)

        val store1 = CheckInScheduleStore(
            primary = CheckInScheduleStore.PrefsStorage(context, CheckInScheduleStore.PRIMARY_PREFS),
            mirror = CheckInScheduleStore.PrefsStorage(context, CheckInScheduleStore.MIRROR_PREFS),
            configStateStore = configStore,
            events = eventLog,
            loadScope = null,
        )
        assertTrue(store1.set(canonicalWeekday))

        val store2 = CheckInScheduleStore(
            primary = CheckInScheduleStore.PrefsStorage(context, CheckInScheduleStore.PRIMARY_PREFS),
            mirror = CheckInScheduleStore.PrefsStorage(context, CheckInScheduleStore.MIRROR_PREFS),
            configStateStore = configStore,
            events = eventLog,
            loadScope = null,
        )
        assertEquals(ScheduleLoadState.Loading, store2.state.value)
        assertEquals(ScheduleLoadState.Scheduled(canonicalWeekday), store2.loadBlocking())

        // Non-urgent events do not trigger urgent kiosk bypass.
        eventLog.record(EventType.BOOT, "booted")
        assertFalse(eventLog.hasUrgentKioskEvent())

        // Urgent kiosk event past index 100 in queued buffer is detected.
        repeat(105) { eventLog.record(EventType.COMMAND_RESULT, "cmd-$it:DONE") }
        eventLog.record("kioskExit", "exited on-device")
        assertTrue(eventLog.hasUrgentKioskEvent())

        // Draining moves events to IN_FLIGHT; urgent event MUST still be detected across restart!
        val drained = eventLog.drain(EventLog.CAP)
        assertTrue(drained.any { it.type == "kioskExit" })
        val freshLog = EventLog(context)
        assertTrue("in-flight urgent kiosk event must survive process restart", freshLog.hasUrgentKioskEvent())

        // Partial ack that stops before the urgent event keeps it detected.
        freshLog.delivered(100)
        assertTrue(freshLog.hasUrgentKioskEvent())

        // Full delivery clears it.
        freshLog.drain(EventLog.CAP)
        freshLog.delivered(null)
        assertFalse(freshLog.hasUrgentKioskEvent())
    }

    @Test
    fun `startup reconciliation fails open to Unscheduled when empty with no config or when dual-corrupt`() {
        // 1) Empty copies + no schedule in config history -> Loading -> Unscheduled.
        val emptyConfig = InMemoryConfigStateStore()
        val emptyStore = CheckInScheduleStore.inMemory(configStateStore = emptyConfig, awaitInitialReconcile = true)
        assertEquals(ScheduleLoadState.Loading, emptyStore.state.value)
        assertEquals(ScheduleLoadState.Loading, emptyStore.loadBlocking())
        emptyStore.reconcileWithConfig(emptyConfig)
        assertEquals(ScheduleLoadState.Unscheduled, emptyStore.state.value)

        // 2) Dual corruption beyond recovery + config history still carries schedule -> fails open to Unscheduled!
        val primary = CheckInScheduleStore.InMemoryStorage()
        val mirror = CheckInScheduleStore.InMemoryStorage()
        primary.record = CheckInScheduleStore.RawRecord(true, 2L, "scheduled", "{bad", "bad")
        mirror.record = CheckInScheduleStore.RawRecord(true, 2L, "scheduled", "{bad", "bad")
        val configWithSchedule = InMemoryConfigStateStore().apply {
            save(ConfigApplyPayload(revision = "r9", configurationId = 1, checkInSchedule = canonicalWeekday))
        }
        val events = RecordingEventSink()
        val corruptStore = CheckInScheduleStore(
            primary = primary,
            mirror = mirror,
            configStateStore = configWithSchedule,
            events = events,
            awaitInitialReconcile = true,
        )
        corruptStore.reconcileWithConfig(configWithSchedule)
        assertEquals(ScheduleLoadState.Unscheduled, corruptStore.state.value)
        assertTrue(events.recorded.any { it.first == EventType.STORAGE_RECOVERED })
        assertEquals(ConfigStateStore.STALE_REVISION, configWithSchedule.revision())
    }

    @Test
    fun `failed primary write during reconciliation keeps recovered Scheduled in memory and marks config stale`() {
        val primary = CheckInScheduleStore.InMemoryStorage().apply { failWrites = true }
        val mirror = CheckInScheduleStore.InMemoryStorage()
        val configStore = InMemoryConfigStateStore().apply {
            delivered = ConfigApplyPayload(revision = "r-deliv", configurationId = 1, checkInSchedule = weekdaySchedule)
        }
        val store = CheckInScheduleStore(
            primary = primary,
            mirror = mirror,
            configStateStore = configStore,
            awaitInitialReconcile = true,
        )

        store.reconcileWithConfig(configStore)

        assertEquals(
            "recovered valid schedule must stay Scheduled despite primary write failure",
            ScheduleLoadState.Scheduled(canonicalWeekday),
            store.state.value,
        )
        assertTrue("partial write must flag store as needing repair", store.isRepairNeeded())
        assertTrue("mirror write must remain persisted", mirror.record.hasAnyKeys)
        assertEquals(
            "config revision must be marked stale for resync",
            ConfigStateStore.STALE_REVISION,
            configStore.revision(),
        )
    }

    @Test
    fun `unexpected runtime exception during reconciliation transitions out of Loading cleanly`() {
        val backing = InMemoryConfigStateStore()
        val throwingConfigStore = object : ConfigStateStore by backing {
            override var delivered: ConfigApplyPayload?
                get() = error("corrupt config db")
                set(_) = Unit
            override fun load(): ConfigApplyPayload? = error("corrupt config db")
        }
        val store = CheckInScheduleStore(
            primary = CheckInScheduleStore.InMemoryStorage(),
            mirror = CheckInScheduleStore.InMemoryStorage(),
            configStateStore = throwingConfigStore,
            awaitInitialReconcile = true,
        )
        assertEquals(ScheduleLoadState.Loading, store.state.value)

        // Must NOT throw and must NOT strand the store in Loading forever.
        store.reconcileWithConfig(throwingConfigStore)
        assertEquals(ScheduleLoadState.Unscheduled, store.state.value)
        assertEquals("config store marked stale on unexpected reconciliation error", 1L, backing.staleMarks)
    }
}
