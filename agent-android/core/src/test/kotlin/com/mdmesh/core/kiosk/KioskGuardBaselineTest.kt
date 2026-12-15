package com.mdmesh.core.kiosk

import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_AUTO_DENY
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_PROMPT
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.kiosk.KioskResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Outside kiosk ([KioskGuard.settleBaseline]): the device asks, MDMesh's apps are granted. */
class KioskGuardBaselineTest : GuardTestBase() {
    /** [device], with com.kiosk installed by the agent (MDMesh's app) and com.other by someone else. */
    private fun managedDevice(policy: Int) = device(policy).apply { installers["com.kiosk"] = AGENT }

    private fun fixedState(d: FakeGuardDevice, pkg: String, perm: String) = d.fixed[KioskGuard.pair(pkg, perm)]

    @Test fun `an auto-granting device asks again outside kiosk, and only MDMesh's apps keep grants fixed`() {
        val d = managedDevice(PERMISSION_POLICY_AUTO_GRANT)
        d.requestUnderPolicy("com.other", camera)
        d.requestUnderPolicy(AGENT, fine)
        val rule = KioskGuard.pair("com.kiosk", fine)
        val managed = InMemoryConfigStateStore()
        assertEquals(KioskResult.Ok, guard(d, rules = setOf(rule), managed = managed).settleBaseline())
        assertEquals(PERMISSION_POLICY_PROMPT, d.policy)
        assertNull("revocable", fixedState(d, "com.other", camera))
        assertTrue("never revoked", KioskGuard.pair("com.other", camera) in d.granted)
        assertEquals(PERMISSION_GRANT_STATE_GRANTED, fixedState(d, "com.kiosk", camera))
        assertNull("never auto-granted", fixedState(d, "com.kiosk", bgLoc))
        assertFalse("the rule's", "grant:$rule:$PERMISSION_GRANT_STATE_GRANTED" in d.log)
        assertEquals("the agent's own", PERMISSION_GRANT_STATE_GRANTED, fixedState(d, AGENT, fine))
        assertEquals("all of MDMesh's apps, decided once", true, managed.grantAllManaged)
    }

    @Test fun `a grant fixed while the policy goes back to asking is released too`() {
        val d = managedDevice(PERMISSION_POLICY_AUTO_GRANT)
        d.beforeChange = { if (it == "policy:$PERMISSION_POLICY_PROMPT") d.requestUnderPolicy("com.other", camera) }
        guard(d).settleBaseline()
        assertNull(fixedState(d, "com.other", camera))
    }

    @Test fun `a policy that can't go back to asking is reported, and the grants are released anyway`() {
        val d = managedDevice(PERMISSION_POLICY_AUTO_GRANT)
        d.requestUnderPolicy("com.other", camera)
        d.ignorePolicy = true
        assertTrue(guard(d).settleBaseline() is KioskResult.Failed)
        assertNull(fixedState(d, "com.other", camera))
    }

    @Test fun `a kiosk record left behind still has its grants released, the device already asking`() {
        for (leftover in listOf("disarm not finished", "record unreadable")) {
            val d = device(PERMISSION_POLICY_AUTO_GRANT) // no snapshot
            val records = LoggedRecords(d)
            guard(d, records).arm(setOf("com.kiosk"))
            d.requestUnderPolicy("com.other", camera)
            if (leftover == "record unreadable") {
                records.unreadable = true
                d.policy = PERMISSION_POLICY_PROMPT
            } else {
                d.stuckBlocked += "com.kiosk"
                assertTrue(guard(d, records).disarm() is KioskResult.Failed)
            }
            assertEquals(leftover, PERMISSION_POLICY_PROMPT, d.policy)
            guard(d, records).settleBaseline() // the next process: no disarm ran in it
            assertNull(leftover, fixedState(d, "com.other", camera))
        }
    }

    @Test fun `what kiosk fixed is released before the disarm forgets the kiosk, so a death after it leaves none`() {
        val d = device(PERMISSION_POLICY_AUTO_GRANT)
        val records = LoggedRecords(d)
        guard(d, records).arm(setOf("com.kiosk"))
        d.requestUnderPolicy("com.other", camera)
        assertEquals(KioskResult.Ok, guard(d, records).disarm())
        guard(d, records).settleBaseline() // the next process: no disarm ran in it
        assertNull(fixedState(d, "com.other", camera))
    }

