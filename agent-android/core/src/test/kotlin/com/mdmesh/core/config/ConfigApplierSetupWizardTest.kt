package com.mdmesh.core.config

import android.content.ComponentName
import android.content.Context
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
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
    private val home = FakeHome()
    private var boot = 1L
    private var now = 0L
    private var locked = false

    private val waits = ConfigOutcome.deferred(UserSetup.INCOMPLETE)

    private val kioskDoc = ConfigApplyPayload(
        revision = "k1",
        policies = mapOf("wifi" to true),
        kiosk = KioskApplyPayload(mode = "single", pinPackage = "com.a"),
    )

    /** One process of the agent: a new one after a reboot or a kill, sharing the device's storage. */
    private fun setup() = AndroidUserSetup(context, bootCount = { boot }, elapsed = { now })

    /** The applier and its kiosk, wired as in AgentModule: an entry ends the wait, an exit forgets it. */
    private fun appliers(userSetup: AndroidUserSetup = setup()): Pair<ConfigApplier, KioskApplier> {
        val wifi = object : TogglePolicy {
            override val capabilityKey = "wifi"
            override fun isSupported() = true
            override fun setEnabled(enabled: Boolean) = PolicyOutcome.Applied
        }
        val kiosk = KioskApplier(controller, saved, home, ComponentName("a", "b"), onEntered = { userSetup.endWait() },
            onExited = { userSetup.kioskExited() }, userSetup = userSetup) { locked }
        val toggles = fixedToggles("wifi" to wifi)
        return ConfigApplier(toggles, kiosk, {}, config, setPowerMode = {}, userSetup = userSetup) to kiosk
    }

    private fun applier() = appliers().first

    @Before
    fun setUp() {
        // The re-apply only needs to be enqueued here.
        val factory = object : WorkerFactory() {
            override fun createWorker(context: Context, name: String, params: WorkerParameters): ListenableWorker? =
                if (name == ConfigReapplyWorker::class.java.name) {
                    object : Worker(context, params) { override fun doWork() = Result.success() }
                } else {
                    null
                }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setWorkerFactory(factory).setExecutor(SynchronousExecutor()).build(),
        )
        setupComplete(false)
    }

    @Test fun `a kiosk waits for the wizard, and the rest of the configuration applies and is saved`() = runTest {
        val result = applier().apply(kioskDoc)

        assertEquals(waits, result.outcomes["kiosk"])
        assertEquals(ConfigOutcome.APPLIED, result.outcomes["policies.wifi"])
        assertNull("not entered", controller.entered)
        assertEquals("saved, for the re-apply when setup finishes", "k1", config.load()?.revision)
        assertTrue(waiting())
    }

    @Test fun `with lock task on, the configuration's kiosk applies at once, and a wait left behind ends`() = runTest {
        applier().apply(kioskDoc)
        locked = true

        assertEquals(ConfigOutcome.APPLIED, applier().apply(kioskDoc).outcomes["kiosk"])
        assertTrue(controller.enters.isNotEmpty())
        assertFalse(waiting())
    }

    @Test fun `with lock task off, a saved kiosk still waits, whatever the kiosk store says`() = runTest {
        saved.save(KioskApplyPayload(mode = "single", pinPackage = "com.b"))

        assertEquals(waits, applier().apply(kioskDoc).outcomes["kiosk"])
        assertNull(controller.entered)
        assertEquals("HOME released: the kiosk HOME can't lock over the wizard", listOf("claim:false"), home.log)
    }

    @Test fun `setup finishing queues one follow-up, which enters and leaves the revision alone`() = runTest {
        val a = applier()
        a.apply(kioskDoc)
        setupComplete(true)
        setupComplete(true)

        assertEquals("one follow-up, not one per change", 1, followUps().size)
        assertFalse(waiting())
        assertEquals(ConfigOutcome.APPLIED, a.reapplyPersisted()?.outcomes?.get("kiosk"))
        assertEquals(listOf(listOf("com.a")), controller.enters)
        assertEquals("k1", config.revision())
    }

    @Test fun `the configuration sent again once the kiosk runs reports it applied`() = runTest {
        val a = applier()
        a.apply(kioskDoc)
        setupComplete(true)
        a.reapplyPersisted()
        locked = true

        assertEquals(ConfigOutcome.APPLIED, a.apply(kioskDoc).outcomes["kiosk"])
    }

    @Test fun `kiosk enter during the wait ends it`() = runTest {
        val (a, kiosk) = appliers()
        a.apply(kioskDoc)

        kiosk.enter(KioskApplyPayload(mode = "single", pinPackage = "com.b"))
        setupComplete(true)

        assertFalse(waiting())
        assertTrue("nothing left to re-apply", followUps().isEmpty())
    }

    @Test fun `kiosk turned off during the wait ends it`() = runTest {
        val a = applier()
        a.apply(kioskDoc)
        a.apply(ConfigApplyPayload(revision = "k2"))
        setupComplete(true)

        assertFalse(waiting())
        assertTrue(followUps().isEmpty())
        assertNull(controller.entered)
    }

    @Test fun `a start after setup finished unwatched queues one follow-up, then clears the flag`() = runTest {
        applier().apply(kioskDoc)
        Settings.Secure.putInt(context.contentResolver, USER_SETUP_COMPLETE, 1) // no notification: nothing watched

        setup().resume()

        assertEquals(1, followUps().size)
        assertFalse("cleared once the follow-up is queued", waiting())
    }

    @Test fun `a kiosk an older agent saved over the wizard isn't shown again after the update, and waits`() = runTest {
        saved.save(kioskDoc.kiosk!!) // #295: entered over the wizard, lock task gone with the replaced process
        config.save(kioskDoc)
        val (a, kiosk) = appliers()

        assertFalse(kiosk.returnToKiosk())
        assertEquals("not launched, and HOME released", listOf("claim:false"), home.log)
        setupComplete(true)
        assertEquals(1, followUps().size)
        assertEquals("the re-apply enters it", ConfigOutcome.APPLIED, a.reapplyPersisted()?.outcomes?.get("kiosk"))
        assertTrue("HOME claimed again before the launcher shows",
            home.log.lastIndexOf("claim:true") in 1 until home.log.lastIndexOf("launcher"))
    }

    @Test fun `after Exit kiosk over the wizard, the next apply waits afresh`() = runTest {
        val (a, kiosk) = appliers()
        a.apply(kioskDoc)
        now = SetupWait.CAP_MS
        assertEquals("the cap: entered over the wizard", ConfigOutcome.APPLIED, a.apply(kioskDoc).outcomes["kiosk"])
        assertTrue("after a reboot too", kiosk.returnToKiosk())

        kiosk.exit()

        assertEquals(waits, a.apply(kioskDoc).outcomes["kiosk"])
        setupComplete(true)
        assertEquals(1, followUps().size)
    }

    @Test fun `an exit while the kiosk waits ends the wait, so setup finishing enters nothing`() = runTest {
        val (a, kiosk) = appliers()
        a.apply(kioskDoc)

        assertEquals(KioskResult.Ok, kiosk.exit())
        setupComplete(true)

        assertFalse(waiting())
        assertTrue("no re-apply queued", followUps().isEmpty())
        assertNull("nothing entered", controller.entered)
    }

    @Test fun `a start with no wait watches nothing`() = runTest {
        setup().resume()
        setupComplete(true)

        assertTrue(followUps().isEmpty())
    }

    @Test fun `the heartbeat releases the wait at its cap`() = runTest {
        val a = applier()
        a.apply(kioskDoc)
        val heartbeat = setup()
        now = SetupWait.CAP_MS - 1
        heartbeat.resume()
        assertTrue(followUps().isEmpty())

        now = SetupWait.CAP_MS
        heartbeat.resume()

        assertEquals(1, followUps().size)
        assertFalse(waiting())
        assertEquals("the re-apply enters over the wizard", ConfigOutcome.APPLIED,
            a.reapplyPersisted()?.outcomes?.get("kiosk"))
    }

    @Test fun `two reboots still wait, the third enters`() = runTest {
        applier().apply(kioskDoc)
        repeat(2) {
            boot++; now = 0
            assertEquals(waits, applier().apply(kioskDoc).outcomes["kiosk"])
        }
        boot++; now = 0

        assertEquals(ConfigOutcome.APPLIED, applier().apply(kioskDoc).outcomes["kiosk"])
    }

    @Test fun `neither setup signal readable reads as complete, and the kiosk enters`() = runTest {
        Settings.Global.putString(context.contentResolver, Settings.Global.DEVICE_PROVISIONED, null)
        Settings.Secure.putString(context.contentResolver, USER_SETUP_COMPLETE, null)

        assertEquals(ConfigOutcome.APPLIED, applier().apply(kioskDoc).outcomes["kiosk"])
    }

    @Test fun `device_provisioned stands in when user_setup_complete can't be read`() = runTest {
        Settings.Secure.putString(context.contentResolver, USER_SETUP_COMPLETE, null)
        Settings.Global.putInt(context.contentResolver, Settings.Global.DEVICE_PROVISIONED, 0)

        assertEquals(waits, applier().apply(kioskDoc).outcomes["kiosk"])
    }

    private fun setupComplete(done: Boolean) {
        Settings.Secure.putInt(context.contentResolver, USER_SETUP_COMPLETE, if (done) 1 else 0)
        context.contentResolver.notifyChange(Settings.Secure.getUriFor(USER_SETUP_COMPLETE), null)
    }

    private fun waiting() = context.getSharedPreferences("user_setup", 0).getBoolean("kiosk_waiting", false)

    private fun followUps(): List<WorkInfo> =
        workManager.getWorkInfosForUniqueWork(ConfigReapplyWorker.AFTER_HOLD_NAME).get()

    private companion object {
        const val USER_SETUP_COMPLETE = "user_setup_complete"
    }
}
