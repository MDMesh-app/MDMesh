package com.mdmesh.core.config

import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_PROMPT
import android.content.ComponentName
import com.mdmesh.core.kiosk.FakeController
import com.mdmesh.core.kiosk.FakeGuardDevice
import com.mdmesh.core.kiosk.FakeHome
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskGuard
import com.mdmesh.core.kiosk.LoggedRecords
import com.mdmesh.core.kiosk.UserSetup
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.KioskController
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigAppPermissions
import com.mdmesh.proto.ConfigConnectivity
import com.mdmesh.proto.ConfigLocation
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.kiosk.OverlayReads
import com.mdmesh.policy.AppPermissionOutcome
import com.mdmesh.policy.AppRuntimePermissions
import com.mdmesh.policy.PermissionGrantLock
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.factoryreset.FactoryResetPolicy
import com.mdmesh.policy.factoryreset.KioskHeldFactoryResetPolicy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every `config.apply` settles the kiosk guard, so one a past exit couldn't finish is finished, or reported. */
class ConfigApplierKioskGuardTest {
    private val d = FakeGuardDevice(apps = mutableMapOf("com.a" to emptyList()))
    private val records = LoggedRecords(d)
    private val guard = KioskGuard(d, records, "com.mdmesh.agent", overlays = OverlayReads.None) { false }
    private val store = InMemoryConfigStateStore()
    private val kiosk = KioskApplier(
        FakeController(KioskResult.Ok), InMemoryKioskStateStore(), FakeHome(),
        ComponentName("com.mdmesh.agent", "b"), guard = guard,
    ) { false }
    private val applier = ConfigApplier(fixedToggles(), kiosk, {}, store, setPowerMode = {})

    @Test fun `a guard left armed outside kiosk is disarmed by the next apply`() = runTest {
        guard.arm(setOf("com.a"))
        val r = applier.apply(ConfigApplyPayload(revision = "r1"))
        assertTrue(ConfigApplier.succeeded(r))
        assertFalse(guard.held())
        assertEquals(PERMISSION_POLICY_PROMPT, d.policy)
    }

    @Test fun `a document whose kiosk waits for the setup wizard settles the guard as one with no kiosk`() = runTest {
        guard.arm(setOf("com.a"))
        val waiting = object : UserSetup { override fun kioskWaits() = true; override fun endWait() = Unit }
        val a = ConfigApplier(fixedToggles(), kiosk, {}, store, setPowerMode = {}, userSetup = waiting)
        val doc = ConfigApplyPayload(revision = "r1", kiosk = KioskApplyPayload(mode = "single", pinPackage = "com.a"))
        val r = a.apply(doc)
        assertEquals("held: applied, not entered", ConfigOutcome.APPLIED, r.outcomes["kiosk"])
        assertFalse("the guard from before is settled, not left on an old result", guard.held())
    }

    @Test fun `a guard that can't be put back is reported on its own key, deferred, and the document is saved`() =
        runTest {
            guard.arm(setOf("com.a"))
            records.writable = false
            val r = applier.apply(ConfigApplyPayload(revision = "r1"))
            assertNull(r.outcomes["kiosk"])
            assertTrue(r.outcomes[ConfigApplier.KIOSK_GUARD].orEmpty().startsWith("deferred"))
            assertEquals("r1", store.load()?.revision)
            assertTrue(store.unreleased.isEmpty())
        }

    @Test fun `a guard failure never makes a later apply exit a kiosk entered by kiosk dot enter`() = runTest {
        val d = FakeGuardDevice(apps = mutableMapOf("com.a" to emptyList())).apply { ignorePolicy = true }
        val kstore = InMemoryKioskStateStore()
        val c = FakeController(KioskResult.Ok)
        var locked = false
        val adHoc = KioskApplier(
            c, kstore, FakeHome(), ComponentName("com.mdmesh.agent", "b"),
            guard = KioskGuard(d, LoggedRecords(d), "com.mdmesh.agent", overlays = OverlayReads.None) { locked },
        ) { locked }
        val config = InMemoryConfigStateStore()
        val a = ConfigApplier(fixedToggles(), adHoc, {}, config, setPowerMode = {})
        val kioskPayload = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a"))
        adHoc.enter(kioskPayload) // a kiosk.enter command: no configuration has a kiosk
        locked = true
        a.apply(ConfigApplyPayload(revision = "r1"))
        a.apply(ConfigApplyPayload(revision = "r2"))
        assertFalse("never exited", c.exited)
        assertNotNull(kstore.load())
    }

