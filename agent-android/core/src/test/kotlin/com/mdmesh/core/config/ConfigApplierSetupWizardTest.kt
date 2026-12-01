package com.mdmesh.core.config

import android.content.ComponentName
import android.content.Context
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.core.kiosk.AndroidUserSetup
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.SetupWait
import com.mdmesh.core.kiosk.UserSetup
import com.mdmesh.core.store.ConfigStateStore.Companion.STALE_REVISION
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.sync.CheckInWorker
import com.mdmesh.core.sync.ConfigReapplyWorker
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A configuration's kiosk and the setup wizard ([UserSetup]), with the agent's real [AndroidUserSetup]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfigApplierSetupWizardTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val workManager by lazy { WorkManager.getInstance(context) }

    private val config = InMemoryConfigStateStore()
    private val saved = InMemoryKioskStateStore()
    private val controller = FakeController(KioskResult.Ok)
    private var boot = 1L
    private var now = 0L

    /** The revision each check-in the applier asked for would report, read when it asked. */
    private val checkIns = mutableListOf<String?>()

    private val kioskDoc = ConfigApplyPayload(
        revision = "k1",
        policies = mapOf("wifi" to true),
        kiosk = KioskApplyPayload(mode = "single", pinPackage = "com.a"),
    )

    /** One process of the agent: a new one after a reboot or a kill, sharing the device's storage. */
    private fun setup() =
        AndroidUserSetup(context, bootCount = { boot }, elapsed = { now }, looper = Looper.getMainLooper())

    private fun applier(userSetup: UserSetup = setup()): ConfigApplier {
        val wifi = object : TogglePolicy {
            override val capabilityKey = "wifi"
            override fun isSupported() = true
            override fun setEnabled(enabled: Boolean) = PolicyOutcome.Applied
        }
        val kiosk = KioskApplier(controller, saved, FakeHome(), ComponentName("a", "b")) { false }
        return ConfigApplier(fixedToggles("wifi" to wifi), kiosk, {}, config, setPowerMode = {}, userSetup = userSetup,
            checkInAfter = { checkIns += config.revision() })
    }

    @Before
    fun setUp() {
        // The re-apply and check-in only need to be enqueued here; the timer runs for real.
        val factory = object : WorkerFactory() {
            override fun createWorker(context: Context, name: String, params: WorkerParameters): ListenableWorker? =
                when (name) {
                    ConfigReapplyWorker::class.java.name, CheckInWorker::class.java.name ->
                        object : Worker(context, params) { override fun doWork() = Result.success() }
                    else -> null
                }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setWorkerFactory(factory).setExecutor(SynchronousExecutor()).build(),
        )
        setupComplete(false)
    }

    @Test fun `a kiosk from no kiosk waits for the wizard, and the rest of the configuration applies`() = runTest {
        val result = applier().apply(kioskDoc)

        assertEquals(ConfigOutcome.deferred(UserSetup.INCOMPLETE), result.outcomes["kiosk"])
        assertEquals(ConfigOutcome.APPLIED, result.outcomes["policies.wifi"])
        assertTrue("the start the server matches (ConfigReconcileDecision.KIOSK_SETUP_WIZARD)",
            result.outcomes["kiosk"].orEmpty().startsWith("deferred: setup wizard not finished"))
        assertNull("not entered", controller.entered)
        assertEquals("saved, for the re-apply when setup finishes", "k1", config.load()?.revision)
        assertEquals("the cap is set", SetupWait.CAP_MS, timers().single().initialDelayMillis)
    }

    @Test fun `a device already in a kiosk gets the configuration's kiosk at once`() = runTest {
        saved.save(KioskApplyPayload(mode = "single", pinPackage = "com.b"))

        val result = applier().apply(kioskDoc)

        assertEquals(ConfigOutcome.APPLIED, result.outcomes["kiosk"])
        assertTrue(controller.enters.isNotEmpty())
        assertTrue("no wait", timers().isEmpty())
    }

    @Test fun `setup finishing re-applies as a follow-up, so a running boot re-apply can't drop it`() = runTest {
        applier().apply(kioskDoc)
        ConfigReapplyWorker.scheduleNow(context) // a boot re-apply on its own name, KEEP
        setupComplete(true)

        assertEquals(1, followUps().size)
        assertEquals("the cap timer is dropped", WorkInfo.State.CANCELLED, timers().single().state)
        assertTrue("no check-in alongside the re-apply: it would report the kiosk still deferred",
            workManager.getWorkInfosByTag(CheckInWorker::class.java.name).get().isEmpty())
        setupComplete(true)
        assertEquals("one follow-up, not one per change", 1, followUps().size)
    }

    @Test fun `the re-apply after setup finishes enters the saved configuration's kiosk`() = runTest {
        val a = applier()
        a.apply(kioskDoc)
        setupComplete(true)

        val result = a.reapplyPersisted()

        assertEquals(ConfigOutcome.APPLIED, result?.outcomes?.get("kiosk"))
        assertEquals(1, controller.enters.size)
        assertEquals("the server re-sends: the console sees the kiosk entered", STALE_REVISION, config.revision())
        assertEquals("one check-in, after the mark", listOf(STALE_REVISION), checkIns)
    }

    @Test fun `setup finishing while an apply defers the kiosk still has the server re-send`() = runTest {
        // The apply asks just before setup finishes, and saves its document after the observer has already fired.
        var waits = true
        val a = applier(object : UserSetup {
            override fun kioskWaits() = waits.also { waits = false }
        })
        assertEquals(ConfigOutcome.deferred(UserSetup.INCOMPLETE), a.apply(kioskDoc).outcomes["kiosk"])
        assertEquals("k1", config.revision())

        a.reapplyPersisted() // the follow-up re-apply

        assertEquals(1, controller.enters.size)
        assertEquals(STALE_REVISION, config.revision())
    }

    @Test fun `a re-apply over a kiosk already entered leaves the revision alone`() = runTest {
        val a = applier()
        setupComplete(true)
        a.apply(kioskDoc)

        a.reapplyPersisted()

        assertEquals("k1", config.revision())
        assertTrue("nothing new to report", checkIns.isEmpty())
    }

    @Test fun `kiosk turned off during the wait leaves nothing to enter when setup finishes`() = runTest {
        val a = applier()
        a.apply(kioskDoc)
        a.apply(ConfigApplyPayload(revision = "k2"))
        setupComplete(true)

        a.reapplyPersisted()

        assertTrue(controller.enters.isEmpty())
    }

    @Test fun `a process killed during the wait picks it up at the next start`() = runTest {
        applier().apply(kioskDoc)
        Settings.Secure.putInt(context.contentResolver, USER_SETUP_COMPLETE, 1) // while no process watches

        setup().resume()
        assertTrue("not on the caller's thread (the main thread at every start)", followUps().isEmpty())
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, followUps().size)
    }

    @Test fun `the cap within one boot enters over the wizard`() = runTest {
        applier().apply(kioskDoc)
        now = SetupWait.CAP_MS

        val result = applier().reapplyPersisted() // what the cap timer's follow-up runs

        assertEquals(ConfigOutcome.APPLIED, result?.outcomes?.get("kiosk"))
        assertEquals("the server re-sends: the console sees the kiosk entered", STALE_REVISION, config.revision())
        assertEquals("reported now, not at the next periodic check-in", listOf(STALE_REVISION), checkIns)
    }

    @Test fun `two reboots still wait, the third enters`() = runTest {
        applier().apply(kioskDoc)
        repeat(2) {
            boot++; now = 0
            assertEquals(ConfigOutcome.deferred(UserSetup.INCOMPLETE), applier().apply(kioskDoc).outcomes["kiosk"])
        }
        boot++

        assertEquals(ConfigOutcome.APPLIED, applier().apply(kioskDoc).outcomes["kiosk"])
    }

    @Test fun `the cap timer only schedules a follow-up re-apply`() = runTest {
        applier().apply(kioskDoc)
        val timer = timers().single()

        requireNotNull(WorkManagerTestInitHelper.getTestDriver(context)).setInitialDelayMet(timer.id)

        assertEquals(WorkInfo.State.SUCCEEDED, workManager.getWorkInfoById(timer.id).get()?.state)
        assertEquals(1, followUps().size)
    }

    @Test fun `neither setup signal readable reads as complete, and the kiosk enters`() = runTest {
        Settings.Global.putString(context.contentResolver, Settings.Global.DEVICE_PROVISIONED, null)
        Settings.Secure.putString(context.contentResolver, USER_SETUP_COMPLETE, null)

        assertEquals(ConfigOutcome.APPLIED, applier().apply(kioskDoc).outcomes["kiosk"])
    }

    @Test fun `device_provisioned stands in when user_setup_complete can't be read`() = runTest {
        Settings.Secure.putString(context.contentResolver, USER_SETUP_COMPLETE, null)
        Settings.Global.putInt(context.contentResolver, Settings.Global.DEVICE_PROVISIONED, 0)

        assertEquals(ConfigOutcome.deferred(UserSetup.INCOMPLETE), applier().apply(kioskDoc).outcomes["kiosk"])
    }

    private fun setupComplete(done: Boolean) {
        Settings.Secure.putInt(context.contentResolver, USER_SETUP_COMPLETE, if (done) 1 else 0)
        context.contentResolver.notifyChange(Settings.Secure.getUriFor(USER_SETUP_COMPLETE), null)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun followUps(): List<WorkInfo> =
        workManager.getWorkInfosForUniqueWork(ConfigReapplyWorker.FOLLOW_UP_NAME).get()

    private fun timers(): List<WorkInfo> = workManager.getWorkInfosForUniqueWork(ConfigReapplyWorker.TIMER_NAME).get()

    private companion object {
        const val USER_SETUP_COMPLETE = "user_setup_complete"
    }
}
