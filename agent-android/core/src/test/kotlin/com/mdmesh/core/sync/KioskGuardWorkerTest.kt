package com.mdmesh.core.sync

import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT
import android.content.ComponentName
import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeGuardDevice
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskGuard
import com.mdmesh.core.kiosk.LoggedRecords
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.KioskApplyPayload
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
        guard = KioskGuard(d, LoggedRecords(d), "com.mdmesh.agent") { true },
    ) { true }

    private fun worker(attempt: Int, a: KioskApplier = applier, netDelay: Long = 0L) =
        TestListenableWorkerBuilder<KioskGuardWorker>(context)
            .setRunAttemptCount(attempt)
            .setInputData(workDataOf(KioskGuardWorker.NET_DELAY to netDelay))
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters) =
                    KioskGuardWorker(appContext, params, a)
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

    @Test fun `the net backs off while the screen is unusable and claims only after a whole usable delay`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val power = shadowOf(context.getSystemService(PowerManager::class.java))
        fun net(delay: Long): List<Long> {
            assertEquals(ListenableWorker.Result.success(), runBlocking { worker(0, saved(false), delay).doWork() })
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
        assertTrue(home.log.isEmpty())
        assertEquals("not queued again", 4, net(first).size)
        assertEquals("fails closed", listOf("launcher", "claim:true"), home.log)
    }

    @Test fun `a run settles the guard`() {
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker(0).doWork() })
        assertEquals(PERMISSION_POLICY_AUTO_GRANT, d.policy)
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
