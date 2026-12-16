package com.mdmesh.core.config

import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.AppPermissionOutcome
import com.mdmesh.policy.AppRuntimePermissions
import com.mdmesh.policy.PermissionGrantLock
import com.mdmesh.policy.UnsupportedAppAccess
import com.mdmesh.proto.ConfigAppAccess
import com.mdmesh.proto.ConfigAppPermissions
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigConnectivity
import com.mdmesh.proto.ConfigLocation
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.DeviceAction
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What every configuration section does the same way: set, release, report and record. */
class ConfigSectionContractTest {

    /**
     * Applies every rule, fails the pairs in [failing] and throws [throwing] for the pairs in [throwsFor]; records each
     * call as `package/permission=state`.
     */
    private class Permissions(val failing: MutableSet<String> = mutableSetOf()) : AppRuntimePermissions {
        val calls = mutableListOf<String>()
        val throwsFor = mutableSetOf<String>()
        var throwing: Exception = IllegalStateException("dpm died")
        override fun set(packageName: String, permission: String, state: String): AppPermissionOutcome {
            calls += "$packageName/$permission=$state"
            if ("$packageName/$permission" in throwsFor) throw throwing
            return if ("$packageName/$permission" in failing) AppPermissionOutcome.Failed("boom")
            else AppPermissionOutcome.Applied
        }
    }

    private val camera = "android.permission.CAMERA"
    private val mic = "android.permission.RECORD_AUDIO"
    private val sms = "android.permission.READ_SMS"

    private fun rules(vararg permissions: String, app: String = "org.example") =
        listOf(ConfigAppPermissions(app, permissions.associateWith { AppRuntimePermissions.GRANT }))

    private fun key(permission: String, app: String = "org.example") = "appPermissions.$app.$permission"

    private val store = InMemoryConfigStateStore()
    private val permissions = Permissions()
    private val locations = mutableListOf<String>()
    private val applier = ConfigApplier(fixedToggles(), noKiosk(), { locations += it }, store,
        appPermissions = permissions)

    @Test fun `a location mode that throws without a message fails as location mode`() = runTest {
        val r = ConfigApplier(fixedToggles(), noKiosk(), { throw IllegalStateException() }, InMemoryConfigStateStore(),
            setPowerMode = {}).apply(ConfigApplyPayload(revision = "r1", location = ConfigLocation("active")))
        assertEquals(ConfigOutcome.failed("location mode"), r.outcomes["location"])
    }

    @Test fun `a connectivity mode that throws without a message fails as connectivity mode`() = runTest {
        val r = ConfigApplier(fixedToggles(), noKiosk(), {}, InMemoryConfigStateStore(),
            setPowerMode = { throw IllegalStateException() })
            .apply(ConfigApplyPayload(revision = "r1", connectivity = ConfigConnectivity(DeviceAction.POWER_ADAPTIVE)))
        assertEquals(ConfigOutcome.failed("connectivity mode"), r.outcomes["connectivity"])
    }

    @Test fun `a location mode this agent doesn't know is passed on and reported applied`() = runTest {
        val set = mutableListOf<String>()
        val r = ConfigApplier(fixedToggles(), noKiosk(), { set += it }, InMemoryConfigStateStore(), setPowerMode = {})
            .apply(ConfigApplyPayload(revision = "r1", location = ConfigLocation("from-a-newer-server")))
        assertEquals(ConfigOutcome.APPLIED, r.outcomes["location"])
        assertEquals(listOf("from-a-newer-server"), set)
    }

    @Test fun `the app permission record after a partial failure`() = runTest {
        applier.apply(ConfigApplyPayload(revision = "p1", appPermissions = rules(camera, mic, sms)))
        assertEquals(rules(camera, mic, sms), store.activeAppPermissions)

        permissions.failing += "org.example/$mic"
        applier.apply(ConfigApplyPayload(revision = "p2", appPermissions = rules(camera)))
        // Desired plus failed releases: sms, released just now, leaves it; mic, whose release failed, stays.
        assertEquals(rules(camera, mic), store.activeAppPermissions)

        permissions.failing += "org.example/$sms" // a desired rule that fails is recorded at once
        applier.apply(ConfigApplyPayload(revision = "p3", appPermissions = rules(camera, sms)))
        assertEquals(rules(camera, sms, mic), store.activeAppPermissions)
    }

    @Test fun `the sections run as location, connectivity, app access, then app permissions`() {
        val sections = standardSections(
            {}, {}, store, AppAccessSection(store, UnsupportedAppAccess, { emptyMap() }, { false }, PendingInstalls()),
            permissions, PermissionGrantLock(), PendingInstalls(),
        )
        assertEquals(listOf("location", "connectivity", "appAccess", "appPermissions"), sections.map { it.name })
    }

