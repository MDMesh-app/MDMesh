package com.mdmesh.core.config

import android.Manifest.permission.CAMERA
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_PROMPT
import android.content.ComponentName
import android.os.UserManager
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeGuardDevice
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskGuard
import com.mdmesh.core.kiosk.LoggedRecords
import com.mdmesh.core.kiosk.UserSetup
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.reportedRevision
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.kiosk.OverlayReads
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ProbeError
import com.mdmesh.policy.ResolvedToggles
import com.mdmesh.policy.factoryreset.FactoryResetPolicy
import com.mdmesh.policy.factoryreset.KioskHeldFactoryResetPolicy
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread

/** A configuration with kiosk off, on a device with an armed [KioskGuard]: what the exit puts back and reports. */
class ConfigApplierKioskExitTest {

    private class Device(io: CoroutineDispatcher) {
        val config = InMemoryConfigStateStore()
        val saved = InMemoryKioskStateStore()
        val d = FakeGuardDevice(apps = mutableMapOf("com.a" to listOf(CAMERA), "com.b" to listOf(CAMERA)))
        val records = LoggedRecords(d)
        val home = FakeHome()
        var locked = false
        /** Lock task ends with the exit call; false: only later, seen by the lock-task callback. */
        var endsAtOnce = true
        val controller = FakeController(KioskResult.Ok).apply { onExit = { if (endsAtOnce) locked = false } }
        /** Runs when an apply is past its policies and their releases, before its kiosk step. */
        var afterPolicies: () -> Unit = {}
        /** Runs each time the guard reads the configuration's Factory reset setting. */
        var onSetting: () -> Unit = {}
        val agent = Agent(this, io)

        fun lockTaskEnds() { locked = false }
    }

    /** One process of the agent on the device [on]. */
    private class Agent(on: Device, io: CoroutineDispatcher = Dispatchers.Unconfined) {
        private val config = on.config
        private val guard = KioskGuard(
            on.d, on.records, "com.mdmesh.agent",
            factoryResetSetting = {
                on.onSetting()
                (config.delivered ?: config.load())?.policies?.get(FACTORY_RESET)
            },
            overlays = OverlayReads.None,
        ) { on.locked }
        val kiosk = KioskApplier(
            on.controller, on.saved, on.home, ComponentName("com.mdmesh.agent", "b"), io = io, guard = guard,
        ) { on.locked }
        private val inner = object : FactoryResetPolicy {
            override val capabilityKey = FACTORY_RESET
            override fun isSupported() = true
            override fun setEnabled(enabled: Boolean): PolicyOutcome {
                on.d.setRestriction(UserManager.DISALLOW_FACTORY_RESET, !enabled)
                return PolicyOutcome.Applied
            }
        }
        var toggles = ResolvedToggles(mapOf(FACTORY_RESET to KioskHeldFactoryResetPolicy(inner, guard)))
        val applier = ConfigApplier(
            { toggles }, kiosk, {}, config, setPowerMode = {},
            userSetup = object : UserSetup {
                override fun kioskWaits() = false
                override fun endWait() = on.afterPolicies()
            },
        )
    }

    private fun kiosk(app: String) =
        KioskApplyPayload(mode = "single", pinPackage = "com.$app", allowedPackages = listOf("com.$app"))

    private fun doc(revision: String, factoryReset: Boolean? = null, kiosk: KioskApplyPayload? = null) =
        ConfigApplyPayload(
            revision = revision, kiosk = kiosk,
            policies = listOfNotNull(factoryReset?.let { FACTORY_RESET to it }).toMap(),
        )

    private suspend fun inConfiguredKiosk(
        factoryReset: Boolean? = null,
        io: CoroutineDispatcher = Dispatchers.Unconfined,
    ): Device {
        val device = Device(io)
        device.agent.applier.apply(doc("s1", factoryReset, kiosk("a")))
        device.locked = true
        return device
    }

    private fun Device.assertDisarmed(why: String) {
        assertEquals(why, PERMISSION_POLICY_PROMPT, d.policy)
        assertTrue(why, d.restrictions.isEmpty())
        assertTrue(why, d.uninstallBlocked.isEmpty())
        assertTrue("$why: the grants made in kiosk can be revoked", d.fixed.isEmpty())
        assertNull(why, records.record)
    }