    @Test fun `the configuration's rule writes hold the lock the kiosk guard takes`() = runTest {
        val lock = PermissionGrantLock()
        val held = mutableListOf<Boolean>()
        val permissions = object : AppRuntimePermissions {
            override fun set(packageName: String, permission: String, state: String): AppPermissionOutcome {
                held += lock.isHeldByCurrentThread()
                return AppPermissionOutcome.Applied
            }
        }
        val a = ConfigApplier(fixedToggles(), kiosk, {}, store, setPowerMode = {}, appPermissions = permissions,
            grantLock = lock)
        a.apply(ConfigApplyPayload(revision = "p1", appPermissions = listOf(
            ConfigAppPermissions("com.a", mapOf("android.permission.CAMERA" to "deny")),
        )))
        a.apply(ConfigApplyPayload(revision = "p2", appPermissions = emptyList())) // released
        assertEquals(listOf(true, true), held)
    }

    @Test fun `a Deny rule removed from MDMesh's app gives it the permission in the same apply`() = runTest {
        val camera = "android.permission.CAMERA"
        val d = FakeGuardDevice(apps = mutableMapOf("com.a" to listOf(camera))).apply {
            installers["com.a"] = "com.mdmesh.agent"
        }
        store.saveGrantAllManaged(true)
        val rules = {
            ((store.delivered ?: store.load())?.appPermissions.orEmpty() + store.activeAppPermissions)
                .flatMap { e -> e.permissions.keys.map { KioskGuard.pair(e.packageName, it) } }.toSet()
        }
        val guard = KioskGuard(
            d, LoggedRecords(d), "com.mdmesh.agent", permissionRules = rules, managed = store,
            overlays = OverlayReads.None,
        ) {
            false
        }
        val kiosk = KioskApplier(
            FakeController(KioskResult.Ok), InMemoryKioskStateStore(), FakeHome(),
            ComponentName("com.mdmesh.agent", "b"), guard = guard,
        ) { false }
        val states = mapOf(
            AppRuntimePermissions.DENY to PERMISSION_GRANT_STATE_DENIED,
            AppRuntimePermissions.DEFAULT to PERMISSION_GRANT_STATE_DEFAULT,
        )
        val permissions = object : AppRuntimePermissions {
            override fun set(packageName: String, permission: String, state: String): AppPermissionOutcome {
                d.setGrantState(packageName, permission, states.getValue(state))
                return AppPermissionOutcome.Applied
            }
        }
        val a = ConfigApplier(fixedToggles(), kiosk, {}, store, setPowerMode = {}, appPermissions = permissions)
        a.apply(ConfigApplyPayload(revision = "p1", appPermissions = listOf(
            ConfigAppPermissions("com.a", mapOf(camera to AppRuntimePermissions.DENY)),
        )))
        assertEquals(PERMISSION_GRANT_STATE_DENIED, d.fixed[KioskGuard.pair("com.a", camera)])
        a.apply(ConfigApplyPayload(revision = "p2", appPermissions = emptyList()))
        assertEquals(PERMISSION_GRANT_STATE_GRANTED, d.fixed[KioskGuard.pair("com.a", camera)])
    }

    /**
     * MDMesh's apps com.a (camera, microphone) and com.b (camera), a guard that knows the configuration's rules, and
     * how many times an apply runs the guard, counted in allowlist reads.
     */
    private class ReleaseRig {
        private class Counting(private val inner: KioskController) : KioskController by inner {
            var reads = 0
            override fun allowedPackages(): List<String>? = inner.allowedPackages().also { reads++ }
        }