    /** Sets each `appAccess` entry as `probe.<package>`; its release answers [releaseOutcome], the record is [kept]. */
    private class Probe : KeyedSection<String>("probe") {
        var kept: Map<String, String> = emptyMap()
        var releaseOutcome: String? = null
        val releases = mutableListOf<String>()
        val packages = mutableListOf<Set<String>>()
        override fun entries(doc: ConfigApplyPayload) =
            doc.appAccess.orEmpty().associate { "probe.${it.packageName}" to it.state }
        override fun set(key: String, entry: String) = ConfigOutcome.APPLIED
        override fun release(key: String, entry: String?): String? { releases += key; return releaseOutcome }
        override fun packageOf(key: String, entry: String) = key.removePrefix("probe.")
        override fun record() = kept
        override fun saveRecord(record: Map<String, String>) { kept = record }
    }

    private fun access(vararg pkgs: String) = ConfigApplyPayload(
        revision = "a", appAccess = pkgs.map { ConfigAppAccess(it, ConfigAppAccess.HIDDEN) },
    )

    @Test fun `a deferred release stays in the record and isn't reported, until it is lifted`() = runTest {
        val probe = Probe()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), store, listOf(probe))
        applier.apply(access("org.a"))
        assertEquals(setOf("probe.org.a"), probe.kept.keys)

        probe.releaseOutcome = ConfigOutcome.deferred("kept: Settings")
        val r = applier.apply(ConfigApplyPayload(revision = "b"))
        assertEquals(listOf("probe.org.a"), probe.releases)
        assertEquals(emptyMap<String, String>(), r.outcomes)
        assertEquals(setOf("probe.org.a"), probe.kept.keys)
        assertEquals(emptySet<String>(), store.unreleased)

        probe.releaseOutcome = null
        applier.apply(ConfigApplyPayload(revision = "c"))
        assertEquals(emptyMap<String, String>(), probe.kept)
    }

    @Test fun `a failed release is still reported and kept, as before`() = runTest {
        val probe = Probe()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), store, listOf(probe))
        applier.apply(access("org.a"))
        probe.releaseOutcome = ConfigOutcome.failed("boom")
        val r = applier.apply(ConfigApplyPayload(revision = "b"))
        assertEquals(ConfigOutcome.failed("boom"), r.outcomes["probe.org.a"])
        assertEquals(setOf("probe.org.a"), probe.kept.keys)
    }

    @Test fun `applyPackages sets the rules of several apps at once and no others`() {
        val probe = Probe()
        val outcomes = probe.applyPackages(access("org.a", "org.b", "org.c"), setOf("org.a", "org.c"))
        assertEquals(mapOf("probe.org.a" to ConfigOutcome.APPLIED, "probe.org.c" to ConfigOutcome.APPLIED), outcomes)
        assertEquals(emptyMap<String, String>(), probe.applyPackages(access("org.a"), emptySet()))
    }

    @Test fun `the sections run after the kiosk`() = runTest {
        val seen = mutableListOf<Set<String>>()
        val probe = object : ConfigSection {
            override val name = "probe"
            override fun manages(doc: ConfigApplyPayload, key: String) = false
            override fun apply(run: SectionRun) { seen += run.outcomes.keys.toSet() }
        }
        ConfigApplier(fixedToggles(), noKiosk(), store, listOf(probe))
            .apply(ConfigApplyPayload(revision = "k1", kiosk = KioskApplyPayload()))
        assertTrue("kiosk" in seen.single())
    }

    @Test fun `an omitted section leaves the rules alone and drops its keys from unreleased`() = runTest {
        applier.apply(ConfigApplyPayload(revision = "p1", appPermissions = rules(camera)))
        permissions.failing += "org.example/$camera"
        applier.apply(ConfigApplyPayload(revision = "p2", appPermissions = emptyList()))
        assertEquals(setOf(key(camera)), store.unreleased)

        permissions.calls.clear()
        val r = applier.apply(ConfigApplyPayload(revision = "p3"))
        assertEquals(emptyList<String>(), permissions.calls)
        assertEquals(emptyMap<String, String>(), r.outcomes)
        assertEquals(emptySet<String>(), store.unreleased)
    }

    @Test fun `a failed release known only by its unreleased key is retried`() = runTest {
        store.unreleased = setOf(key(camera))
        val r = applier.apply(ConfigApplyPayload(revision = "p1", appPermissions = emptyList()))
        assertEquals(listOf("org.example/$camera=default"), permissions.calls)
        assertTrue(ConfigApplier.succeeded(r))
        assertEquals(emptySet<String>(), store.unreleased)
    }

    @Test fun `a rule recorded by the last agent version is released once a document drops it`() = runTest {
        store.activeAppPermissions = rules(camera) // as 0.6 wrote it, with no document kept
        applier.apply(ConfigApplyPayload(revision = "p1", appPermissions = emptyList()))
        assertEquals(listOf("org.example/$camera=default"), permissions.calls)
        assertEquals(emptyList<ConfigAppPermissions>(), store.activeAppPermissions)
    }

    @Test fun `a rule only the delivered document had is released once the next document drops it`() = runTest {
        // 0.6 kept the record unchanged when a rule failed (app not installed): delivered has it, the record doesn't.
        store.delivered = ConfigApplyPayload(revision = "p1", appPermissions = rules(camera))
        applier.apply(ConfigApplyPayload(revision = "p2", appPermissions = emptyList()))
        assertEquals(listOf("org.example/$camera=default"), permissions.calls)
    }

    @Test fun `an install sets only that app's rules and leaves the others' grants and the record alone`() = runTest {
        val both = rules(camera) + rules(mic, app = "org.other")
        applier.apply(ConfigApplyPayload(revision = "p1", appPermissions = both))
        val record = store.activeAppPermissions
        permissions.calls.clear()

        val r = applier.applyAfterInstall("org.example")!!
        assertEquals(mapOf(key(camera) to ConfigOutcome.APPLIED), r.outcomes)
        assertEquals(listOf("org.example/$camera=grant"), permissions.calls)
        assertEquals(record, store.activeAppPermissions)
    }

    @Test fun `a rule that throws after an install is that key's failure and the revision goes stale`() = runTest {
        applier.apply(ConfigApplyPayload(revision = "p1", appPermissions = rules(camera)))
        permissions.throwsFor += "org.example/$camera"
        val r = applier.applyAfterInstall("org.example")!!
        assertEquals(ConfigOutcome.failed("dpm died"), r.outcomes[key(camera)])
        assertEquals(ConfigStateStore.STALE_REVISION, store.revision())
    }

    @Test fun `an install of an app no section names leaves an unsaved document alone`() = runTest {
        applier.apply(ConfigApplyPayload(revision = "p1"))
        permissions.failing += "org.example/$camera"
        val unsaved =
            ConfigApplyPayload(revision = "p2", location = ConfigLocation("active"), appPermissions = rules(camera))
        assertFalse(ConfigApplier.succeeded(applier.apply(unsaved)))
        permissions.calls.clear()
        locations.clear()

        assertNull(applier.applyAfterInstall("org.unrelated"))
        assertEquals(emptyList<String>(), permissions.calls)
        assertEquals(emptyList<String>(), locations)
        assertEquals(unsaved, store.delivered)
        assertEquals("p1", store.load()?.revision)
    }

    @Test fun `a rule that throws is that key's failure and the next sections still run`() = runTest {
        permissions.throwsFor += "org.example/$camera"
        val sections = listOf(
            AppPermissionsSection(store, permissions, PermissionGrantLock(), PendingInstalls()),
            LocationSection { locations += it },
        )
        val r = ConfigApplier(fixedToggles(), noKiosk(), store, sections).apply(
            ConfigApplyPayload("p1", location = ConfigLocation("active"), appPermissions = rules(camera, mic)),
        )
        assertEquals(ConfigOutcome.failed("dpm died"), r.outcomes[key(camera)])
        assertEquals(ConfigOutcome.APPLIED, r.outcomes[key(mic)])
        assertEquals(ConfigOutcome.APPLIED, r.outcomes["location"])
        assertEquals(listOf("active"), locations)
    }

    @Test fun `a section that throws outside its keys is its failure and the next sections still run`() = runTest {
        val broken = object : ConfigStateStore by store {
            override var activeAppPermissions: List<ConfigAppPermissions>
                get() = error("record unreadable")
                set(_) = error("record unreadable")
        }
        val sections = listOf(
            AppPermissionsSection(broken, permissions, PermissionGrantLock(), PendingInstalls()),
            LocationSection { locations += it },
        )
        val r = ConfigApplier(fixedToggles(), noKiosk(), store, sections).apply(
            ConfigApplyPayload("p1", location = ConfigLocation("active"), appPermissions = rules(camera)),
        )
        assertEquals(ConfigOutcome.APPLIED, r.outcomes[key(camera)])
        assertEquals(ConfigOutcome.failed("record unreadable"), r.outcomes["appPermissions"])
        assertEquals(ConfigOutcome.APPLIED, r.outcomes["location"])
        assertNull(store.load())
    }

    @Test fun `a released rule leaves the record under the grant lock, before the next release`() = runTest {
        val lock = PermissionGrantLock()
        val writes = mutableListOf<Pair<List<ConfigAppPermissions>, Boolean>>()
        val recording = object : ConfigStateStore by store {
            override var activeAppPermissions: List<ConfigAppPermissions>
                get() = store.activeAppPermissions
                set(v) { writes += v to lock.isHeldByCurrentThread(); store.activeAppPermissions = v }
        }
        val applier = ConfigApplier(fixedToggles(), noKiosk(), store,
            listOf(AppPermissionsSection(recording, permissions, lock, PendingInstalls())))
        applier.apply(ConfigApplyPayload(revision = "p1", appPermissions = rules(camera, mic)))
        writes.clear()

        applier.apply(ConfigApplyPayload(revision = "p2", appPermissions = emptyList()))
        assertEquals(rules(mic) to true, writes.first())
        assertEquals(emptyList<ConfigAppPermissions>(), store.activeAppPermissions)
    }

    @Test fun `a cancellation from a rule is not taken for its failure`() = runTest {
        permissions.throwsFor += "org.example/$camera"
        permissions.throwing = CancellationException("stop")
        val thrown = runCatching { applier.apply(ConfigApplyPayload(revision = "p1", appPermissions = rules(camera))) }
        assertTrue(thrown.exceptionOrNull() is CancellationException)
    }
}
