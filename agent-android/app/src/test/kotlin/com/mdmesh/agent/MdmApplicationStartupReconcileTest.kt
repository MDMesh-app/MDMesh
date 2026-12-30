package com.mdmesh.agent

import android.content.Context
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.core.capability.CapabilitySource
import com.mdmesh.core.command.CommandDispatcher
import com.mdmesh.core.install.InstallIntegrityPolicy
import com.mdmesh.core.net.MdmApi
import com.mdmesh.core.net.ResponseEnvelope
import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.core.schedule.SafetyContactTracker
import com.mdmesh.core.schedule.ScheduleGate
import com.mdmesh.core.state.DeviceStateSource
import com.mdmesh.core.store.DeviceIdStore
import com.mdmesh.core.store.DeviceIdentity
import com.mdmesh.core.store.EnrollTokenProvider
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.sync.CheckInCoordinator
import com.mdmesh.core.sync.CheckInWorker
import com.mdmesh.core.sync.EnrollmentManager
import com.mdmesh.core.sync.InMemoryLastCheckIn
import com.mdmesh.core.sync.PendingResults
import com.mdmesh.core.sync.SyncStatus
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.core.telemetry.TelemetrySource
import com.mdmesh.proto.AgentCheckInRequest
import com.mdmesh.proto.AgentCheckInResponse
import com.mdmesh.proto.AgentDeviceStateDto
import com.mdmesh.proto.AgentEnrollRequest
import com.mdmesh.proto.AgentEnrollResponse
import com.mdmesh.proto.AgentInfo
import com.mdmesh.proto.Capabilities
import com.mdmesh.proto.CapabilityMatrix
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.DailyTimeWindow
import com.mdmesh.proto.DeviceInfo
import com.mdmesh.proto.TelemetryEventDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Verifies [MdmApplication.runStartupReconcile] suppresses duplicate `mdm-checkin-start` root scheduling
 * when a waiting startup worker already completed while reconciliation was delayed in `onChanged`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MdmApplicationStartupReconcileTest {

    private val app: MdmApplication = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        runBlocking { app.startupReconcileJob?.join() }
        app.getSharedPreferences(STARTUP_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        app.getSharedPreferences(STARTUP_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private class RecordingApi(private val failCheckIn: Boolean) : MdmApi {
        val checkIns = CopyOnWriteArrayList<AgentCheckInRequest>()
        override suspend fun enroll(request: AgentEnrollRequest): ResponseEnvelope<AgentEnrollResponse> =
            error("unexpected enroll")

        override suspend fun checkIn(
            authorization: String,
            request: AgentCheckInRequest,
        ): ResponseEnvelope<AgentCheckInResponse> {
            checkIns += request
            if (failCheckIn) throw IOException("HTTP 503")
            return ResponseEnvelope(
                status = "OK",
                message = null,
                data = AgentCheckInResponse(commands = emptyList(), resultsAccepted = request.results.size),
            )
        }
    }

    private fun buildCoordinator(api: MdmApi, scheduleStore: CheckInScheduleStore): CheckInCoordinator {
        val identity = object : DeviceIdentity {
            override suspend fun current(): String = "srv-1"
            override suspend fun secret(): String = "sek-1"
            override suspend fun saveCredentials(id: String, secret: String?) = Unit
        }
        val caps = CapabilitySource { deviceId ->
            CapabilityMatrix(
                agent = AgentInfo(version = "0.1.0", packageName = "com.mdmesh.agent"),
                device = DeviceInfo(id = deviceId, androidSdkInt = 34, isDeviceOwner = true),
                capabilities = Capabilities(policy = listOf("wifi")),
            )
        }
        val events = object : EventSink {
            override fun record(type: String, detail: String?) = Unit
            override fun drain(max: Int): List<TelemetryEventDto> = emptyList()
            override fun restore(events: List<TelemetryEventDto>) = Unit
        }
        val gate = ScheduleGate(
            scheduleStore = scheduleStore,
            safetyContact = SafetyContactTracker.inMemory().apply { recordSuccess("srv-1") },
            clock = { Instant.parse("2026-03-02T10:00:00Z") },
            zone = { ZoneId.of("UTC") },
        )
        val tokenProvider = object : EnrollTokenProvider {
            override suspend fun token(): String? = null
        }
        return CheckInCoordinator(
            api = api,
            enrollment = EnrollmentManager(api, identity, tokenProvider, caps, events),
            identity = identity,
            capabilitySource = caps,
            dispatcher = CommandDispatcher(emptyList()),
            pending = PendingResults(),
            stateSource = DeviceStateSource {
                AgentDeviceStateDto(
                    battery = 90,
                    charging = true,
                    locked = false,
                    kioskActive = false,
                    androidRelease = "14",
                    lastBootAt = 1_700_000_000_000L,
                )
            },
            telemetrySource = TelemetrySource { null },
            eventSink = events,
            installIntegrity = InstallIntegrityPolicy(),
            syncStatus = SyncStatus(InMemoryLastCheckIn().apply { okAtMs = 1_000L }),
            scheduleGate = gate,
        )
    }

    private fun initWorkManager(pool: ExecutorService, coordinator: CheckInCoordinator): WorkManager {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder()
                .setExecutor(pool)
                .setTaskExecutor(pool)
                .setWorkerFactory(object : WorkerFactory() {
                    override fun createWorker(c: Context, n: String, p: WorkerParameters): ListenableWorker =
                        CheckInWorker(c, p, coordinator)
                })
                .build(),
            WorkManagerTestInitHelper.ExecutorsMode.PRESERVE_EXECUTORS,
        )
        return WorkManager.getInstance(app)
    }

    private fun fakeDeviceIdStore(): DeviceIdStore {
        val prefs = MutableStateFlow(preferencesOf(stringPreferencesKey("server_device_id") to "srv-1"))
        return DeviceIdStore(object : DataStore<Preferences> {
            override val data: Flow<Preferences> = prefs
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                transform(prefs.value).also { prefs.value = it }
        })
    }

    private fun runMdmApplicationDelayedReconcileTest(serverFails: Boolean) {
        val openSchedule = ConfigCheckInSchedule(
            window = DailyTimeWindow(days = listOf(1, 2, 3, 4, 5), startMinute = 480, endMinute = 960),
        )
        val configStore = InMemoryConfigStateStore().apply {
            delivered = ConfigApplyPayload(revision = "rev-1", checkInSchedule = openSchedule)
        }
        val onChangedEntered = CountDownLatch(1)
        val releaseOnChanged = CountDownLatch(1)
        val scheduleStore = CheckInScheduleStore.inMemory(
            configStateStore = configStore,
            onChanged = {
                onChangedEntered.countDown()
                releaseOnChanged.await(5, TimeUnit.SECONDS)
            },
            autoLoad = false,
            awaitInitialReconcile = true,
        )
        val origSchedule = app.scheduleStore
        val origConfig = app.configStateStore
        val origDeviceId = app.deviceIdStore
        app.scheduleStore = scheduleStore
        app.configStateStore = configStore
        app.deviceIdStore = fakeDeviceIdStore()

        val api = RecordingApi(failCheckIn = serverFails)
        val pool = Executors.newFixedThreadPool(3)
        try {
            val wm = initWorkManager(pool, buildCoordinator(api, scheduleStore))
            val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(app))
            val handledBefore = CheckInWorker.currentStartupHandledSeq

            CheckInWorker.scheduleAfterStartupReconcile(app)
            val startId = wm.getWorkInfosForUniqueWork(START_NAME).get().single().id
            driver.setAllConstraintsMet(startId)
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.RUNNING }
            Thread.sleep(30)

            val reconcileDone = CountDownLatch(1)
            pool.execute {
                runBlocking { app.runStartupReconcile(handledBefore) }
                reconcileDone.countDown()
            }
            assertTrue(onChangedEntered.await(2, TimeUnit.SECONDS))
            awaitMainUntil { wm.getWorkInfoById(startId).get()?.state == WorkInfo.State.SUCCEEDED }

            releaseOnChanged.countDown()
            assertTrue(reconcileDone.await(2, TimeUnit.SECONDS))
            repeat(3) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }

            assertEquals("must send strictly 1 POST, never a duplicate second root", 1, api.checkIns.size)
            assertEquals(0, wm.getWorkInfosByTag(START_NAME).get().count { !it.state.isFinished })
            val pendingNow = wm.getWorkInfosForUniqueWork(NOW_NAME).get().count { !it.state.isFinished }
            assertEquals(if (serverFails) 1 else 0, pendingNow)
        } finally {
            releaseOnChanged.countDown()
            shutdownWorkManager(pool)
            app.scheduleStore = origSchedule
            app.configStateStore = origConfig
            app.deviceIdStore = origDeviceId
        }
    }

    private fun shutdownWorkManager(pool: ExecutorService) {
        runCatching { WorkManager.getInstance(app).cancelAllWork().result.get(2, TimeUnit.SECONDS) }
        repeat(5) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        pool.shutdown()
        pool.awaitTermination(2, TimeUnit.SECONDS)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        pool.shutdownNow()
    }

    private fun awaitMainUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        if (!condition()) throw AssertionError("Condition not met within ${timeoutMs}ms")
    }

    @Test
    fun `MdmApplication startup reconcile suppresses duplicate root after waiting START_NAME HTTP 200`() =
        runMdmApplicationDelayedReconcileTest(serverFails = false)

    @Test
    fun `MdmApplication startup reconcile suppresses duplicate root after waiting START_NAME HTTP 503`() =
        runMdmApplicationDelayedReconcileTest(serverFails = true)

    private companion object {
        const val START_NAME = "mdm-checkin-start"
        const val NOW_NAME = "mdm-checkin-now"
        const val STARTUP_PREFS = "mdm_checkin_startup_prefs"
    }
}
