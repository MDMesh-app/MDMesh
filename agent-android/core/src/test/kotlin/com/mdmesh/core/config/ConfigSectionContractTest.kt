package com.mdmesh.core.config

import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.AppPermissionOutcome
import com.mdmesh.policy.AppRuntimePermissions
import com.mdmesh.proto.ConfigAppPermissions
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigConnectivity
import com.mdmesh.proto.ConfigLocation
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.DeviceAction
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** What every configuration section does the same way: set, release, report and record. */
class ConfigSectionContractTest {

    /** Grants every rule, fails the pairs in [failing]; records each call as `package/permission=state`. */
    private class Permissions(val failing: MutableSet<String> = mutableSetOf()) : AppRuntimePermissions {
        val calls = mutableListOf<String>()
        override fun set(packageName: String, permission: String, state: String): AppPermissionOutcome {
            calls += "$packageName/$permission=$state"
            return if ("$packageName/$permission" in failing) AppPermissionOutcome.Failed("boom")
            else AppPermissionOutcome.Applied
        }
    }

    private val camera = "android.permission.CAMERA"
    private val mic = "android.permission.RECORD_AUDIO"
    private val sms = "android.permission.READ_SMS"

    private fun rules(vararg permissions: String) =
        listOf(ConfigAppPermissions("org.example", permissions.associateWith { AppRuntimePermissions.GRANT }))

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
        val store = InMemoryConfigStateStore()
        val permissions = Permissions()
        val a = ConfigApplier(fixedToggles(), noKiosk(), {}, store, setPowerMode = {}, appPermissions = permissions)
        a.apply(ConfigApplyPayload(revision = "p1", appPermissions = rules(camera, mic, sms)))
        assertEquals(rules(camera, mic, sms), store.activeAppPermissions)

        permissions.failing += "org.example/$mic"
        a.apply(ConfigApplyPayload(revision = "p2", appPermissions = rules(camera)))
        // Desired plus failed releases: sms, released just now, leaves it; mic, whose release failed, stays.
        assertEquals(rules(camera, mic), store.activeAppPermissions)
    }
}