        val d = FakeGuardDevice(apps = mutableMapOf("com.a" to listOf(CAMERA, MIC), "com.b" to listOf(CAMERA)))
            .apply { installers += listOf("com.a" to AGENT, "com.b" to AGENT) }
        val store = InMemoryConfigStateStore().apply { saveGrantAllManaged(true) }
        private val controller = Counting(FakeController(KioskResult.Ok))
        var failRelease = false
        private val rules = {
            ((store.delivered ?: store.load())?.appPermissions.orEmpty() + store.activeAppPermissions)
                .flatMap { e -> e.permissions.keys.map { KioskGuard.pair(e.packageName, it) } }.toSet()
        }
        private val guard = KioskGuard(
            d, LoggedRecords(d), AGENT, permissionRules = rules, managed = store, overlays = OverlayReads.None,
        ) { false }
        private val kiosk = KioskApplier(
            controller, InMemoryKioskStateStore(), FakeHome(), ComponentName(AGENT, "b"), guard = guard,
        ) { false }
        private val states = mapOf(
            AppRuntimePermissions.GRANT to PERMISSION_GRANT_STATE_GRANTED,
            AppRuntimePermissions.DENY to PERMISSION_GRANT_STATE_DENIED,
            AppRuntimePermissions.DEFAULT to PERMISSION_GRANT_STATE_DEFAULT,
        )
        private val permissions = object : AppRuntimePermissions {
            override fun set(packageName: String, permission: String, state: String): AppPermissionOutcome {
                d.setGrantState(packageName, permission, states.getValue(state))
                return AppPermissionOutcome.Applied
            }
            override fun release(packageName: String, permission: String): AppPermissionOutcome =
                if (failRelease) AppPermissionOutcome.Failed("refused") else super.release(packageName, permission)
        }
        val applier = ConfigApplier(fixedToggles(), kiosk, {}, store, setPowerMode = {}, appPermissions = permissions)

        private var perRun = 0

        /** How many times [doc]'s apply ran the guard: its reads over those of one run on a fresh rig. */
        suspend fun guardRuns(doc: ConfigApplyPayload): Int {
            if (perRun == 0) perRun = ReleaseRig().run { kiosk.reconcileGuard(); controller.reads }
            val before = controller.reads
            applier.apply(doc)
            return (controller.reads - before) / perRun
        }

        fun state(pkg: String, permission: String) = d.fixed[KioskGuard.pair(pkg, permission)]
    }

    private fun doc(rev: String, rules: List<ConfigAppPermissions>?, location: String? = null,
        connectivity: String? = null) = ConfigApplyPayload(
        revision = rev, appPermissions = rules,
        location = location?.let(::ConfigLocation), connectivity = connectivity?.let(::ConfigConnectivity),
    )

    private val deny3 = listOf(
        ConfigAppPermissions("com.a", mapOf(CAMERA to AppRuntimePermissions.DENY, MIC to AppRuntimePermissions.DENY)),
        ConfigAppPermissions("com.b", mapOf(CAMERA to AppRuntimePermissions.DENY)),
    )

    @Test fun `several rules released in one apply run the guard once more, and MDMesh's apps get them all`() =
        runTest {
            val rig = ReleaseRig()
            rig.guardRuns(doc("p1", deny3))
            val kept = listOf(ConfigAppPermissions("com.b", mapOf(CAMERA to AppRuntimePermissions.DENY)))
            assertEquals("two rules released, one extra run", 2, rig.guardRuns(doc("p2", kept)))
            assertEquals(PERMISSION_GRANT_STATE_GRANTED, rig.state("com.a", CAMERA))
            assertEquals(PERMISSION_GRANT_STATE_GRANTED, rig.state("com.a", MIC))
            assertEquals("still ruled", PERMISSION_GRANT_STATE_DENIED, rig.state("com.b", CAMERA))
        }