    @Test fun `the configuration's kiosk-off document ends a custom kiosk and disarms the guard in full`() = runTest {
        for (atOnce in listOf(true, false)) {
            val device = inConfiguredKiosk()
            device.agent.kiosk.enter(kiosk("b"))
            device.d.requestUnderPolicy("com.b", CAMERA)
            device.endsAtOnce = atOnce
            assertEquals("applied", device.agent.applier.apply(doc("d1")).outcomes["kiosk"])
            assertNull(device.saved.load())
            if (!atOnce) {
                assertEquals("armed until lock task ends", PERMISSION_POLICY_AUTO_GRANT, device.d.policy)
                assertTrue(UserManager.DISALLOW_APPS_CONTROL in device.d.restrictions)
                assertTrue(UserManager.DISALLOW_FACTORY_RESET in device.d.restrictions)
                device.lockTaskEnds()
                device.agent.kiosk.reconcileGuard()
            }
            device.assertDisarmed("at once=$atOnce")
        }
    }

    @Test fun `a kiosk exit an agent of 0_5_1 left owed is retried, and disarms the guard`() = runTest {
        val device = Device(Dispatchers.Unconfined)
        device.agent.kiosk.enter(kiosk("a"))
        device.locked = true
        // 0.5.1's record: neither document had a kiosk any more, the exit failed.
        device.config.save(doc("s0"))
        device.config.delivered = doc("d1")
        device.config.unreleased = setOf("kiosk")
        device.controller.exitResult = KioskResult.Failed("lock task busy")
        device.controller.exitKeepsAllowlist = true
        device.endsAtOnce = false
        device.agent.applier.apply(doc("d1"))
        assertNotNull("failed again", device.saved.load())
        assertEquals(setOf("kiosk"), device.config.unreleased)
        device.controller.exitResult = KioskResult.Ok
        device.controller.exitKeepsAllowlist = false
        device.endsAtOnce = true
        device.agent.applier.apply(doc("d1"))
        assertNull(device.saved.load())
        assertTrue(device.config.unreleased.isEmpty())
        assertEquals("d1", device.config.reportedRevision())
        device.assertDisarmed("retried")
    }

    @Test fun `a factory reset setting the guard can't save never leaves the configuration's document unsaved`() =
        runTest {
            for (allow in listOf(true, false)) for (readable in listOf(true, false)) {
                val why = "allow=$allow readable=$readable"
                val device = inConfiguredKiosk(factoryReset = allow)
                if (readable) device.records.writable = false else device.records.unreadable = true
                val agent = if (readable) device.agent else Agent(device) // a process that never read the record
                val off = doc("d1", factoryReset = allow)
                agent.applier.apply(off)
                assertEquals(why, "d1", device.config.reportedRevision())
                device.records.writable = true
                device.records.unreadable = false
                agent.kiosk.reconcileGuard()
                val blocked = UserManager.DISALLOW_FACTORY_RESET in device.d.restrictions
                assertEquals("$why: the configuration's setting wasn't lost", !allow, blocked)
                // So a kiosk entered since by kiosk.enter isn't taken for the one that document ends.
                agent.kiosk.enter(kiosk("b"))
                device.locked = true
                agent.applier.reapplyPersisted()
                agent.applier.apply(off)
                assertEquals(why, kiosk("b"), device.saved.load())
            }
        }

    @Test fun `an Allow on the document that ends kiosk is reported applied`() = runTest {
        val device = inConfiguredKiosk(factoryReset = true)
        val r = device.agent.applier.apply(doc("d1", factoryReset = true))
        assertEquals(ConfigOutcome.APPLIED, r.outcomes["policies.$FACTORY_RESET"])
        device.assertDisarmed("ended")
    }

    @Test fun `an Allow on the document that ends kiosk stays deferred while lock task still runs`() = runTest {
        val device = inConfiguredKiosk(factoryReset = true)
        device.endsAtOnce = false
        val r = device.agent.applier.apply(doc("d1", factoryReset = true))
        assertTrue(r.outcomes["policies.$FACTORY_RESET"].orEmpty().startsWith("deferred"))
        assertTrue(UserManager.DISALLOW_FACTORY_RESET in device.d.restrictions)
    }

