package com.mdmesh.core.config

import android.Manifest.permission.CAMERA
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_PROMPT
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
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
import com.mdmesh.core.kiosk.FakeGuardDevice
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskGuard
import com.mdmesh.core.kiosk.LoggedRecords
import com.mdmesh.core.kiosk.SetupWait
import com.mdmesh.core.kiosk.UserSetup
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.configuredKiosk
import com.mdmesh.core.sync.ConfigReapplyWorker
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.kiosk.OverlayReads
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigApplyResult
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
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
    /** The kiosk guard's device: its log also records the allowlist's writes, so their order is seen. */
    private val d = FakeGuardDevice(apps = mutableMapOf("com.a" to listOf(CAMERA)))
    private val records = LoggedRecords(d)
    private val controller = FakeController(KioskResult.Ok).apply {
        beforeEnter = { d.log += "lock:$it" }
        onExit = { d.log += "exit" }
    }
    private val home = FakeHome()
    private var boot = 1L
    private var kernel: String? = null // the kernel's boot id; none reads as on Android 8.x: BOOT_COUNT then
    private var updated = 1L
    private var now = 0L
    private var locked = false
    /** Lock task reads left before a stop reads off (the system applies it a moment late); -1: no stop under way. */
    private var readsUntilOff = -1
    /** The applier's io: a test that waits for lock task to read off sets the test's, so it waits on virtual time. */
    private var io: CoroutineDispatcher = Dispatchers.Unconfined

    private val kioskDoc = ConfigApplyPayload(
        revision = "k1",
        policies = mapOf("wifi" to true),
        kiosk = KioskApplyPayload(mode = "single", pinPackage = "com.a"),
    )

    /** One process of the agent: a new one after a reboot or a kill, sharing the device's storage. */
    private fun setup(ctx: Context = context) =
        AndroidUserSetup(ctx, bootCount = { boot }, elapsed = { now }, bootId = { kernel }, updatedAt = { updated })

    /** The applier and its kiosk, wired as in AgentModule: an entry ends the wait, an exit forgets it. */
    private fun appliers(
        userSetup: AndroidUserSetup = setup(),
        desiredKioskOn: () -> Boolean = { true },
    ): Pair<ConfigApplier, KioskApplier> {
        val wifi = object : TogglePolicy {
            override val capabilityKey = "wifi"
            override fun isSupported() = true
            override fun setEnabled(enabled: Boolean) = PolicyOutcome.Applied
        }
        val kiosk = KioskApplier(controller, saved, home, ComponentName("a", "b"), onEntered = { userSetup.endWait() },
            onExited = { userSetup.kioskExited() }, desiredKioskOn = desiredKioskOn, userSetup = userSetup, io = io,
            guard = KioskGuard(d, records, "com.mdmesh.agent", overlays = OverlayReads.None) { locked }) { lockRead() }
        val toggles = fixedToggles("wifi" to wifi)
        return ConfigApplier(toggles, kiosk, {}, config, setPowerMode = {}, userSetup = userSetup) to kiosk
    }

    private fun applier() = appliers().first

    private fun lockRead(): Boolean {
        if (readsUntilOff >= 0 && readsUntilOff-- == 0) locked = false
        return locked
    }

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

    @Test fun `a kiosk waits for the wizard, reported applied, and the rest applies and is saved`() = runTest {
        val result = applier().apply(kioskDoc)

        assertHeld(result)
        assertEquals(ConfigOutcome.APPLIED, result.outcomes["policies.wifi"])
        assertEquals("saved, for the re-apply when setup finishes", "k1", config.load()?.revision)
    }

    @Test fun `a kiosk entered this run applies at once, and a wait left behind ends`() = runTest {
        val (a, kiosk) = appliers()
        a.apply(kioskDoc)
        kiosk.enter(KioskApplyPayload(mode = "single", pinPackage = "com.b"))
        locked = true

        assertEquals(ConfigOutcome.APPLIED, a.apply(kioskDoc).outcomes["kiosk"])
        assertEquals(listOf(listOf("com.b"), listOf("com.a")), controller.enters)
        assertFalse(waiting())
    }

    @Test fun `under the system's boot lock a kiosk not entered this run still waits, untouched`() = runTest {
        applier().apply(kioskDoc)
        val clock = clockKeys()
        locked = true // the kiosk HOME the system starts locked at boot, while the re-apply runs

        assertHeld(applier().apply(kioskDoc))
        assertTrue(home.log.isEmpty())
        assertEquals("the wait's clock isn't reset", clock, clockKeys())
    }

    @Test fun `with lock task off, a saved kiosk still waits, whatever the kiosk store says`() = runTest {
        saved.save(KioskApplyPayload(mode = "single", pinPackage = "com.b"))

        assertHeld(applier().apply(kioskDoc))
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
        locked = true
        kiosk.homeOnceLocked()
        assertEquals("HOME enabled again once locked", listOf("claim:false", "launcher", "claim:true"), home.log)
    }

    // #344 review: ConfigReapplyWorker's order once the wizard is done, "kiosk return" then "config re-apply". The
    // return's launcher locks at once (it is allowlisted), so the re-apply only stays in the kiosk.
    @Test fun `after the wizard, the worker's return then re-apply leave the kiosk locked with HOME on`() = runTest {
        saved.save(kioskDoc.kiosk!!)
        config.save(kioskDoc)
        controller.claimHome(ComponentName("a", "b")) // the older agent's claim, which survives the update
        val (a, kiosk) = appliers()
        assertFalse(kiosk.returnToKiosk())
        assertEquals("HOME released while the kiosk waits", listOf("claim:false"), home.log)
        assertTrue("and its allowlist cleared", controller.exited && controller.allowlist.isEmpty())
        controller.exited = false
        setupComplete(true)
        home.onLauncher = { locked = true }

        assertTrue("kiosk return", kiosk.returnToKiosk())
        assertEquals("config re-apply", ConfigOutcome.APPLIED, a.reapplyPersisted()?.outcomes?.get("kiosk"))

        assertTrue(locked)
        assertEquals("HOME on", "claim:true", home.log.last())
        assertTrue("and still claimed", controller.claims.isNotEmpty() && !controller.exited)
    }

    @Test fun `after Exit kiosk over the wizard, the next apply waits afresh`() = runTest {
        val (a, kiosk) = appliers()
        a.apply(kioskDoc)
        now = SetupWait.CAP_MS
        assertEquals("the cap: entered over the wizard", ConfigOutcome.APPLIED, a.apply(kioskDoc).outcomes["kiosk"])
        assertTrue("after a reboot too", kiosk.returnToKiosk())

        kiosk.exit()
        val enters = controller.enters.size

        assertHeld(a.apply(kioskDoc), enters)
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
            assertHeld(applier().apply(kioskDoc))
        }
        boot++; now = 0

        assertEquals(ConfigOutcome.APPLIED, applier().apply(kioskDoc).outcomes["kiosk"])
        assertEquals(listOf(listOf("com.a")), controller.enters)
    }

    @Test fun `neither setup signal readable reads as complete, and the kiosk enters`() = runTest {
        Settings.Global.putString(context.contentResolver, Settings.Global.DEVICE_PROVISIONED, null)
        Settings.Secure.putString(context.contentResolver, USER_SETUP_COMPLETE, null)

        assertEquals(ConfigOutcome.APPLIED, applier().apply(kioskDoc).outcomes["kiosk"])
    }

    @Test fun `device_provisioned stands in when user_setup_complete can't be read`() = runTest {
        Settings.Secure.putString(context.contentResolver, USER_SETUP_COMPLETE, null)
        Settings.Global.putInt(context.contentResolver, Settings.Global.DEVICE_PROVISIONED, 0)

        assertHeld(applier().apply(kioskDoc))
    }

    @Test fun `waitsNow reads the wait and writes nothing`() = runTest {
        assertFalse("no wait", setup().waitsNow())
        assertTrue("no clock either", clockKeys().isEmpty())

        applier().apply(kioskDoc)
        assertTrue(setup().waitsNow())
        Settings.Secure.putInt(context.contentResolver, USER_SETUP_COMPLETE, 1)
        assertFalse(setup().waitsNow())
    }

    @Test fun `the launcher's check arms the wait for an upgraded kiosk, even under the boot lock`() = runTest {
        io = UnconfinedTestDispatcher(testScheduler)
        saved.save(kioskDoc.kiosk!!) // entered over the wizard by an older agent: no wait, no mark
        config.save(kioskDoc)
        val kiosk = appliers().second
        locked = true

        assertTrue(kiosk.armSetupWait())
        assertTrue(waiting())
        assertEquals(listOf("claim:false"), home.log)
    }

    @Test fun `a kiosk entered during the wait passes the launcher's check, and the hold leaves its HOME`() = runTest {
        val (a, kiosk) = appliers()
        a.apply(kioskDoc)
        kiosk.enter(kioskDoc.kiosk!!)

        assertFalse(kiosk.armSetupWait())
        kiosk.holdForSetup()
        assertFalse(home.log.contains("claim:false"))
    }

    @Test fun `an entry of the kiosk the system locked at boot is one on purpose`() = runTest {
        saved.save(kioskDoc.kiosk!!)
        val kiosk = appliers().second
        locked = true

        assertEquals(KioskResult.Ok, kiosk.enter(kioskDoc.kiosk!!))

        assertTrue("stayed in: nothing entered again", controller.enters.isEmpty())
        assertFalse("the launcher keeps it", kiosk.armSetupWait())
    }

    @Test fun `at the cap the launcher's check passes, and marks the kiosk entered`() = runTest {
        saved.save(kioskDoc.kiosk!!)
        val kiosk = appliers().second
        assertTrue(kiosk.armSetupWait())
        now = SetupWait.CAP_MS

        assertFalse(kiosk.armSetupWait())
        assertTrue(setup().enteredThisRun())
    }

    @Test fun `the launcher's check waits again after an exit, a restart or an agent update`() = runTest {
        val (_, kiosk) = appliers()
        kiosk.enter(kioskDoc.kiosk!!)
        assertFalse(kiosk.armSetupWait())
        kiosk.exit()
        assertTrue("exit", kiosk.armSetupWait())

        kiosk.enter(kioskDoc.kiosk!!)
        boot++
        assertTrue("restart", appliers().second.armSetupWait())
        appliers().second.enter(kioskDoc.kiosk!!)
        updated++
        assertTrue("update", appliers().second.armSetupWait())
    }

    @Test fun `a kiosk entered before a reboot waits, though the system hasn't counted the boot yet`() = runTest {
        kernel = "boot-a"
        val (_, kiosk) = appliers()
        kiosk.enter(kioskDoc.kiosk!!)
        assertFalse(kiosk.armSetupWait())

        kernel = "boot-b" // HOME starts at boot before BOOT_COUNT may be bumped: the same count, a new boot
        assertTrue(appliers().second.armSetupWait())
    }

    @Test fun `a kiosk entered this run waits for nothing and writes nothing`() {
        val first = setup()
        first.entered()

        assertTrue("another process, same boot and install", setup().enteredThisRun())
        assertFalse(setup().kioskWaits())
        assertFalse(waiting())
        assertTrue(clockKeys().isEmpty())
        boot++
        assertFalse(setup().enteredThisRun())
        boot--; updated++
        assertFalse(setup().enteredThisRun())
    }

    @Test fun `without a boot count the mark is the process's only`() {
        boot = 0
        val first = setup()
        first.entered()

        assertTrue(first.enteredThisRun())
        assertFalse(setup().enteredThisRun())
        assertFalse(context.getSharedPreferences("user_setup", 0).contains("kiosk_entered"))
        first.kioskExited()
        assertFalse(first.enteredThisRun())
    }

    @Test fun `the launcher's hold releases HOME though the lock it stopped still reads on`() = runTest {
        io = UnconfinedTestDispatcher(testScheduler)
        saved.save(kioskDoc.kiosk!!)
        val kiosk = appliers().second
        locked = true

        kiosk.holdForSetup()
        assertTrue(home.log.isEmpty())
        assertTrue(kiosk.armSetupWait()) // its unlock, which doesn't read as off yet
        assertEquals(listOf("claim:false"), home.log)
    }

    @Test fun `a kiosk the launcher locks with none configured is entered, so the configuration's replaces it`() =
        runTest {
            saved.save(KioskApplyPayload(mode = "single", pinPackage = "com.b")) // a kiosk.enter before this boot
            val (a, kiosk) = appliers(desiredKioskOn = { config.configuredKiosk() != null })
            assertFalse("the launcher locks it", kiosk.armSetupWait())
            assertEquals("its allowlist set first", listOf(listOf("com.b")), controller.enters)
            locked = true

            assertEquals(ConfigOutcome.APPLIED, a.apply(kioskDoc).outcomes["kiosk"])
            val entered = listOf(listOf("com.b"), listOf("com.a"))
            assertEquals("the configuration's kiosk replaces it", entered, controller.enters)
        }

    @Test fun `under the boot lock of another kiosk, the configuration's still waits for the launcher's check`() =
        runTest {
            saved.save(KioskApplyPayload(mode = "single", pinPackage = "com.b"))
            config.save(kioskDoc)
            locked = true // the system's boot lock, before the launcher's check: it unlocks for setup

            assertHeld(applier().apply(kioskDoc))
        }

    @Test fun `an entry while the launcher leaves for setup comes after it, and locks again`() = runTest {
        saved.save(kioskDoc.kiosk!!)
        val kiosk = appliers().second
        locked = true // the system's boot lock
        lateinit var entry: Deferred<KioskResult>

        assertTrue(kiosk.armSetupWait(unlock = {
            // Enter kiosk, run inline until it blocks: on the test dispatcher it would yield before its lock check.
            entry = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { kiosk.enter(kioskDoc.kiosk!!) }
            locked = false
        }))
        assertEquals(KioskResult.Ok, entry.await())
        assertEquals("locked again", listOf(listOf("com.a")), controller.enters)
        assertTrue(setup().enteredThisRun())
    }

    /** A kiosk entered over the wizard, then a reboot: guard and allowlist still set, and setup isn't done. */
    private suspend fun enteredThenRebooted(): KioskApplier {
        appliers().second.enter(kioskDoc.kiosk!!)
        boot++
        assertTrue("armed from before", armed())
        return appliers().second
    }

    private fun armed() = d.policy == PERMISSION_POLICY_AUTO_GRANT && records.record != null

    /** Outside kiosk: nothing allowlisted, then the guard settled (Android asks again, the kiosk app removable). */
    private fun assertOutsideKiosk() {
        assertTrue("allowlist cleared", controller.allowlist.isEmpty())
        assertEquals(PERMISSION_POLICY_PROMPT, d.policy)
        assertNull("guard record gone", records.record)
        assertTrue(d.uninstallBlocked.isEmpty())
        assertTrue("cleared first", d.log.lastIndexOf("exit") < d.log.lastIndexOf("policy:$PERMISSION_POLICY_PROMPT"))
    }

    @Test fun `a kiosk held for the wizard is outside kiosk, HOME and the allowlist dropped, then the guard settled`() =
        runTest {
            assertFalse(enteredThenRebooted().returnToKiosk())
            assertEquals("claim:false", home.log.last())
            assertOutsideKiosk()
        }

    @Test fun `a launcher stop that still reads locked keeps the guard and allowlist until the lock-exit reconcile`() =
        runTest {
            io = UnconfinedTestDispatcher(testScheduler)
            val kiosk = enteredThenRebooted()
            locked = true // the system's boot lock; its stop doesn't read off yet

            val start = currentTime
            assertTrue(kiosk.armSetupWait())
            assertEquals("the wait gives up after 2 s", 2_000L, currentTime - start)
            assertTrue(armed())
            assertEquals(listOf("com.a", "com.mdmesh.agent"), controller.allowlist)
            locked = false
            kiosk.reconcileGuard() // lock task's exit callback
            assertOutsideKiosk()
        }

    @Test fun `the launcher's stop settles the guard itself once lock task reads off, with no exit callback`() =
        runTest {
            io = UnconfinedTestDispatcher(testScheduler)
            val kiosk = enteredThenRebooted()
            locked = true // the system's boot lock

            assertTrue(kiosk.armSetupWait(unlock = { readsUntilOff = 3 }))
            assertOutsideKiosk()
        }

    @Test fun `a launcher stopped during the wait still settles the guard, then its cancellation is thrown`() =
        runTest {
            io = UnconfinedTestDispatcher(testScheduler)
            val kiosk = enteredThenRebooted()
            locked = true // the system's boot lock
            var waits: Boolean? = null

            val launcher = launch { waits = kiosk.armSetupWait(unlock = { readsUntilOff = 3 }) }
            runCurrent()
            assertTrue("in the wait: lock task still reads on", locked && armed())
            launcher.cancel() // the launcher stops
            advanceUntilIdle()
            assertOutsideKiosk()
            assertNull("cancelled, not returned", waits)
        }

    @Test fun `a held kiosk whose guard record can't be read still has the device ask`() = runTest {
        val kiosk = enteredThenRebooted()
        records.unreadable = true // the disarm changes nothing: only the baseline moves the policy

        assertFalse(kiosk.returnToKiosk())
        assertEquals(PERMISSION_POLICY_PROMPT, d.policy)
    }

    @Test fun `at the cap the launcher's check arms, then sets the allowlist, and nothing disarms it`() = runTest {
        val kiosk = enteredThenRebooted()
        assertFalse(kiosk.returnToKiosk())
        now = SetupWait.CAP_MS
        d.log.clear()

        assertFalse(kiosk.armSetupWait())
        assertEquals(listOf("com.a", "com.mdmesh.agent"), controller.allowlist)
        assertTrue(d.log.indexOf("policy:$PERMISSION_POLICY_AUTO_GRANT") < d.log.indexOf("lock:[com.a]"))
        kiosk.reconcileGuard() // lock task still off
        assertFalse(kiosk.homeNet(usable = true, failClosed = true))
        assertTrue(armed())
    }

    @Test fun `a launcher check that can't set the allowlist doesn't mark the kiosk entered`() = runTest {
        saved.save(kioskDoc.kiosk!!)
        val kiosk = appliers().second
        assertTrue(kiosk.armSetupWait())
        now = SetupWait.CAP_MS
        controller.failFor = listOf("com.a")

        assertFalse(kiosk.armSetupWait())
        assertFalse(setup().enteredThisRun())
    }

    @Test fun `a mark that can't be written holds for the process`() {
        val s = setup(NoCommit(context))
        s.entered()

        assertTrue(s.enteredThisRun())
        assertFalse("not written", setup().enteredThisRun())
    }

    /** `user_setup` prefs that never commit, as on a full disk. */
    private class NoCommit(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val real = super.getSharedPreferences(name, mode)
            return object : SharedPreferences by real {
                override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by real.edit() {
                    override fun putString(key: String?, value: String?) = this
                    override fun commit() = false
                }
            }
        }
    }

    /** Held for the wizard: reported applied, nothing entered (beyond [enters] before), and the wait armed. */
    private fun assertHeld(r: ConfigApplyResult, enters: Int = 0) {
        assertEquals(ConfigOutcome.APPLIED, r.outcomes["kiosk"])
        assertEquals("not entered", enters, controller.enters.size)
        assertTrue(waiting())
    }

    private fun clockKeys() =
        context.getSharedPreferences("user_setup", 0).all.filterKeys { it.startsWith("wait_") }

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
