package com.mdmesh.core.sync

import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.mdmesh.core.config.ConfigApplier
import com.mdmesh.core.config.ConfigSection
import com.mdmesh.core.config.SectionRun
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeGuardDevice
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskGuard
import com.mdmesh.core.kiosk.LoggedRecords
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.kiosk.OverlayReads
import com.mdmesh.proto.ConfigAppAccess
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The lock-task callbacks' reconcile settles the guard and never retries with backoff: a retrying run would hold back
 * the run queued behind it (a later lock-task change), leaving the guard on after a kiosk ends.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KioskGuardWorkerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val d = FakeGuardDevice(apps = mutableMapOf("com.a" to emptyList()))
    private val applier = KioskApplier(
        FakeController(KioskResult.Ok).apply { allowlist = listOf("com.a", "com.mdmesh.agent") },
        InMemoryKioskStateStore(), FakeHome(), ComponentName("com.mdmesh.agent", "b"),
        guard = KioskGuard(d, LoggedRecords(d), "com.mdmesh.agent", overlays = OverlayReads.None) { true },
    ) { true }

    /** Counts the app access rechecks the worker makes, and fails them when [failure] is set. */
    private val rechecks = mutableListOf<Set<String>>()
    private var failure: Throwable? = null
    private val probe = object : ConfigSection {
        override val name = "probe"
        override fun manages(doc: ConfigApplyPayload, key: String) = false
        override fun apply(run: SectionRun) = Unit
        override fun applyPackages(doc: ConfigApplyPayload, pkgs: Set<String>): Map<String, String> {
            rechecks += pkgs
            failure?.let { throw it }
            return emptyMap()
        }
    }
    private val configStore = InMemoryConfigStateStore().apply {
        delivered = ConfigApplyPayload(revision = "r1", appAccess = listOf(ConfigAppAccess("com.b", "hidden")))
    }
    private val config = ConfigApplier(fixedToggles(), applier, configStore, listOf(probe))

    private fun worker(attempt: Int, a: KioskApplier = applier, netDelay: Long = 0L, usableBefore: Boolean = false) =
        TestListenableWorkerBuilder<KioskGuardWorker>(context)
            .setRunAttemptCount(attempt)
            .setInputData(
                workDataOf(KioskGuardWorker.NET_DELAY to netDelay, KioskGuardWorker.NET_USABLE to usableBefore),
            )
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters) =
                    KioskGuardWorker(appContext, params, a, config)
            })
            .build()

    private val kioskA = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
    private val home = FakeHome()
    private val c = FakeController(KioskResult.Ok)
    private fun saved(locked: Boolean) =
        KioskApplier(c, InMemoryKioskStateStore(kioskA), home, ComponentName("com.mdmesh.agent", "b")) { locked }

    @Test fun `a lock-change run claims HOME for the saved kiosk`() {
        runBlocking { worker(0, saved(locked = true)).doWork() }
        assertEquals(listOf("claim:true"), home.log)
        assertEquals(1, c.claims.size)
    }

    @Test fun `the net backs off while the screen is off or locked, and claims only at a second usable run`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val power = shadowOf(context.getSystemService(PowerManager::class.java))
        fun net(delay: Long, usableBefore: Boolean = false): List<Long> {
            val run = worker(0, saved(false), delay, usableBefore)
            assertEquals(ListenableWorker.Result.success(), runBlocking { run.doWork() })
            val queued = WorkManager.getInstance(context).getWorkInfosForUniqueWork(KioskGuardWorker.NET_NAME).get()
            return queued.map { it.initialDelayMillis }.sorted()
        }
        val first = KioskGuardWorker.NET_FIRST_MS
        power.setIsInteractive(false)
        assertEquals("screen off: doubled", listOf(2 * first), net(first))
        assertEquals("up to the cap", listOf(2 * first, KioskGuardWorker.NET_MAX_MS), net(KioskGuardWorker.NET_MAX_MS))
        power.setIsInteractive(true)
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        assertEquals("locked keyguard: still unusable", 3, net(first).size)
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        assertTrue("usable after a back-off: a whole delay more", first in net(2 * first))
        assertEquals("shown again", listOf("launcher"), home.log)
        assertEquals("not queued again", 4, net(first, usableBefore = true).size)
        assertEquals("fails closed", listOf("launcher", "launcher", "claim:true"), home.log)
    }

    // A lock that is only slow (up to 68 s under load) mustn't get HOME announced unlocked (#344): a screen that
    // comes on just before the first net run gets the kiosk shown again, and HOME only 30 s later.
    @Test fun `one run that finds the screen usable shows the kiosk again, and tells the next run`() {
        val heard = mutableListOf<Boolean>()
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters) =
                object : Worker(appContext, params) { override fun doWork() = Result.success() }
                    .also { heard += params.inputData.getBoolean(KioskGuardWorker.NET_USABLE, false) }
        }
        val config = Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(factory).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        val a = saved(locked = false)
        runBlocking { worker(0, a, KioskGuardWorker.NET_FIRST_MS).doWork() }
        assertEquals("shown again, HOME not claimed", listOf("launcher"), home.log)
        assertTrue(c.claims.isEmpty())
        val next = WorkManager.getInstance(context).getWorkInfosForUniqueWork(KioskGuardWorker.NET_NAME).get().single()
        requireNotNull(WorkManagerTestInitHelper.getTestDriver(context)).setInitialDelayMet(next.id)
        assertEquals("the next run hears the screen was usable", listOf(true), heard)
    }

    @Test fun `a run settles the guard`() {
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker(0).doWork() })
        assertEquals(PERMISSION_POLICY_AUTO_GRANT, d.policy)
    }

    @Test fun `a normal run rechecks the app access rules, and a net run does not`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker(0).doWork() })
        assertEquals(listOf(setOf("com.b")), rechecks)

        rechecks.clear()
        runBlocking { worker(0, saved(false), KioskGuardWorker.NET_FIRST_MS).doWork() }
        assertEquals(emptyList<Set<String>>(), rechecks)
    }

    @Test fun `a recheck that fails still succeeds, and is not retried`() {
        failure = IllegalStateException("device policy died")
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker(0).doWork() })
        assertEquals(1, rechecks.size)
    }

    @Test fun `a recheck that fails does not undo the guard`() {
        failure = IllegalStateException("device policy died")
        runBlocking { worker(0).doWork() }
        assertEquals(PERMISSION_POLICY_AUTO_GRANT, d.policy)
    }

    @Test fun `a cancellation during the recheck is not swallowed`() {
        failure = CancellationException("stopped")
        val thrown = runCatching { runBlocking { worker(0).doWork() } }
        assertTrue(thrown.exceptionOrNull() is CancellationException)
    }

    @Test fun `a run the device refuses ends, for the next start, apply or lock-task change`() {
        d.ignorePolicy = true
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker(0).doWork() })
    }

    @Test fun `a lock-task change while a run is queued queues another run after it`() {
        // An executor that never runs anything: the first run stays queued, as one waiting on the applier's lock.
        val config = Configuration.Builder().setExecutor { }.build()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context, config, WorkManagerTestInitHelper.ExecutorsMode.PRESERVE_EXECUTORS,
        )
        KioskGuardWorker.schedule(context)
        KioskGuardWorker.schedule(context)
        val runs = WorkManager.getInstance(context).getWorkInfosForUniqueWork(KioskGuardWorker.NAME).get()
        assertEquals("the second change isn't dropped", 2, runs.size)
    }
}