    @Test fun `a factory reset whose check threw stays failed on the document that ends kiosk`() = runTest {
        val device = inConfiguredKiosk(factoryReset = true)
        val error = ProbeError(IllegalStateException("binder died"), kept = null)
        device.agent.toggles = ResolvedToggles(emptyMap(), mapOf(FACTORY_RESET to error))
        val r = device.agent.applier.apply(doc("d1", factoryReset = true))
        assertEquals(ConfigOutcome.failed(error.reason), r.outcomes["policies.$FACTORY_RESET"])
        assertEquals("not saved", "s1", device.config.load()?.revision)
    }

    @Test fun `a Block the kiosk-off document stops managing is lifted with the kiosk`() = runTest {
        val device = inConfiguredKiosk(factoryReset = false)
        device.agent.applier.apply(doc("d1"))
        device.assertDisarmed("Block -> Not managed")
    }

    @Test fun `a Block dropped while kiosk stays is kept until kiosk ends`() = runTest {
        val device = inConfiguredKiosk(factoryReset = false)
        device.agent.applier.apply(doc("d1", kiosk = kiosk("a")))
        assertTrue("kiosk still holds the block", UserManager.DISALLOW_FACTORY_RESET in device.d.restrictions)
        device.agent.applier.apply(doc("d2"))
        device.assertDisarmed("kiosk ended")
    }

    @Test fun `a Block dropped after a forced kiosk exit is lifted`() = runTest {
        val device = inConfiguredKiosk(factoryReset = false)
        device.agent.kiosk.exit(force = true, expected = kiosk("a"))
        assertTrue("the configuration's Block stands", UserManager.DISALLOW_FACTORY_RESET in device.d.restrictions)
        device.agent.applier.apply(doc("d1"))
        assertTrue(device.d.restrictions.isEmpty())
    }

    @Test fun `a release in kiosk the guard can't save is retried, never applied`() = runTest {
        val device = inConfiguredKiosk(factoryReset = false)
        device.records.writable = false
        val r = device.agent.applier.apply(doc("d1", kiosk = kiosk("a")))
        assertTrue(ConfigOutcome.isFailed(r.outcomes["policies.$FACTORY_RESET"].orEmpty()))
        assertEquals(setOf("policies.$FACTORY_RESET"), device.config.unreleased)
        assertTrue(UserManager.DISALLOW_FACTORY_RESET in device.d.restrictions)
        device.records.writable = true
        device.agent.applier.apply(doc("d1", kiosk = kiosk("a")))
        assertTrue(device.config.unreleased.isEmpty())
        assertTrue("kiosk still holds the block", UserManager.DISALLOW_FACTORY_RESET in device.d.restrictions)
        device.agent.applier.apply(doc("d2"))
        device.assertDisarmed("kiosk ended")
    }

    @Test fun `a kiosk-off document cancelled while the guard is disarmed still hands HOME back`() = runTest {
        val device = inConfiguredKiosk(io = StandardTestDispatcher(testScheduler))
        device.home.log.clear()
        var job: Job? = null
        device.d.beforeChange = { if (it == "policy:$PERMISSION_POLICY_PROMPT") job!!.cancel() }
        job = launch { device.agent.applier.apply(doc("d1")) }
        job.join()
        assertTrue("cancelled", job.isCancelled)
        assertNull(device.saved.load())
        assertEquals(listOf("claim:false", "oem"), device.home.log)
        device.assertDisarmed("cancelled")
    }

    /**
     * A PIN exit with [write] on another thread, started once the disarm has read the guard record and before it puts
     * Factory reset back. The exit goes on once [write] is past its policies: an apply then waits for the kiosk lock
     * the exit holds, so the two never change the device at the same time.
     */
    private suspend fun Device.pinExitWhile(write: suspend () -> Unit) {
        val past = CountDownLatch(1)
        afterPolicies = { past.countDown() }
        var racer: Thread? = null
        d.beforeChange = {
            if (racer == null && it == "policy:$PERMISSION_POLICY_PROMPT") {
                racer = thread { runBlocking { write() }; past.countDown() }
                assertTrue("the write reached the guard", past.await(5, SECONDS))
            }
        }
        agent.kiosk.exit(force = true, expected = kiosk("a"))
        racer!!.join(5_000)
        d.beforeChange = {}
        afterPolicies = {}
    }

