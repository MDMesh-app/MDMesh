package com.mdmesh.core.config

import android.content.ComponentName
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskHomeSwitch
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.testing.FakeAppAccess
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.KioskController
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.policy.AppPermissionOutcome
import com.mdmesh.policy.AppRuntimePermissions
import com.mdmesh.policy.ResolvedToggles
import com.mdmesh.proto.ConfigAppAccess
import com.mdmesh.proto.ConfigAppPermissions
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the app access section and the app permission rules work together, through the real applier. */
class ConfigApplierAppAccessTest {
    private class NoKiosk : KioskController {
        override fun claimHome(homeComponent: ComponentName) = KioskResult.Ok
        override fun enter(homeComponent: ComponentName, allowedPackages: List<String>, features: Int) = KioskResult.Ok
        override fun exit() = KioskResult.Ok
        override fun isLocked(context: android.content.Context) = false
        override fun allowedPackages(): List<String> = emptyList()
    }
    private object NoHome : KioskHomeSwitch {
        override fun setClaimEnabled(enabled: Boolean) = Unit
        override fun showLauncher() = Unit
        override fun showOemHome() = Unit
    }

    private fun kiosk() = KioskApplier(NoKiosk(), InMemoryKioskStateStore(), NoHome, ComponentName("a", "b")) { false }

    private fun applier(
        store: InMemoryConfigStateStore = InMemoryConfigStateStore(),
        appPermissions: AppRuntimePermissions,
    ) = ConfigApplier(fixedToggles(), kiosk(), {}, store, appPermissions = appPermissions)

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

    /** Answers as a device does for an app [access] hides; records each state with whether the app was hidden. */
    private class VisibleAppPermissions(private val access: FakeAppAccess) : AppRuntimePermissions {
        val calls = mutableListOf<String>()
        override fun set(packageName: String, permission: String, state: String): AppPermissionOutcome {
            val hidden = access.isHidden(packageName)
            calls += "$state ${if (hidden) "hidden" else "shown"}"
            return if (hidden) AppPermissionOutcome.Hidden else AppPermissionOutcome.Applied
        }
    }

    private val denyCamera = ConfigApplyPayload(
        revision = "p1",
        appPermissions = listOf(ConfigAppPermissions("org.example", mapOf("android.permission.CAMERA" to "deny"))),
    )

    private val hide = denyCamera.copy(appAccess = listOf(ConfigAppAccess("org.example", ConfigAppAccess.HIDDEN)))

    private val camera = "android.permission.CAMERA"
    private val cameraKey = "appPermissions.org.example.$camera"

    @Test fun `a permission rule for a hidden app is deferred, not failed, and the document is saved`() = runTest {
        val permissions = FakeAppPermissions(AppPermissionOutcome.Hidden).apply { installed += "org.example" }
        val store = InMemoryConfigStateStore()
        val result = applier(store, permissions).apply(denyCamera)
        assertEquals(ConfigOutcome.deferred("app is hidden"), result.outcomes[cameraKey])
        assertTrue(ConfigApplier.succeeded(result))
        assertEquals("p1", store.revision())
    }

    /** The app access section runs before the permission rules, so an app is shown again before its rules run. */
    @Test fun `a permission rule is applied in the same pass that shows the app again`() = runTest {
        val access = FakeAppAccess().apply { installed += "org.example" }
        val permissions = VisibleAppPermissions(access)
        val store = InMemoryConfigStateStore()
        val a = ConfigApplier(fixedToggles(), kiosk(), {}, store, appAccess = access, appPermissions = permissions)

        val first = a.apply(hide)
        assertEquals(ConfigOutcome.APPLIED, first.outcomes["appAccess.org.example"])
        assertEquals(ConfigOutcome.deferred("app is hidden"), first.outcomes[cameraKey])
        assertTrue(ConfigApplier.succeeded(first))

        val shown = a.apply(denyCamera.copy(revision = "p2"))
        assertEquals(ConfigOutcome.APPLIED, shown.outcomes[cameraKey])
        assertEquals(listOf("deny hidden", "deny shown"), permissions.calls)
        assertEquals(emptySet<String>(), access.hidden)
    }

    @Test fun `a recheck after the kiosk ends hides the app, and one after it starts lets its rules apply`() = runTest {
        val access = FakeAppAccess().apply { installed += "org.example" }
        var kept = emptyMap<String, String>()
        val permissions = VisibleAppPermissions(access)
        val a = ConfigApplier(
            fixedToggles(), kiosk(), {}, InMemoryConfigStateStore(),
            appAccess = access, protectedApps = { kept }, appPermissions = permissions,
        )
        a.apply(hide)
        assertEquals(setOf("org.example"), access.hidden)

        kept = mapOf("org.example" to "a kiosk app")
        permissions.calls.clear()
        a.recheckAppAccess()
        assertEquals(emptySet<String>(), access.hidden)
        assertEquals(listOf("deny shown"), permissions.calls) // only after the app is shown

        kept = emptyMap()
        a.recheckAppAccess()
        assertEquals(setOf("org.example"), access.hidden)
    }

    private suspend fun recheckedInKiosk(
        next: ConfigApplyPayload,
        store: InMemoryConfigStateStore,
    ): VisibleAppPermissions {
        val access = FakeAppAccess().apply { installed += "org.example" }
        var kept = emptyMap<String, String>()
        val permissions = VisibleAppPermissions(access)
        val a = ConfigApplier(
            fixedToggles(), kiosk(), {}, store,
            appAccess = access, protectedApps = { kept }, appPermissions = permissions,
        )
        a.apply(denyCamera)
        a.apply(next)
        permissions.calls.clear()
        a.recheckAppAccess() // still hidden
        kept = mapOf("org.example" to "a kiosk app")
        a.recheckAppAccess()
        a.recheckAppAccess()
        return permissions
    }

    @Test fun `a rule dropped while its app was hidden is released once a recheck shows the app`() = runTest {
        val store = InMemoryConfigStateStore()
        val permissions = recheckedInKiosk(hide.copy(revision = "p2", appPermissions = emptyList()), store)
        assertEquals(listOf("default hidden", "default shown"), permissions.calls) // then no longer on record
        assertEquals(emptyList<ConfigAppPermissions>(), store.activeAppPermissions)
        assertEquals("p2", store.revision())
    }

    @Test fun `a recheck releases nothing when the document leaves the permission rules out`() = runTest {
        val store = InMemoryConfigStateStore()
        val permissions = recheckedInKiosk(hide.copy(revision = "p2", appPermissions = null), store)
        assertEquals(emptyList<String>(), permissions.calls)
        assertEquals(denyCamera.appPermissions, store.activeAppPermissions)
    }
}