    /** A device that asked, com.kiosk installed by the agent: its kiosk-time grants end as the baseline holds them. */
    private fun kioskExit(
        managed: ConfigStateStore = InMemoryConfigStateStore().apply { addInstalledByAgent("com.kiosk") },
        prepare: (FakeGuardDevice) -> Unit = {},
    ): FakeGuardDevice {
        val d = managedDevice(PERMISSION_POLICY_PROMPT)
        prepare(d)
        val g = guard(d, managed = managed)
        g.arm(setOf("com.kiosk"))
        d.requestUnderPolicy("com.kiosk", bgLoc)
        d.requestUnderPolicy("com.kiosk", fine)
        assertEquals(PERMISSION_GRANT_STATE_GRANTED, fixedState(d, "com.kiosk", bgLoc))
        assertEquals(KioskResult.Ok, g.disarm())
        return d.also { g.settleBaseline() }
    }

    @Test fun `MDMesh's kiosk app keeps after kiosk only the grants the baseline holds`() {
        val d = kioskExit()
        assertNull("never held by the baseline: revocable", fixedState(d, "com.kiosk", bgLoc))
        assertTrue("never revoked", KioskGuard.pair("com.kiosk", bgLoc) in d.granted)
        assertEquals(PERMISSION_GRANT_STATE_GRANTED, fixedState(d, "com.kiosk", fine))
    }

    /** A Deny rule removed while in kiosk, whose release failed: the baseline only grants pairs it finds free. */
    @Test fun `a pair of MDMesh's app left fixed denied is released after kiosk, not kept`() {
        val d = kioskExit(prepare = { it.fixed[KioskGuard.pair("com.kiosk", camera)] = PERMISSION_GRANT_STATE_DENIED })
        assertTrue(d.log.contains("grant:${KioskGuard.pair("com.kiosk", camera)}:$PERMISSION_GRANT_STATE_DEFAULT"))
        assertEquals("then granted by the baseline", PERMISSION_GRANT_STATE_GRANTED, fixedState(d, "com.kiosk", camera))
    }

    @Test fun `only MDMesh's apps the agent installed keep grants after kiosk, where the baseline grants only those`() {
        val d = kioskExit(InMemoryConfigStateStore().apply { saveGrantAllManaged(false) }) // com.kiosk: not installed
        assertNull(fixedState(d, "com.kiosk", fine))
        assertTrue("never revoked", KioskGuard.pair("com.kiosk", fine) in d.granted)
    }

    @Test fun `no grant is kept after kiosk while the baseline's apps aren't decided`() {
        val store = InMemoryConfigStateStore().apply { addInstalledByAgent("com.kiosk") }
        val undecided = object : ConfigStateStore by store {
            override fun saveGrantAllManaged(all: Boolean) = false // so never decided
        }
        val d = kioskExit(undecided)
        assertNull(undecided.grantAllManaged)
        assertNull(fixedState(d, "com.kiosk", fine))
        assertTrue("never revoked", KioskGuard.pair("com.kiosk", fine) in d.granted)
    }

    @Test fun `a disarm without its record releases MDMesh's grants the baseline doesn't hold`() {
        val d = managedDevice(PERMISSION_POLICY_PROMPT)
        d.fixed[KioskGuard.pair("com.kiosk", bgLoc)] = PERMISSION_GRANT_STATE_GRANTED
        d.fixed[KioskGuard.pair("com.kiosk", fine)] = PERMISSION_GRANT_STATE_GRANTED
        val managed = InMemoryConfigStateStore().apply { addInstalledByAgent("com.kiosk") }
        assertEquals(KioskResult.Ok, guard(d, managed = managed).disarm())
        assertNull(fixedState(d, "com.kiosk", bgLoc))
        assertEquals(PERMISSION_GRANT_STATE_GRANTED, fixedState(d, "com.kiosk", fine))
    }

    @Test fun `an app MDMesh didn't install is never granted, even where all of MDMesh's apps are`() {
        val d = managedDevice(PERMISSION_POLICY_PROMPT).apply { installers["com.other"] = "com.android.vending" }
        guard(d, managed = InMemoryConfigStateStore().apply { saveGrantAllManaged(true) }).settleBaseline()
        assertEquals(PERMISSION_GRANT_STATE_GRANTED, fixedState(d, "com.kiosk", camera))
        assertNull(fixedState(d, "com.other", camera))
        assertFalse(KioskGuard.pair("com.other", camera) in d.granted)
    }