    @Test fun `a Block the configuration stops managing during a PIN exit is lifted`() = runTest {
        val device = inConfiguredKiosk(factoryReset = false)
        device.pinExitWhile { device.agent.applier.apply(doc("d1")) }
        device.assertDisarmed("Not managed during the exit")
        assertEquals("d1", device.config.reportedRevision())
        assertTrue(device.config.unreleased.isEmpty())
    }

    @Test fun `a Block dropped during a PIN exit by a document that keeps kiosk is lifted when kiosk ends`() = runTest {
        val device = inConfiguredKiosk(factoryReset = false)
        device.pinExitWhile { device.agent.applier.apply(doc("d1", kiosk = kiosk("a"))) }
        device.locked = true // the document entered kiosk again after the exit
        assertTrue("kiosk holds the block", UserManager.DISALLOW_FACTORY_RESET in device.d.restrictions)
        device.agent.applier.apply(doc("d2"))
        device.assertDisarmed("kiosk ended")
    }

    @Test fun `an Allow sent during a PIN exit, for a key no configuration manages, is applied`() = runTest {
        val device = Device(Dispatchers.Unconfined)
        device.agent.toggles[FACTORY_RESET]!!.setEnabled(false) // a policy.apply Block before kiosk
        device.agent.applier.apply(doc("s1", kiosk = kiosk("a")))
        device.locked = true
        var outcome: PolicyOutcome? = null
        device.pinExitWhile { outcome = device.agent.toggles[FACTORY_RESET]!!.setEnabled(true) }
        assertTrue("$outcome", outcome is PolicyOutcome.Deferred)
        device.assertDisarmed("Allow during the exit")
    }

    @Test fun `an Allow sent while the exit puts Factory reset back is applied after it`() = runTest {
        val device = Device(Dispatchers.Unconfined)
        device.agent.toggles[FACTORY_RESET]!!.setEnabled(false) // a policy.apply Block before kiosk
        device.agent.applier.apply(doc("s1", kiosk = kiosk("a")))
        device.locked = true
        val exit = Thread.currentThread()
        var disarming = false
        var racer: Thread? = null
        var outcome: PolicyOutcome? = null
        device.d.beforeChange = { if (it == "policy:$PERMISSION_POLICY_PROMPT") disarming = true }
        // In the exit's Factory reset step: the Allow starts, and the exit goes on once it waits for the record.
        device.onSetting = {
            if (disarming && racer == null && Thread.currentThread() === exit) {
                val r = thread { outcome = device.agent.toggles[FACTORY_RESET]!!.setEnabled(true) }
                racer = r
                val end = System.nanoTime() + SECONDS.toNanos(5)
                while (r.state != Thread.State.BLOCKED && r.isAlive && System.nanoTime() < end) Thread.yield()
                assertEquals("the Allow waits for the exit's step", Thread.State.BLOCKED, r.state)
            }
        }
        device.agent.kiosk.exit(force = true, expected = kiosk("a"))
        racer!!.join(5_000)
        device.d.beforeChange = {}
        device.onSetting = {}
        assertTrue("$outcome", outcome is PolicyOutcome.Applied)
        device.assertDisarmed("Allow during the Factory reset step")
    }

    @Test fun `an Allow applied after an exit left unfinished stays when the exit is finished`() = runTest {
        val device = Device(Dispatchers.Unconfined)
        device.agent.toggles[FACTORY_RESET]!!.setEnabled(false) // a policy.apply Block before kiosk
        device.agent.applier.apply(doc("s1", kiosk = kiosk("a")))
        device.locked = true
        device.d.ignorePolicy = true // a step fails after Factory reset is put back: the record is left for a later run
        device.agent.kiosk.exit(force = true, expected = kiosk("a"))
        assertTrue("left unfinished", device.records.record?.releasing == true)
        assertTrue("blocked, as before kiosk", UserManager.DISALLOW_FACTORY_RESET in device.d.restrictions)
        device.d.ignorePolicy = false
        val outcome = device.agent.toggles[FACTORY_RESET]!!.setEnabled(true)
        assertTrue("$outcome", outcome is PolicyOutcome.Applied)
        device.agent.kiosk.reconcileGuard() // the next lock-task change, apply or boot finishes the exit
        device.assertDisarmed("the Allow reported applied is still on the device")
    }

    private companion object {
        const val FACTORY_RESET = FactoryResetPolicy.CAPABILITY_KEY
    }
}
