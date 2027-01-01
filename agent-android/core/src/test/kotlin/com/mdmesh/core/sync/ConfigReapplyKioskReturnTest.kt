package com.mdmesh.core.sync

import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.mdmesh.core.config.ConfigApplier
import com.mdmesh.core.config.PrivateDnsRetryScheduler
import com.mdmesh.core.install.UninstallAppsHoldHealer
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeGuardDevice
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskGuard
import com.mdmesh.core.kiosk.LoggedRecords
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.reportedRevision
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.kiosk.OverlayReads
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.privatedns.PrivateDnsControl
import com.mdmesh.policy.uninstallapps.UninstallAppsHold
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigPrivateDns
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy

/** The start-time re-apply (boot, agent update) arms the guard and brings back a kiosk lock task left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfigReapplyKioskReturnTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Any EventSink shape the agent has had (this test is backported too). */
    private val events = Proxy.newProxyInstance(EventSink::class.java.classLoader, arrayOf(EventSink::class.java)) {
            _, method, _ ->
        if (method.name == "drain") emptyList<Any>() else Unit
    } as EventSink

    private val noOpHealer = UninstallAppsHoldHealer(
        hold = UninstallAppsHold(),
        restrictions = object : RestrictionAccess {
            override fun isDeviceOwner() = false
            override fun holdsRestriction(key: String) = false
            override fun addRestriction(key: String) = Unit
            override fun clearRestriction(key: String) = Unit
            override fun hasRestriction(key: String) = false
        },
        configuredUninstallApps = { null },
    )

    @Test fun `a kiosk saved with lock task off is armed and shown again`() {
        val d = FakeGuardDevice(apps = mutableMapOf("com.a" to emptyList()))
        val home = FakeHome()
        val store = InMemoryKioskStateStore()
        val saved = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        runBlocking { store.save(saved) }
        val kiosk = KioskApplier(
            FakeController(KioskResult.Ok), store, home, ComponentName("com.mdmesh.agent", "b"),
            guard = KioskGuard(d, LoggedRecords(d), "com.mdmesh.agent", overlays = OverlayReads.None) { false },
        ) { false } // the update ended lock task
        val config = InMemoryConfigStateStore()
        val applier = ConfigApplier(fixedToggles(), kiosk, {}, config, setPowerMode = {})
        val stores = AgentDataStores({ File(tmp.root, "$it.preferences_pb") }, config, events)
        val worker = TestListenableWorkerBuilder<ConfigReapplyWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters) =
                    ConfigReapplyWorker(appContext, params, applier, kiosk, stores, events, noOpHealer)
            })
            .build()
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })
        assertTrue("armed", kiosk.protectsApp("com.a"))
        assertEquals("HOME waits for the lock", listOf("cleared:com.a", "launcher"), home.log)
    }

    @Test fun `boot without a kiosk restores statusBarDisabled to false`() {
        val controller = FakeController(KioskResult.Ok)
        val kiosk = KioskApplier(
            controller, InMemoryKioskStateStore(), FakeHome(), ComponentName("com.mdmesh.agent", "b"),
        ) { false }
        val config = InMemoryConfigStateStore()
        val applier = ConfigApplier(fixedToggles(), kiosk, {}, config, setPowerMode = {})
        val stores = AgentDataStores({ File(tmp.root, "$it.preferences_pb") }, config, events)
        val worker = TestListenableWorkerBuilder<ConfigReapplyWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters) =
                    ConfigReapplyWorker(appContext, params, applier, kiosk, stores, events, noOpHealer)
            })
            .build()
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })
        assertEquals(listOf(false), controller.statusBar)
    }

    @Test fun `periodic worker self-heals deferred privateDns without re-entering a manually exited kiosk`() {
        val controller = FakeController(KioskResult.Ok)
        val kiosk = KioskApplier(
            controller, InMemoryKioskStateStore(), FakeHome(), ComponentName("com.mdmesh.agent", "b"),
        ) { false }
        val config = InMemoryConfigStateStore()
        val applied = mutableListOf<ConfigPrivateDns>()
        var nextOutcome: PolicyOutcome = PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING)
        val privateDns = object : PrivateDnsControl {
            override fun isSupported() = true
            override fun apply(config: ConfigPrivateDns): PolicyOutcome {
                applied += config
                return nextOutcome
            }
            override fun release() = PolicyOutcome.Applied
        }
        val applier = ConfigApplier(fixedToggles(), kiosk, {}, config, setPowerMode = {}, privateDns = privateDns)
        val desired = ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net", lock = true)
        runBlocking {
            applier.apply(
                ConfigApplyPayload(
                    revision = "r1",
                    kiosk = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a")),
                    privateDns = desired,
                ),
            )
            // Operator exited kiosk manually; periodic self-heal must NOT re-enter kiosk.
            kiosk.exit()
        }
        val entersBefore = controller.enters.size
        nextOutcome = PolicyOutcome.Applied

        val stores = AgentDataStores({ File(tmp.root, "$it.preferences_pb") }, config, events)
        val worker = TestListenableWorkerBuilder<ConfigReapplyWorker>(context)
            .setInputData(workDataOf(ConfigReapplyWorker.KEY_PERIODIC to true))
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters) =
                    ConfigReapplyWorker(appContext, params, applier, kiosk, stores, events, noOpHealer)
            })
            .build()
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })
        assertEquals(listOf(desired, desired), applied)
        assertEquals("periodic self-heal must not re-enter kiosk", entersBefore, controller.enters.size)
    }

    private fun periodicWork(wm: WorkManager) =
        wm.getWorkInfosForUniqueWork(ConfigReapplyWorker.UNIQUE_PERIODIC_NAME).get()

    @Test fun `periodic worker is gated on Deferred host_not_serving and cancels on recovery or removal`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val wm = WorkManager.getInstance(context)
        val kiosk = KioskApplier(
            FakeController(KioskResult.Ok),
            InMemoryKioskStateStore(),
            FakeHome(),
            ComponentName("com.mdmesh.agent", "b"),
        ) { false }
        val config = InMemoryConfigStateStore()
        var nextOutcome: PolicyOutcome = PolicyOutcome.Applied
        val privateDns = object : PrivateDnsControl {
            override fun isSupported() = true
            override fun apply(config: ConfigPrivateDns): PolicyOutcome = nextOutcome
            override fun release() = PolicyOutcome.Applied
        }
        val scheduler = object : PrivateDnsRetryScheduler {
            override fun schedule() = ConfigReapplyWorker.schedulePeriodic(context)
            override fun cancel() = ConfigReapplyWorker.cancelPeriodic(context)
            override fun onRecovered() = CheckInWorker.scheduleAfterCurrent(context)
        }
        val applier = ConfigApplier(
            fixedToggles(), kiosk, {}, config,
            setPowerMode = {}, privateDns = privateDns, privateDnsRetry = scheduler,
        )
        val desired = ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net", lock = true)

        // (a) Normal unmanaged & applied configs must NOT enqueue the periodic worker.
        runBlocking {
            applier.apply(ConfigApplyPayload(revision = "r0"))
            applier.apply(ConfigApplyPayload(revision = "r1", privateDns = desired))
        }
        assertTrue("periodic worker must not run on normal configs", periodicWork(wm).isEmpty())

        // (b) Deferred(host_not_serving) schedules periodic worker with NetworkType.CONNECTED.
        nextOutcome = PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING)
        runBlocking { applier.apply(ConfigApplyPayload(revision = "r2", privateDns = desired)) }
        val deferredWork = periodicWork(wm)
        assertEquals(1, deferredWork.size)
        assertEquals(WorkInfo.State.ENQUEUED, deferredWork.single().state)
        assertEquals(NetworkType.CONNECTED, deferredWork.single().constraints.requiredNetworkType)

        // (c) Successful periodic retry cancels worker, marks config stale, and enqueues immediate check-in.
        nextOutcome = PolicyOutcome.Applied
        val stores = AgentDataStores({ File(tmp.root, "$it.preferences_pb") }, config, events)
        val worker = TestListenableWorkerBuilder<ConfigReapplyWorker>(context)
            .setInputData(workDataOf(ConfigReapplyWorker.KEY_PERIODIC to true))
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters) =
                    ConfigReapplyWorker(appContext, params, applier, kiosk, stores, events, noOpHealer)
            })
            .build()
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })
        assertTrue(periodicWork(wm).all { it.state == WorkInfo.State.CANCELLED })
        assertEquals(ConfigStateStore.STALE_REVISION, config.reportedRevision())
        val checkIns = wm.getWorkInfosForUniqueWork(CheckInWorker.NOW_NAME).get()
        assertTrue("convergence must nudge check-in", checkIns.any { it.state == WorkInfo.State.ENQUEUED })

        // (d) Re-entering Deferred then removing privateDns cancels periodic worker.
        nextOutcome = PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING)
        runBlocking { applier.apply(ConfigApplyPayload(revision = "r3", privateDns = desired)) }
        assertTrue(periodicWork(wm).any { it.state == WorkInfo.State.ENQUEUED })
        runBlocking { applier.apply(ConfigApplyPayload(revision = "r4")) }
        assertTrue(periodicWork(wm).all { it.state == WorkInfo.State.CANCELLED })
    }
}
