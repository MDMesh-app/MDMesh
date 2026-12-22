package com.mdmesh.core.config

import android.content.ComponentName
import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.kiosk.ConfiguredSafeModeSetting
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskHomeSwitch
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.reportedRevision
import com.mdmesh.core.command.handlers.PolicyApplyHandler
import com.mdmesh.core.testing.FakeRestrictionAccess
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.KioskController
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.AppRuntimePermissions
import com.mdmesh.policy.AppPermissionOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.ResolvedToggles
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.policy.UserRestrictionToggle
import com.mdmesh.policy.UserRestrictions
import com.mdmesh.policy.screenshots.ScreenshotsPolicy
import com.mdmesh.policy.wifi.InMemoryWifiRadioOffState
import com.mdmesh.policy.wifi.WifiRadio
import com.mdmesh.policy.wifi.WifiPolicy
import com.mdmesh.policy.wifi.WifiRadioPolicy
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigConnectivity
import com.mdmesh.proto.ConfigLocation
import com.mdmesh.proto.ConfigAppPermissions
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.proto.CommandEnvelope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.mdmesh.proto.WifiNetworkSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ConfigApplierTest {
    private class FakeToggle(override val capabilityKey: String, private val outcome: PolicyOutcome) : TogglePolicy {
        var last: Boolean? = null
        override fun isSupported() = true
        override fun setEnabled(enabled: Boolean): PolicyOutcome { last = enabled; return outcome }
    }
    private class FakeController(private val enterResult: KioskResult = KioskResult.Ok) : KioskController {
        var enters = 0; var exits = 0
        var exitResult: KioskResult = KioskResult.Ok
        override fun claimHome(homeComponent: ComponentName) = KioskResult.Ok
        override fun enter(homeComponent: ComponentName, allowedPackages: List<String>, features: Int): KioskResult { enters++; return enterResult }
        override fun exit(): KioskResult { exits++; return exitResult }
        override fun isLocked(context: android.content.Context) = false
        override fun allowedPackages(): List<String> = emptyList()
    }
    /** Records Safe Mode blocks; [safeModeResult] is what each call returns. */
    private class SafeModeController(var safeModeResult: KioskResult = KioskResult.Ok) : KioskController {
        val safeMode = mutableListOf<Boolean>()
        override fun claimHome(homeComponent: ComponentName) = KioskResult.Ok
        override fun enter(homeComponent: ComponentName, allowedPackages: List<String>, features: Int) = KioskResult.Ok
        override fun exit() = KioskResult.Ok
        override fun setSafeModeBlocked(blocked: Boolean): KioskResult { safeMode += blocked; return safeModeResult }
        override fun isLocked(context: android.content.Context) = false
        override fun allowedPackages(): List<String> = emptyList()
    }
    private object NoHome : KioskHomeSwitch { override fun setClaimEnabled(enabled: Boolean) {}; override fun showLauncher() {}; override fun showOemHome() {} }

    private fun kiosk(c: KioskController, store: InMemoryKioskStateStore = InMemoryKioskStateStore()) =
        KioskApplier(c, store, NoHome, ComponentName("a", "b")) { false }

    /** No connectivity wiring: only the connectivity tests pass their own setPowerMode. */
    private fun applier(
        toggles: () -> ResolvedToggles,
        kiosk: KioskApplier,
        setLocationMode: (String) -> Unit,
        store: ConfigStateStore,
        appPermissions: AppRuntimePermissions = object : AppRuntimePermissions {
            override fun set(packageName: String, permission: String, state: String) = AppPermissionOutcome.Unsupported
        },
    ) = ConfigApplier(toggles, kiosk, setLocationMode, store, setPowerMode = {}, appPermissions = appPermissions)

    @Test fun `app permissions apply explicit rules and release rules removed by an explicit section`() = runTest {
        val calls = mutableListOf<Triple<String, String, String>>()
        val permissions = object : AppRuntimePermissions {
            override fun set(packageName: String, permission: String, state: String): AppPermissionOutcome {
                calls += Triple(packageName, permission, state)
                return AppPermissionOutcome.Applied
            }
        }
        val store = InMemoryConfigStateStore()
        val a = applier(fixedToggles(), kiosk(FakeController()), {}, store, permissions)
        a.apply(ConfigApplyPayload(revision = "p1", appPermissions = listOf(ConfigAppPermissions(
            "org.example.maps", mapOf("android.permission.CAMERA" to "deny"),
        ))))
        val released = a.apply(ConfigApplyPayload(revision = "p2", appPermissions = emptyList()))
        assertEquals(listOf(
            Triple("org.example.maps", "android.permission.CAMERA", "deny"),
            Triple("org.example.maps", "android.permission.CAMERA", AppRuntimePermissions.DEFAULT),
        ), calls)
        assertTrue(released.outcomes.isEmpty())
    }

    @Test
    fun `an omitted app permissions section leaves a prior override alone for old server compatibility`() = runTest {
        val calls = mutableListOf<Triple<String, String, String>>()
        val permissions = object : AppRuntimePermissions {
            override fun set(packageName: String, permission: String, state: String): AppPermissionOutcome {
                calls += Triple(packageName, permission, state)
                return AppPermissionOutcome.Applied
            }
        }
        val store = InMemoryConfigStateStore()
        val a = applier(fixedToggles(), kiosk(FakeController()), {}, store, permissions)
        a.apply(ConfigApplyPayload(revision = "p1", appPermissions = listOf(ConfigAppPermissions(
            "org.example.maps", mapOf("android.permission.CAMERA" to "grant"),
        ))))
        a.apply(ConfigApplyPayload(revision = "p2"))
        assertEquals(1, calls.size)
    }

    @Test fun `an explicit empty section releases rules after an older-server omission`() = runTest {
        val calls = mutableListOf<Triple<String, String, String>>()
        val permissions = object : AppRuntimePermissions {
            override fun set(packageName: String, permission: String, state: String): AppPermissionOutcome {
                calls += Triple(packageName, permission, state); return AppPermissionOutcome.Applied
            }
        }
        val a = applier(fixedToggles(), kiosk(FakeController()), {}, InMemoryConfigStateStore(), permissions)
        a.apply(ConfigApplyPayload(
            revision = "p1",
            appPermissions = listOf(ConfigAppPermissions("org.example", mapOf("android.permission.CAMERA" to "deny"))),
        ))
        a.apply(ConfigApplyPayload(revision = "p2"))
        a.apply(ConfigApplyPayload(revision = "p3", appPermissions = emptyList()))
        assertEquals(listOf(
            Triple("org.example", "android.permission.CAMERA", "deny"),
            Triple("org.example", "android.permission.CAMERA", AppRuntimePermissions.DEFAULT),
        ), calls)
    }

    @Test fun `a permission whose app is not installed keeps configuration retryable`() = runTest {
        val permissions = object : AppRuntimePermissions {
            override fun set(packageName: String, permission: String, state: String) = AppPermissionOutcome.NotInstalled
        }
        val store = InMemoryConfigStateStore()
        val payload = ConfigApplyPayload(
            revision = "p1",
            appPermissions = listOf(ConfigAppPermissions("org.example", mapOf("android.permission.CAMERA" to "deny"))),
        )
        val result = applier(fixedToggles(), kiosk(FakeController()), {}, store, permissions).apply(payload)
        assertTrue(ConfigOutcome.isFailed(result.outcomes["appPermissions.org.example.android.permission.CAMERA"]!!))
        assertNull(store.revision())
    }

    /** Answers NotInstalled until [installed] has the package, then [answer]; records every call. */
    private class FakeAppPermissions(var answer: AppPermissionOutcome = AppPermissionOutcome.Applied) :
        AppRuntimePermissions {
        val installed = mutableSetOf<String>()
        val calls = mutableListOf<Triple<String, String, String>>()
        override fun set(packageName: String, permission: String, state: String): AppPermissionOutcome {
            calls += Triple(packageName, permission, state)
            return if (packageName in installed) answer else AppPermissionOutcome.NotInstalled
        }
    }

    private val denyCamera = ConfigApplyPayload(
        revision = "p1",
        appPermissions = listOf(ConfigAppPermissions("org.example", mapOf("android.permission.CAMERA" to "deny"))),
    )

    @Test fun `an app installed after config apply gets its rules at once and the document is saved`() = runTest {
        val permissions = FakeAppPermissions()
        val store = InMemoryConfigStateStore()
        val a = applier(fixedToggles(), kiosk(FakeController()), {}, store, permissions)
        assertFalse(ConfigApplier.succeeded(a.apply(denyCamera)))
        assertNull(store.revision())

        permissions.installed += "org.example"
        val after = a.applyAfterInstall("org.example")!!

        assertTrue(ConfigApplier.succeeded(after))
        assertEquals(ConfigOutcome.APPLIED, after.outcomes["appPermissions.org.example.android.permission.CAMERA"])
        assertEquals("p1", store.revision())
        assertEquals(Triple("org.example", "android.permission.CAMERA", "deny"), permissions.calls.last())
    }

    /**
     * Enrollment: the configuration comes before its apps, so a rule's app is on its way, not missing. The document is
     * applied again after the install (CheckInCoordinator, or the server's re-send), so the console shows the rule
     * applied, not deferred.
     */
    @Test fun `a rule for an app this check-in installs is deferred, the document saved, then applied and re-sent`() =
        runTest {
            val permissions = FakeAppPermissions()
            val store = InMemoryConfigStateStore()
            val installs = PendingInstalls().apply { add(listOf("org.example")) }
            val a = ConfigApplier(
                fixedToggles(), kiosk(FakeController()), {}, store, appPermissions = permissions, installs = installs,
            )
            val key = "appPermissions.org.example.android.permission.CAMERA"

            val first = a.apply(denyCamera)
            assertEquals(ConfigOutcome.deferred("install pending"), first.outcomes[key])
            assertTrue(ConfigApplier.succeeded(first))
            assertEquals("p1", store.load()?.revision)
            assertEquals(ConfigStateStore.STALE_REVISION, store.reportedRevision())

            permissions.installed += "org.example"
            installs.remove(listOf("org.example"))
            assertEquals(ConfigOutcome.APPLIED, a.applyAfterInstall("org.example")!!.outcomes[key])
            assertEquals(Triple("org.example", "android.permission.CAMERA", "deny"), permissions.calls.last())
            assertEquals(ConfigStateStore.STALE_REVISION, store.reportedRevision())

            assertEquals(ConfigOutcome.APPLIED, a.apply(denyCamera).outcomes[key]) // applied again
            assertEquals("p1", store.reportedRevision())
        }

    /** The end-of-batch rerun ([ConfigApplier.applyWaitingRules]) never sets a replaced document's rules. */
    @Test fun `waiting rules are not set again once a newer document came or the store was cleared`() = runTest {
        val permissions = FakeAppPermissions()
        val store = InMemoryConfigStateStore()
        val installs = PendingInstalls().apply { add(listOf("org.example")) }
        val a = ConfigApplier(
            fixedToggles(), kiosk(FakeController()), {}, store, appPermissions = permissions, installs = installs,
        )
        a.apply(denyCamera)
        a.apply(denyCamera.copy(revision = "p2")) // waits too
        permissions.installed += "org.example"
        permissions.calls.clear()
        assertNull("p1 was replaced", a.applyWaitingRules("p1"))
        assertEquals(emptyList<Triple<String, String, String>>(), permissions.calls)

        store.clear()
        assertNull("the store was cleared", a.applyWaitingRules("p2"))
        assertEquals(emptyList<Triple<String, String, String>>(), permissions.calls)
    }

    /** The boot re-apply while the server re-installs a removed app: stale too, or the device would show in sync. */
    @Test fun `a rule deferred on the boot re-apply reports the saved document stale`() = runTest {
        val permissions = FakeAppPermissions().apply { installed += "org.example" }
        val store = InMemoryConfigStateStore()
        val installs = PendingInstalls()
        val a = ConfigApplier(
            fixedToggles(), kiosk(FakeController()), {}, store, appPermissions = permissions, installs = installs,
        )
        a.apply(denyCamera)
        assertEquals("p1", store.reportedRevision())

        permissions.installed -= "org.example"
        installs.add(listOf("org.example"))
        val boot = a.reapplyPersisted()!!

        val key = "appPermissions.org.example.android.permission.CAMERA"
        assertEquals(ConfigOutcome.deferred("install pending"), boot.outcomes[key])
        assertEquals(ConfigStateStore.STALE_REVISION, store.reportedRevision())
    }

    /**
     * A wipe, storage recovery or the Wi-Fi self-heal marks the revision stale while a newer document waits unsaved:
     * the install must still apply that document whole, not only the app's rules.
     */
    @Test fun `an unsaved document is applied whole after its app's install, even with the revision marked stale`() =
        runTest {
            val permissions = FakeAppPermissions()
            val store = InMemoryConfigStateStore()
            val a = applier(fixedToggles(), kiosk(FakeController()), {}, store, permissions)
            a.apply(ConfigApplyPayload(revision = "A"))
            assertFalse(ConfigApplier.succeeded(a.apply(denyCamera)))
            store.markStale()

            permissions.installed += "org.example"
            assertTrue(ConfigApplier.succeeded(a.applyAfterInstall("org.example")!!))

            assertEquals("p1", store.revision())
            assertEquals("p1", store.load()?.revision)
        }

    @Test fun `an update of an app with rules gets them again and a failure has the server re-send`() = runTest {
        val permissions = FakeAppPermissions().apply { installed += "org.example" }
        val store = InMemoryConfigStateStore()
        val a = applier(fixedToggles(), kiosk(FakeController()), {}, store, permissions)
        a.apply(denyCamera)
        assertEquals("p1", store.revision())

        a.applyAfterInstall("org.example")
        assertEquals(2, permissions.calls.size)
        assertEquals("p1", store.revision())

        permissions.answer = AppPermissionOutcome.Failed("boom")
        a.applyAfterInstall("org.example")
        assertEquals(ConfigStateStore.STALE_REVISION, store.revision())
    }

    @Test fun `an app without rules is left alone after its install`() = runTest {
        val permissions = FakeAppPermissions().apply { installed += "org.example" }
        val store = InMemoryConfigStateStore()
        val a = applier(fixedToggles(), kiosk(FakeController()), {}, store, permissions)
        a.apply(denyCamera)
        assertNull(a.applyAfterInstall("org.other"))
        assertEquals(1, permissions.calls.size)
    }

    @Test fun `a permission state from a newer server is unsupported and never applied`() = runTest {
        val permissions = FakeAppPermissions().apply { installed += "org.example" }
        val store = InMemoryConfigStateStore()
        val result = applier(fixedToggles(), kiosk(FakeController()), {}, store, permissions).apply(
            ConfigApplyPayload(
                revision = "p1",
                appPermissions = listOf(
                    ConfigAppPermissions("org.example", mapOf("android.permission.CAMERA" to "ask")),
                ),
            ),
        )
        assertEquals(ConfigOutcome.UNSUPPORTED, result.outcomes["appPermissions.org.example.android.permission.CAMERA"])
        assertTrue(permissions.calls.isEmpty())
        assertEquals("p1", store.revision())
    }

    @Test fun `applies present policies only and persists on full success`() = runTest {
        val wifi = FakeToggle("wifi", PolicyOutcome.Applied); val bt = FakeToggle("bluetooth", PolicyOutcome.Applied)
        val store = InMemoryConfigStateStore(); var loc: String? = null
        val r = applier(fixedToggles("wifi" to wifi, "bluetooth" to bt), kiosk(FakeController()), { loc = it }, store)
            .apply(ConfigApplyPayload(revision = "r1", policies = mapOf("wifi" to false), location = ConfigLocation("active")))
        assertEquals("no kiosk in the doc and none previously applied -> no kiosk key",
            mapOf("policies.wifi" to ConfigOutcome.APPLIED, "location" to ConfigOutcome.APPLIED), r.outcomes)
        assertEquals(false, wifi.last); assertNull("bluetooth not in doc -> untouched", bt.last)
        assertEquals("active", loc)
        assertEquals("r1", store.revision())
        assertTrue(ConfigApplier.succeeded(r))
    }

    /** A kiosk that reads Safe Mode the way production does: from [config], the store the applier writes. */
    private fun safeModeKiosk(c: KioskController, config: InMemoryConfigStateStore,
                              kioskStore: InMemoryKioskStateStore = InMemoryKioskStateStore()) =
        KioskApplier(c, kioskStore, NoHome, ComponentName("a", "b"), ConfiguredSafeModeSetting(config)) { false }

    @Test fun `Safe Mode follows the kiosk and the policy, and is lifted when neither asks for it`() = runTest {
        val c = SafeModeController(); val config = InMemoryConfigStateStore()
        val a = applier(fixedToggles(), safeModeKiosk(c, config), {}, config)
        a.apply(ConfigApplyPayload(revision = "s1", kiosk = KioskApplyPayload(mode = "single", pinPackage = "com.a")))
        assertEquals("kiosk, Safe Mode not managed: blocked", true, c.safeMode.last())
        a.apply(ConfigApplyPayload(revision = "s2"))
        assertEquals("kiosk turned off, not managed: lifted", false, c.safeMode.last())
        a.apply(ConfigApplyPayload(revision = "s3", policies = mapOf("safeBoot" to false)))
        assertEquals("an explicit Block outside kiosk", true, c.safeMode.last())
        a.apply(ConfigApplyPayload(revision = "s4"))
        assertEquals("Block no longer managed: lifted", false, c.safeMode.last())
    }

    @Test fun `an explicit Allow wins in kiosk, an explicit Block holds outside it`() = runTest {
        val c = SafeModeController(); val config = InMemoryConfigStateStore()
        val a = applier(fixedToggles(), safeModeKiosk(c, config), {}, config)
        a.apply(ConfigApplyPayload(revision = "a1", policies = mapOf("safeBoot" to true),
            kiosk = KioskApplyPayload(mode = "single", pinPackage = "com.a")))
        assertEquals("kiosk with Allow", false, c.safeMode.last())
        a.apply(ConfigApplyPayload(revision = "a2", policies = mapOf("safeBoot" to false)))
        assertEquals("kiosk off with Block", true, c.safeMode.last())
    }

    @Test fun `a kiosk entered from the console keeps Safe Mode blocked without a kiosk configuration`() = runTest {
        val c = SafeModeController()
        val config = InMemoryConfigStateStore()
        val kioskStore = InMemoryKioskStateStore()
        kioskStore.save(KioskApplyPayload(mode = "single", pinPackage = "com.a")) // kiosk.enter, not the configuration
        applier(fixedToggles(), safeModeKiosk(c, config, kioskStore), {}, config)
            .apply(ConfigApplyPayload(revision = "m1"))
        assertEquals(listOf(true), c.safeMode)
    }

    @Test fun `the boot re-apply follows the newer delivered setting, not an old saved Allow`() = runTest {
        val c = SafeModeController()
        val config = InMemoryConfigStateStore()
        val kioskStore = InMemoryKioskStateStore()
        kioskStore.save(KioskApplyPayload(mode = "single", pinPackage = "com.a"))
        config.save(ConfigApplyPayload(revision = "old", policies = mapOf("safeBoot" to true))) // saved: Allow
        config.delivered = ConfigApplyPayload(revision = "new") // newer, not managed, failed elsewhere: never saved
        applier(fixedToggles(), safeModeKiosk(c, config, kioskStore), {}, config).reapplyPersisted()
        assertEquals("in kiosk, the server no longer allows it: blocked", true, c.safeMode.last())
    }

    @Test fun `a Safe Mode block that fails is reported and the document is not saved`() = runTest {
        val config = InMemoryConfigStateStore(); val kioskStore = InMemoryKioskStateStore()
        kioskStore.save(KioskApplyPayload(mode = "single", pinPackage = "com.a"))
        val refusing = safeModeKiosk(SafeModeController(KioskResult.Failed("dpm")), config, kioskStore)
        val r = applier(fixedToggles(), refusing, {}, config).apply(ConfigApplyPayload(revision = "f1"))
        assertEquals("failed: dpm", r.outcomes["policies.safeBoot"])
        assertNull(config.revision())
    }

    @Test fun `unsupported policy still counts as success and persists`() = runTest {
        val store = InMemoryConfigStateStore()
        val r = applier(fixedToggles(), kiosk(FakeController()), {}, store)
            .apply(ConfigApplyPayload(revision = "r2", policies = mapOf("usbStorage" to false)))
        assertEquals(ConfigOutcome.UNSUPPORTED, r.outcomes["policies.usbStorage"])
        assertEquals("r2", store.revision())
    }

    @Test fun `a failed key blocks persistence`() = runTest {
        val store = InMemoryConfigStateStore()
        val r = applier(fixedToggles("wifi" to FakeToggle("wifi", PolicyOutcome.Failed("dpm"))), kiosk(FakeController()), {}, store)
            .apply(ConfigApplyPayload(revision = "r3", policies = mapOf("wifi" to true)))
        assertEquals("failed: dpm", r.outcomes["policies.wifi"])
        assertFalse(ConfigApplier.succeeded(r)); assertNull(store.revision())
    }

    @Test fun `kiosk present enters, kiosk absent exits only when the previous config asserted kiosk`() = runTest {
        val c = FakeController(); val kstore = InMemoryKioskStateStore()
        val a = applier(fixedToggles(), kiosk(c, kstore), {}, InMemoryConfigStateStore())
        val r1 = a.apply(ConfigApplyPayload(revision = "k1", kiosk = KioskApplyPayload(mode = "single", pinPackage = "com.a")))
        assertEquals(1, c.enters); assertNotNull(kstore.load())
        assertEquals(ConfigOutcome.APPLIED, r1.outcomes["kiosk"])
        val r2 = a.apply(ConfigApplyPayload(revision = "k2"))
        assertEquals("admin turned kiosk off -> exit", 1, c.exits)
        assertEquals("exit is reported", ConfigOutcome.APPLIED, r2.outcomes["kiosk"])
        val r3 = a.apply(ConfigApplyPayload(revision = "k3"))
        assertEquals("already out of kiosk -> no second exit", 1, c.exits)
        assertFalse("nothing ran -> kiosk key omitted", r3.outcomes.containsKey("kiosk"))
    }

    @Test fun `a manual kiosk survives a kiosk-off configuration (upgrade safety)`() = runTest {
        val c = FakeController(); val kstore = InMemoryKioskStateStore()
        kstore.save(KioskApplyPayload(mode = "single", pinPackage = "com.manual")) // set by an ad-hoc kiosk.enter
        // No config ever applied.
        val a = applier(fixedToggles(), kiosk(c, kstore), {}, InMemoryConfigStateStore())
        val r = a.apply(ConfigApplyPayload(revision = "first"))
        assertEquals(0, c.exits); assertNotNull(kstore.load())
        assertFalse("nothing asserted or exited -> kiosk key omitted", r.outcomes.containsKey("kiosk"))
    }

    @Test fun `kiosk unsupported is reported as unsupported not failed`() = runTest {
        val store = InMemoryConfigStateStore()
        val r = applier(fixedToggles(), kiosk(FakeController(KioskResult.Unsupported)), {}, store)
            .apply(ConfigApplyPayload(revision = "k9", kiosk = KioskApplyPayload()))
        assertEquals(ConfigOutcome.UNSUPPORTED, r.outcomes["kiosk"]); assertEquals("k9", store.revision())
    }

    @Test fun `reapplyPersisted replays the stored document`() = runTest {
        val wifi = FakeToggle("wifi", PolicyOutcome.Applied); val store = InMemoryConfigStateStore()
        store.save(ConfigApplyPayload(revision = "p1", policies = mapOf("wifi" to true)))
        val r = applier(fixedToggles("wifi" to wifi), kiosk(FakeController()), {}, store).reapplyPersisted()
        assertEquals("p1", r?.revision); assertEquals(true, wifi.last)
        val empty = applier(fixedToggles(), kiosk(FakeController()), {}, InMemoryConfigStateStore())
        assertNull(empty.reapplyPersisted())
    }

    /** Records what the configuration asked of it, in order. */
    private class RecordingReleasable(override val capabilityKey: String = "r") : TogglePolicy, ReleasablePolicy {
        val calls = mutableListOf<String>()
        override fun isSupported() = true
        override fun setEnabled(enabled: Boolean): PolicyOutcome {
            calls += "set $enabled"
            return PolicyOutcome.Applied
        }
        override fun release(): PolicyOutcome { calls += "release"; return PolicyOutcome.Applied }
    }

    /** Fails the location section: the document is delivered, applied in part, and never saved. */
    private val failLocation: (String) -> Unit = { check(it != FAIL) { "location refused" } }

    @Test fun `the boot re-apply releases a key only the saved document managed`() = runTest {
        val r = RecordingReleasable(); val store = InMemoryConfigStateStore()
        store.save(ConfigApplyPayload(revision = "A", policies = mapOf("r" to false)))
        store.delivered = ConfigApplyPayload(revision = "B", location = ConfigLocation(FAIL))

        applier(fixedToggles("r" to r), kiosk(FakeController()), failLocation, store).reapplyPersisted()

        assertEquals("the saved Block is not put back", listOf("release"), r.calls)
        // B failed again, but it was never saved: the saved revision stays and the check-in reports stale.
        assertEquals("A", store.revision())
        assertEquals(ConfigStateStore.STALE_REVISION, store.reportedRevision())
    }

    /** A 0.6 agent left Bluetooth blocked and never saved the document that dropped it; the 0.7 re-apply lifts it. */
    @Test fun `the boot re-apply lifts a Bluetooth block only the saved document managed`() = runTest {
        val access = FakeRestrictionAccess(held = mutableSetOf(UserRestrictions.DISALLOW_BLUETOOTH))
        val bluetooth = requireNotNull(UserRestrictionToggle.create("bluetooth", access, sdkInt = 34))
        val store = InMemoryConfigStateStore()
        store.save(ConfigApplyPayload(revision = "A", policies = mapOf("bluetooth" to false)))
        store.delivered = ConfigApplyPayload(revision = "B", location = ConfigLocation(FAIL))

        applier(fixedToggles("bluetooth" to bluetooth), kiosk(FakeController()), failLocation, store).reapplyPersisted()

        assertEquals(emptySet<String>(), access.held)
        assertEquals("A", store.revision())
    }

    /** A re-apply that releases the key starts while a policy.apply Block is between its add and its readback. */
    @Test fun `a policy_apply Block and a boot re-apply's release take turns`() = runTest {
        val device = FakeRestrictionAccess(); val store = InMemoryConfigStateStore()
        store.save(ConfigApplyPayload(revision = "A", policies = mapOf("bluetooth" to false)))
        store.delivered = ConfigApplyPayload(revision = "B", location = ConfigLocation(FAIL))
        lateinit var a: ConfigApplier
        var reapply: Job? = null
        val access = object : RestrictionAccess by device {
            override fun hasRestriction(key: String): Boolean {
                if (reapply == null) reapply = launch(UnconfinedTestDispatcher(testScheduler)) { a.reapplyPersisted() }
                return device.hasRestriction(key)
            }
        }
        val bluetooth = requireNotNull(UserRestrictionToggle.create("bluetooth", access, sdkInt = 34))
        a = applier(fixedToggles("bluetooth" to bluetooth), kiosk(FakeController()), failLocation, store)
        val block = CommandEnvelope(
            commandId = "c1", issuedAt = "2026-01-01T00:00:00Z", type = "policy.apply",
            payload = buildJsonObject { put("policy", "bluetooth"); put("value", false) },
        )

        val result = PolicyApplyHandler(fixedToggles("bluetooth" to bluetooth)) { a.exclusive(it) }
            .handle(block)
        reapply!!.join()

        assertNull("blocked and read back before the release ran", result.detail)
        assertEquals("then the re-apply released it", emptySet<String>(), device.held)
    }

    /** A stale report makes the server re-send the document, which enters its kiosk: an exit must not cause one. */
    @Test fun `leaving a configured kiosk keeps the applied revision, so nothing is re-sent`() = runTest {
        val kioskStore = InMemoryKioskStateStore(); val store = InMemoryConfigStateStore()
        val k = kiosk(FakeController(), kioskStore)
        val configured = KioskApplyPayload(mode = "single", pinPackage = "com.a")
        applier(fixedToggles(), k, {}, store).apply(ConfigApplyPayload(revision = "A", kiosk = configured))
        assertEquals(configured, kioskStore.load())

        k.exit(force = true, expected = configured) // the PIN exit; the console's Exit is the same call without these

        assertNull(kioskStore.load())
        assertEquals("A", store.reportedRevision())
    }

    @Test fun `a saved document whose boot re-apply fails is marked stale`() = runTest {
        val store = InMemoryConfigStateStore()
        val a = applier(fixedToggles(), kiosk(FakeController()), {}, store)
        a.apply(ConfigApplyPayload(revision = "A", location = ConfigLocation(FAIL))) // the location setting worked then
        assertEquals("A", store.revision())

        applier(fixedToggles(), kiosk(FakeController()), failLocation, store).reapplyPersisted()

        assertEquals(ConfigStateStore.STALE_REVISION, store.revision())
        assertEquals(ConfigStateStore.STALE_REVISION, store.reportedRevision())
    }

    /**
     * #227 x #228: B's app rule failed (app not installed yet), so B was never saved; the boot replays B, which fails
     * again. Marking the revision stale there would make the install apply only that app's rule and never save B.
     */
    @Test fun `an unsaved document whose boot re-apply fails is applied whole once its app is installed`() = runTest {
        val permissions = FakeAppPermissions()
        val store = InMemoryConfigStateStore()
        val a = applier(fixedToggles(), kiosk(FakeController()), {}, store, permissions)
        a.apply(ConfigApplyPayload(revision = "A"))
        assertFalse(ConfigApplier.succeeded(a.apply(denyCamera)))

        assertFalse(ConfigApplier.succeeded(a.reapplyPersisted()!!))
        assertEquals("A", store.revision())

        permissions.installed += "org.example"
        assertTrue(ConfigApplier.succeeded(a.applyAfterInstall("org.example")!!))
        assertEquals("p1", store.revision())
        assertEquals("p1", store.reportedRevision())
    }

    @Test fun `the boot re-apply exits a configured kiosk the newest delivered document turned off`() = runTest {
        val c = FakeController(); val kioskStore = InMemoryKioskStateStore(); val store = InMemoryConfigStateStore()
        val configured = KioskApplyPayload(mode = "single", pinPackage = "com.a")
        kioskStore.save(configured) // entered by the saved configuration
        store.save(ConfigApplyPayload(revision = "A", kiosk = configured))
        store.delivered = ConfigApplyPayload(revision = "B", location = ConfigLocation(FAIL))

        applier(fixedToggles(), kiosk(c, kioskStore), failLocation, store).reapplyPersisted()

        assertEquals(0, c.enters)
        assertEquals(1, c.exits)
    }

    @Test fun `the boot re-apply of a delivered document that was saved releases nothing and keeps the revision`() =
        runTest {
            val r = RecordingReleasable(); val store = InMemoryConfigStateStore()
            val a = applier(fixedToggles("r" to r), kiosk(FakeController()), failLocation, store)
            a.apply(ConfigApplyPayload(revision = "A", policies = mapOf("r" to false)))
            r.calls.clear()

            a.reapplyPersisted()

            assertEquals(listOf("set false"), r.calls)
            assertEquals("A", store.revision())
            assertEquals("A", store.reportedRevision())
        }

    @Test fun `with no delivered document (an older store) the boot replays the saved one`() = runTest {
        val r = RecordingReleasable(); val store = InMemoryConfigStateStore()
        store.save(ConfigApplyPayload(revision = "A", policies = mapOf("r" to false)))
        assertNull(store.delivered)

        val result = applier(fixedToggles("r" to r), kiosk(FakeController()), {}, store).reapplyPersisted()

        assertEquals("A", result?.revision)
        assertEquals(listOf("set false"), r.calls)
    }

    /**
     * PR #227 review: the device saved A, B arrived with a failed section, then the admin reverted to exactly A. Were
     * A reported, the server would see it in sync and never re-send A, while every boot replays B. Stale until the
     * newest delivered document is the saved one; the saved revision itself stays.
     */
    @Test fun `the revision is reported stale while the newest delivered document isn't saved`() = runTest {
        val store = InMemoryConfigStateStore()
        val a = applier(fixedToggles(), kiosk(FakeController()), failLocation, store)
        val docA = ConfigApplyPayload(revision = "A")
        a.apply(docA)
        assertEquals("A", store.reportedRevision())

        val docB = ConfigApplyPayload(revision = "B", location = ConfigLocation(FAIL))
        assertFalse(ConfigApplier.succeeded(a.apply(docB)))
        assertEquals("A", store.revision())
        assertEquals(ConfigStateStore.STALE_REVISION, store.reportedRevision())

        a.apply(docA) // the server re-sends A after the revert
        assertEquals("A", store.reportedRevision())
    }

    @Test fun `a store that never saved a document reports the stale revision, delivered one or not`() = runTest {
        val store = InMemoryConfigStateStore()
        assertEquals(ConfigStateStore.STALE_REVISION, store.reportedRevision())
        applier(fixedToggles(), kiosk(FakeController()), failLocation, store)
            .apply(ConfigApplyPayload(revision = "B", location = ConfigLocation(FAIL)))
        assertEquals(ConfigStateStore.STALE_REVISION, store.reportedRevision())
    }

    private class FakeReleasable(private val outcome: PolicyOutcome) : TogglePolicy, ReleasablePolicy {
        override val capabilityKey = "wifiRadio"
        var releases = 0
        override fun isSupported() = true
        override fun setEnabled(enabled: Boolean): PolicyOutcome = outcome
        override fun release(): PolicyOutcome { releases++; return PolicyOutcome.Applied }
    }

    @Test fun `a deferred key is reported with its reason and does not block persistence`() = runTest {
        // wifiRadio off refused because Wi-Fi is the only network: the rest of the document must still persist,
        // or a reboot would replay an older document (and a stale kiosk decision).
        val store = InMemoryConfigStateStore()
        val radio = FakeReleasable(PolicyOutcome.Deferred("only network"))
        val r = applier(fixedToggles("wifiRadio" to radio), kiosk(FakeController()), {}, store)
            .apply(ConfigApplyPayload(revision = "d1", policies = mapOf("wifiRadio" to false)))
        assertEquals("deferred: only network", r.outcomes["policies.wifiRadio"])
        assertTrue(ConfigApplier.succeeded(r))
        assertEquals("d1", store.revision())
    }

    @Test fun `a key the configuration stops managing is released once`() = runTest {
        val store = InMemoryConfigStateStore(); val radio = FakeReleasable(PolicyOutcome.Applied)
        val a = applier(fixedToggles("wifiRadio" to radio), kiosk(FakeController()), {}, store)
        a.apply(ConfigApplyPayload(revision = "w1", policies = mapOf("wifiRadio" to false)))
        assertEquals(0, radio.releases)
        val r = a.apply(ConfigApplyPayload(revision = "w2"))
        assertEquals("Off -> Not managed lifts what Off left behind", 1, radio.releases)
        assertTrue(ConfigApplier.succeeded(r)); assertEquals("w2", store.revision())
        a.apply(ConfigApplyPayload(revision = "w3"))
        assertEquals("not managed before either -> nothing to release", 1, radio.releases)
    }

    @Test fun `a Wi-Fi settings or Screenshots block the configuration stops managing is lifted`() = runTest {
        // The strategies only implement setEnabled: lifting on Not managed comes with the policy's interface.
        val set = mutableListOf<Boolean>()
        val wifi = object : WifiPolicy {
            override val capabilityKey = WifiPolicy.CAPABILITY_KEY
            override fun isSupported() = true
            override fun setEnabled(enabled: Boolean): PolicyOutcome { set += enabled; return PolicyOutcome.Applied }
            override fun setUserChangesBlocked(blocked: Boolean) = PolicyOutcome.Applied
        }
        val screenshots = object : ScreenshotsPolicy {
            override val capabilityKey = ScreenshotsPolicy.CAPABILITY_KEY
            override fun isSupported() = true
            override fun setEnabled(enabled: Boolean): PolicyOutcome { set += enabled; return PolicyOutcome.Applied }
        }
        for (policy in listOf(wifi, screenshots)) {
            set.clear()
            val a = applier(fixedToggles(policy.capabilityKey to policy), kiosk(FakeController()), {},
                InMemoryConfigStateStore())
            a.apply(ConfigApplyPayload(revision = "b1", policies = mapOf(policy.capabilityKey to false)))
            a.apply(ConfigApplyPayload(revision = "b2"))
            assertEquals(policy.capabilityKey, listOf(false, true), set)
        }
    }

    private class StrandableRadio(var on: Boolean = true, var other: Boolean = true) : WifiRadio {
        override fun isEnabled() = on
        override fun setEnabled(enabled: Boolean): Boolean { on = enabled; return true }
        override fun hasNonWifiInternet() = other
    }

    @Test fun `wifiRadio self-heal reports a stale revision until the server re-sends, across a boot`() = runTest {
        // Cellular stays up, but the server is only reachable over Wi-Fi: no check-in gets through.
        val radio = StrandableRadio(); val state = InMemoryWifiRadioOffState(); val store = InMemoryConfigStateStore()
        var now = 0L
        val policy = WifiRadioPolicy(radio, { _, _ -> }, 33, state, { now }) { true }
        val a = applier(fixedToggles("wifiRadio" to policy), kiosk(FakeController()), {}, store)
        val doc = ConfigApplyPayload(revision = "h1", policies = mapOf("wifiRadio" to false))
        a.apply(doc)
        assertEquals(false, radio.on); assertEquals("h1", store.revision())

        now = WifiRadioPolicy.HEAL_AFTER_MS - 1
        assertFalse(a.selfHealWifiRadio { null })
        now = WifiRadioPolicy.HEAL_AFTER_MS
        assertTrue(a.selfHealWifiRadio { null })
        assertEquals("Wi-Fi back on", true, radio.on)
        assertEquals("never matches, so the server re-sends config.apply", ConfigStateStore.STALE_REVISION,
            store.revision())
        assertEquals("the document is kept for the boot re-apply", doc, store.load())

        // Boot: the re-apply must neither strand the device again nor claim the revision as applied.
        val boot = a.reapplyPersisted()!!
        assertTrue(boot.outcomes["policies.wifiRadio"]!!.startsWith("deferred: no connection to the server"))
        assertEquals(true, radio.on)
        assertEquals(ConfigStateStore.STALE_REVISION, store.revision())

        // The server's re-send of the same configuration reports the deferral and is persisted as usual.
        val resent = a.apply(doc)
        assertTrue(resent.outcomes["policies.wifiRadio"]!!.startsWith("deferred: no connection to the server"))
        assertEquals(true, radio.on)
        assertEquals("h1", store.revision())

        // The admin changes the configuration: the hold ends and Off applies again.
        val changed = a.apply(doc.copy(revision = "h2"))
        assertEquals(ConfigOutcome.APPLIED, changed.outcomes["policies.wifiRadio"])
        assertEquals(false, radio.on)
    }

    @Test fun `a document with a failed section keeps the hold on its re-send (no off-heal loop)`() = runTest {
        // Stored A; the admin publishes B = Off plus a kiosk that fails. B is never saved, so the hold must belong to
        // B itself, or every re-send of B would end it and turn Wi-Fi off again.
        val radio = StrandableRadio(); val state = InMemoryWifiRadioOffState(); val store = InMemoryConfigStateStore()
        var now = 0L
        val policy = WifiRadioPolicy(radio, { _, _ -> }, 33, state, { now }) { true }
        val failingKiosk = kiosk(FakeController(KioskResult.Failed("no app")))
        val a = applier(fixedToggles("wifiRadio" to policy), failingKiosk, {}, store)
        a.apply(ConfigApplyPayload(revision = "A"))
        val b = ConfigApplyPayload(revision = "B", policies = mapOf("wifiRadio" to false), kiosk = KioskApplyPayload())
        assertFalse(ConfigApplier.succeeded(a.apply(b)))
        assertEquals(false, radio.on); assertEquals("A", store.load()?.revision)

        now = WifiRadioPolicy.HEAL_AFTER_MS
        assertTrue(a.selfHealWifiRadio { null })
        val resent = a.apply(b)
        assertTrue(resent.outcomes["policies.wifiRadio"]!!.startsWith("deferred: no connection to the server"))
        assertEquals(true, radio.on)
        a.reapplyPersisted() // boot: replays B, the newest delivered, which does not end the hold either
        assertEquals(true, radio.on)
        assertTrue(a.apply(b).outcomes["policies.wifiRadio"]!!.startsWith("deferred"))
        assertEquals(true, radio.on)

        a.apply(b.copy(revision = "C"))
        assertEquals("a changed configuration applies Off again", false, radio.on)
    }

    @Test fun `a key from a delivered but unsaved document is still released when the next one drops it`() = runTest {
        // Saved A has no wifiRadio. B turns Wi-Fi off (and locks it) but bluetooth fails, so B is never saved. C drops
        // wifiRadio: the lock B left must still be lifted, or Wi-Fi stays off and locked for good.
        val radio = StrandableRadio(); val locks = mutableSetOf<String>(); val store = InMemoryConfigStateStore()
        val policy = WifiRadioPolicy(radio, { k, add -> if (add) locks += k else locks -= k }, 33) { true }
        val bt = FakeToggle("bluetooth", PolicyOutcome.Failed("dpm said no"))
        val toggles = fixedToggles("wifiRadio" to policy, "bluetooth" to bt)
        val a = applier(toggles, kiosk(FakeController()), {}, store)
        a.apply(ConfigApplyPayload(revision = "A"))
        val offAndBluetooth = mapOf("wifiRadio" to false, "bluetooth" to false)
        val b = a.apply(ConfigApplyPayload(revision = "B", policies = offAndBluetooth))
        assertFalse(ConfigApplier.succeeded(b)); assertEquals("A", store.revision())
        assertEquals(false, radio.on); assertTrue(locks.isNotEmpty())

        assertTrue(ConfigApplier.succeeded(a.apply(ConfigApplyPayload(revision = "C"))))
        assertTrue("B's lock lifted", locks.isEmpty())
    }

    private class FlakyRelease : TogglePolicy, ReleasablePolicy {
        override val capabilityKey = "wifiRadio"
        var releaseOutcome: PolicyOutcome = PolicyOutcome.Applied
        var releases = 0
        override fun isSupported() = true
        override fun setEnabled(enabled: Boolean): PolicyOutcome = PolicyOutcome.Applied
        override fun release(): PolicyOutcome { releases++; return releaseOutcome }
    }

    @Test fun `a failed release is retried by the re-send of the same document`() = runTest {
        // Saved A without wifiRadio; B (wifiRadio Off) fails elsewhere, unsaved; C drops wifiRadio but its release
        // fails. The re-send of C must release it again, though neither A nor C mentions wifiRadio.
        val radio = FlakyRelease(); val store = InMemoryConfigStateStore()
        val bt = FakeToggle("bluetooth", PolicyOutcome.Failed("dpm said no"))
        val a = applier(fixedToggles("wifiRadio" to radio, "bluetooth" to bt), kiosk(FakeController()), {}, store)
        a.apply(ConfigApplyPayload(revision = "A"))
        a.apply(ConfigApplyPayload(revision = "B", policies = mapOf("wifiRadio" to false, "bluetooth" to false)))
        radio.releaseOutcome = PolicyOutcome.Failed("busy")
        val c = ConfigApplyPayload(revision = "C")
        assertFalse(ConfigApplier.succeeded(a.apply(c)))
        radio.releaseOutcome = PolicyOutcome.Applied
        assertTrue(ConfigApplier.succeeded(a.apply(c)))
        assertEquals("released again on the re-send", 2, radio.releases)
        a.apply(c)
        assertEquals("and only until it worked", 2, radio.releases)
    }

    @Test fun `a failed kiosk exit is retried by the re-send of the same document`() = runTest {
        val c = FakeController(); val kstore = InMemoryKioskStateStore(); val store = InMemoryConfigStateStore()
        val bt = FakeToggle("bluetooth", PolicyOutcome.Failed("dpm said no"))
        val a = applier(fixedToggles("bluetooth" to bt), kiosk(c, kstore), {}, store)
        a.apply(ConfigApplyPayload(revision = "A"))
        val kioskOn = KioskApplyPayload(mode = "single", pinPackage = "com.a")
        a.apply(ConfigApplyPayload(revision = "B", kiosk = kioskOn, policies = mapOf("bluetooth" to false)))
        assertNotNull("B entered kiosk, but is not saved", kstore.load()); assertEquals("A", store.revision())
        c.exitResult = KioskResult.Failed("lock task busy")
        val off = ConfigApplyPayload(revision = "C")
        assertFalse(ConfigApplier.succeeded(a.apply(off)))
        c.exitResult = KioskResult.Ok
        assertTrue(ConfigApplier.succeeded(a.apply(off)))
        assertEquals(2, c.exits); assertNull(kstore.load())
    }

    @Test fun `no Wi-Fi radio policy, nothing to heal`() = runTest {
        val store = InMemoryConfigStateStore()
        store.save(ConfigApplyPayload(revision = "n1"))
        assertFalse(applier(fixedToggles(), kiosk(FakeController()), {}, store).selfHealWifiRadio { null })
        assertEquals("n1", store.revision())
    }

    @Test fun `connectivity sets the power mode, and a document without it leaves the mode alone`() = runTest {
        val store = InMemoryConfigStateStore(); val modes = mutableListOf<String>()
        val applier = ConfigApplier(fixedToggles(), kiosk(FakeController()), {}, store, setPowerMode = { modes += it })

        val r = applier.apply(ConfigApplyPayload(revision = "c1", connectivity = ConfigConnectivity("alwaysOn")))
        assertEquals(mapOf("connectivity" to ConfigOutcome.APPLIED), r.outcomes)
        assertEquals(listOf("alwaysOn"), modes)
        assertEquals("c1", store.revision())

        val unmanaged = applier.apply(ConfigApplyPayload(revision = "c2"))
        assertFalse("not managed -> no connectivity key", unmanaged.outcomes.containsKey("connectivity"))
        assertEquals("not managed -> the device keeps its mode", listOf("alwaysOn"), modes)
        assertEquals("c2", store.revision())
    }

    @Test fun `a connectivity mode that can't be set fails and the document is not saved`() = runTest {
        val store = InMemoryConfigStateStore()
        val r = ConfigApplier(fixedToggles(), kiosk(FakeController()), {}, store, setPowerMode = { error("prefs") })
            .apply(ConfigApplyPayload(revision = "c3", connectivity = ConfigConnectivity("adaptive")))
        assertEquals(ConfigOutcome.failed("prefs"), r.outcomes["connectivity"])
        assertFalse(ConfigApplier.succeeded(r))
        assertNull(store.revision())
    }

    @Test fun `after boot the saved connectivity is set again, over a device-level mode`() = runTest {
        val store = InMemoryConfigStateStore(); val modes = mutableListOf<String>()
        store.save(ConfigApplyPayload(revision = "c4", connectivity = ConfigConnectivity("alwaysOn")))
        val r = ConfigApplier(fixedToggles(), kiosk(FakeController()), {}, store, setPowerMode = { modes += it })
            .reapplyPersisted()
        assertEquals(ConfigOutcome.APPLIED, r?.outcomes?.get("connectivity"))
        assertEquals(listOf("alwaysOn"), modes)
    }

    @Test fun `an unknown connectivity mode is unsupported, not set as Battery-saver`() = runTest {
        val store = InMemoryConfigStateStore(); val modes = mutableListOf<String>()
        val r = ConfigApplier(fixedToggles(), kiosk(FakeController()), {}, store, setPowerMode = { modes += it })
            .apply(ConfigApplyPayload(revision = "c5", connectivity = ConfigConnectivity("turbo")))
        assertEquals(ConfigOutcome.UNSUPPORTED, r.outcomes["connectivity"])
        assertTrue(modes.isEmpty())
        assertEquals("unsupported is final: the document is saved", "c5", store.revision())
    }

    @Test fun `wifi networks are saved through their section, and unsupported where they can't be`() = runTest {
        val store = InMemoryConfigStateStore(); val saved = mutableListOf<String>()
        val networks = object : SavedNetworks {
            override fun canSave() = true
            override fun save(spec: WifiNetworkSpec): String? {
                check(spec.ssid != "Bad") { "refused" }
                saved += spec.ssid
                return null
            }
            override fun find(ssid: String, security: String): List<Int> = emptyList()
            override fun remove(networkId: Int) = Unit
            override fun isOnlyConnection(ssid: String) = false
        }
        val applier = ConfigApplier(fixedToggles(), kiosk(FakeController()), {}, store, savedNetworks = networks)
        val doc = ConfigApplyPayload(revision = "w1", wifiNetworks = listOf(WifiNetworkSpec("Depot", "open")))
        assertEquals(mapOf("wifiNetworks.Depot" to ConfigOutcome.APPLIED), applier.apply(doc).outcomes)
        assertEquals(listOf("Depot"), saved)
        assertEquals("w1", store.revision())

        val omitted = applier.apply(ConfigApplyPayload(revision = "w2"))
        assertEquals("absent = not managed", emptyMap<String, String>(), omitted.outcomes)
        assertEquals(setOf("open:Depot"), store.configWifiNetworks)

        val bad = applier.apply(
            ConfigApplyPayload(revision = "w3", wifiNetworks = listOf(WifiNetworkSpec("Bad", "open"))),
        )
        assertEquals(ConfigOutcome.failed("refused"), bad.outcomes["wifiNetworks.Bad"])
        assertEquals("a failed network keeps the document unsaved", "w2", store.revision())

        val none = applier(fixedToggles(), kiosk(FakeController()), {}, InMemoryConfigStateStore()).apply(doc)
        assertEquals(mapOf("wifiNetworks.Depot" to ConfigOutcome.UNSUPPORTED), none.outcomes)
    }

    private companion object {
        const val FAIL = "fail"
    }
}
