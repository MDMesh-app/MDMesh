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

    private val denyCamera = ConfigApplyPayload(
        revision = "p1",
        appPermissions = listOf(ConfigAppPermissions("org.example", mapOf("android.permission.CAMERA" to "deny"))),
    )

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
        val calls = mutableListOf<String>()
        val permissions = object : AppRuntimePermissions {
            override fun set(packageName: String, permission: String, state: String): AppPermissionOutcome {
                calls += "$state ${if (access.isHidden(packageName)) "hidden" else "shown"}"
                return if (access.isHidden(packageName)) AppPermissionOutcome.Hidden else AppPermissionOutcome.Applied
            }
        }
        val store = InMemoryConfigStateStore()
        val a = ConfigApplier(fixedToggles(), kiosk(), {}, store, appAccess = access, appPermissions = permissions)
        val hide = denyCamera.copy(appAccess = listOf(ConfigAppAccess("org.example", ConfigAppAccess.HIDDEN)))

        val first = a.apply(hide)
        assertEquals(ConfigOutcome.APPLIED, first.outcomes["appAccess.org.example"])
        assertEquals(ConfigOutcome.deferred("app is hidden"), first.outcomes[cameraKey])
        assertTrue(ConfigApplier.succeeded(first))

        val shown = a.apply(denyCamera.copy(revision = "p2"))
        assertEquals(ConfigOutcome.APPLIED, shown.outcomes[cameraKey])
        assertEquals(listOf("deny hidden", "deny shown"), calls)
        assertEquals(emptySet<String>(), access.hidden)
    }

    @Test fun `a recheck after the kiosk ends hides the app, and one after it starts lets its rules apply`() = runTest {
        val access = FakeAppAccess().apply { installed += "org.example" }
        var kept = emptyMap<String, String>()
        val permissions = FakeAppPermissions().apply { installed += "org.example" }
        permissions.answer = AppPermissionOutcome.Hidden
        val a = ConfigApplier(
            fixedToggles(), kiosk(), {}, InMemoryConfigStateStore(),
            appAccess = access, protectedApps = { kept }, appPermissions = permissions,
        )
        a.apply(denyCamera.copy(appAccess = listOf(ConfigAppAccess("org.example", ConfigAppAccess.HIDDEN))))
        assertEquals(setOf("org.example"), access.hidden)

        kept = mapOf("org.example" to "a kiosk app")
        permissions.answer = AppPermissionOutcome.Applied // the app is shown now, so its rule goes through
        permissions.calls.clear()
        a.recheckAppAccess()
        assertEquals(emptySet<String>(), access.hidden)
        assertEquals(listOf(Triple("org.example", camera, "deny")), permissions.calls)

        kept = emptyMap()
        a.recheckAppAccess()
        assertEquals(setOf("org.example"), access.hidden)
    }
}