    @Test fun `a release that fails runs the guard again, and so does each retry until it works`() = runTest {
        val rig = ReleaseRig()
        rig.guardRuns(doc("p1", deny3.take(1)))
        rig.failRelease = true
        assertEquals("tried: the guard runs", 2, rig.guardRuns(doc("p2", emptyList())))
        assertEquals("not released, not granted", PERMISSION_GRANT_STATE_DENIED, rig.state("com.a", CAMERA))
        assertEquals("the retry", 2, rig.guardRuns(doc("p3", emptyList())))
        rig.failRelease = false
        assertEquals("the retry that works", 2, rig.guardRuns(doc("p4", emptyList())))
        assertEquals(PERMISSION_GRANT_STATE_GRANTED, rig.state("com.a", CAMERA))
        assertEquals("nothing left to release", 1, rig.guardRuns(doc("p5", emptyList())))
    }

    @Test fun `a release while location and connectivity change runs the guard once more`() = runTest {
        val rig = ReleaseRig()
        rig.guardRuns(doc("p1", deny3, location = "passive", connectivity = "adaptive"))
        assertEquals(2, rig.guardRuns(doc("p2", emptyList(), location = "high", connectivity = "saver")))
        assertEquals(PERMISSION_GRANT_STATE_GRANTED, rig.state("com.b", CAMERA))
    }

    @Test fun `an apply that releases no app permission rule runs the guard only once`() = runTest {
        val granted = listOf(
            ConfigAppPermissions("com.a", deny3[0].permissions + (CAMERA to AppRuntimePermissions.GRANT)),
            ConfigAppPermissions("com.b", mapOf(CAMERA to AppRuntimePermissions.DENY)),
        )
        val quiet = mapOf(
            "the same rules again" to (doc("p1", deny3) to doc("p2", deny3)),
            "a state change on the same key" to (doc("p1", deny3) to doc("p2", granted)),
            "a rule added" to (doc("p1", deny3.take(1)) to doc("p2", deny3)),
            "location and connectivity dropped" to
                (doc("p1", deny3, location = "passive", connectivity = "adaptive") to doc("p2", deny3)),
            "the app permissions section omitted" to (doc("p1", deny3) to doc("p2", null)),
        )
        quiet.forEach { (case, docs) ->
            val rig = ReleaseRig()
            rig.guardRuns(docs.first)
            assertEquals(case, 1, rig.guardRuns(docs.second))
        }
    }

    @Test fun `an Allow on the document that enters kiosk is reported deferred, not applied`() = runTest {
        val cleared = mutableListOf<Boolean>()
        val inner = object : FactoryResetPolicy {
            override val capabilityKey = FactoryResetPolicy.CAPABILITY_KEY
            override fun isSupported() = true
            override fun setEnabled(enabled: Boolean): PolicyOutcome {
                cleared += enabled
                return PolicyOutcome.Applied
            }
        }
        val toggles = fixedToggles(FactoryResetPolicy.CAPABILITY_KEY to KioskHeldFactoryResetPolicy(inner, guard))
        val a = ConfigApplier(toggles, kiosk, {}, store, setPowerMode = {})
        val r = a.apply(ConfigApplyPayload(
            revision = "k1", policies = mapOf(FactoryResetPolicy.CAPABILITY_KEY to true),
            kiosk = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a")),
        ))
        assertTrue(r.outcomes["policies.factoryReset"].orEmpty().startsWith("deferred"))
        assertTrue("the block stands", android.os.UserManager.DISALLOW_FACTORY_RESET in d.restrictions)
    }

    @Test fun `a guard failure on a document with a kiosk is deferred on its own key, the kiosk applied`() = runTest {
        d.ignorePolicy = true
        val r = applier.apply(ConfigApplyPayload(
            revision = "k2",
            kiosk = KioskApplyPayload(mode = "single", pinPackage = "com.a", allowedPackages = listOf("com.a")),
        ))
        assertEquals("applied", r.outcomes["kiosk"])
        assertTrue(r.outcomes[ConfigApplier.KIOSK_GUARD].orEmpty().startsWith("deferred"))
        assertEquals("saved, not re-sent", "k2", store.load()?.revision)
    }

    private companion object {
        const val AGENT = "com.mdmesh.agent"
        const val CAMERA = "android.permission.CAMERA"
        const val MIC = "android.permission.RECORD_AUDIO"
    }
}