    @Test fun `a device that asks and has nothing to grant is left untouched`() {
        val d = device()
        val g = guard(d)
        g.settleBaseline()
        g.settleBaseline()
        assertTrue(d.log.isEmpty())
    }

    @Test fun `a device that denies keeps denying`() {
        val d = managedDevice(PERMISSION_POLICY_AUTO_DENY)
        guard(d).settleBaseline()
        assertEquals(PERMISSION_POLICY_AUTO_DENY, d.policy)
    }

    @Test fun `where the admin can't grant sensors, MDMesh's apps are not given them`() {
        val d = managedDevice(PERMISSION_POLICY_AUTO_GRANT)
        d.sensorsGrantable = false
        guard(d).settleBaseline()
        assertTrue(d.log.none { it.startsWith("grant:com.kiosk") })
    }

    @Test fun `a grant Android refuses is left to Android, and not tried again`() {
        val d = managedDevice(PERMISSION_POLICY_AUTO_GRANT)
        val refused = KioskGuard.pair("com.kiosk", camera)
        d.refuseGrant += refused
        val g = guard(d)
        g.settleBaseline()
        assertNull("never left fixed denied", d.fixed[refused])
        assertEquals(PERMISSION_GRANT_STATE_GRANTED, fixedState(d, "com.kiosk", fine))
        g.settleBaseline()
        assertEquals(1, d.log.count { it == "grant:$refused:$PERMISSION_GRANT_STATE_GRANTED" })
    }

    @Test fun `an app that fails mid-grant leaves MDMesh's other apps granted`() {
        val d = managedDevice(PERMISSION_POLICY_AUTO_GRANT)
        d.apps["com.gone"] = listOf(camera)
        d.installers["com.gone"] = AGENT
        d.beforeChange = { if (it.startsWith("grant:com.gone")) error("uninstalled") }
        assertEquals(KioskResult.Ok, guard(d).settleBaseline())
        assertEquals(PERMISSION_GRANT_STATE_GRANTED, fixedState(d, "com.kiosk", camera))
    }

    @Test fun `a device that asked grants only the apps MDMesh installs from now on, a new one all of them`() {
        for (enrolledNow in listOf(false, true)) {
            val d = managedDevice(PERMISSION_POLICY_PROMPT)
            d.apps["com.new"] = listOf(camera)
            d.installers["com.new"] = AGENT
            val managed = InMemoryConfigStateStore()
            if (enrolledNow) managed.saveGrantAllManaged(true)
            managed.addInstalledByAgent("com.new")
            guard(d, managed = managed).settleBaseline()
            assertEquals(PERMISSION_GRANT_STATE_GRANTED, fixedState(d, "com.new", camera))
            assertEquals("$enrolledNow", if (enrolledNow) PERMISSION_GRANT_STATE_GRANTED else null,
                fixedState(d, "com.kiosk", camera))
            assertEquals(enrolledNow, managed.grantAllManaged)
        }
    }

    @Test fun `a device in kiosk at the update is decided by its policy before the kiosk, not by the kiosk's`() {
        for (asked in listOf(true, false)) {
            val d = managedDevice(if (asked) PERMISSION_POLICY_PROMPT else PERMISSION_POLICY_AUTO_GRANT)
            val records = LoggedRecords(d)
            guard(d, records).arm(setOf("com.kiosk")) // by the agent before the update
            val managed = InMemoryConfigStateStore()
            val g = guard(d, records, managed = managed)
            g.disarm()
            g.settleBaseline()
            assertEquals("$asked", !asked, managed.grantAllManaged)
            val granted = if (asked) null else PERMISSION_GRANT_STATE_GRANTED
            assertEquals("$asked", granted, fixedState(d, "com.kiosk", camera))
        }
    }

    @Test fun `a choice that can't be saved grants nothing this time`() {
        val d = managedDevice(PERMISSION_POLICY_AUTO_GRANT)
        val unsaved = object : ConfigStateStore by InMemoryConfigStateStore() {
            override fun saveGrantAllManaged(all: Boolean) = false
        }
        guard(d, managed = unsaved).settleBaseline()
        assertNull(fixedState(d, "com.kiosk", camera))
        assertEquals("it still asks", PERMISSION_POLICY_PROMPT, d.policy)
    }
}
