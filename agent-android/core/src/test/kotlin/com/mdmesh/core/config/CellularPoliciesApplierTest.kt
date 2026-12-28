package com.mdmesh.core.config

import android.content.ComponentName
import android.content.Context
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskHomeSwitch
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.testing.FakeRestrictionAccess
import com.mdmesh.kiosk.KioskController
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.policy.ResolvedToggles
import com.mdmesh.policy.UserRestrictionToggle
import com.mdmesh.policy.UserRestrictions
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** End-to-end [ConfigApplier] tests for the 8 cellular and connectivity [UserRestrictionToggle] policies. */
class CellularPoliciesApplierTest {

    private object NoOpController : KioskController {
        override fun claimHome(homeComponent: ComponentName) = KioskResult.Ok
        override fun enter(homeComponent: ComponentName, allowedPackages: List<String>, features: Int) = KioskResult.Ok
        override fun exit() = KioskResult.Ok
        override fun isLocked(context: Context) = false
        override fun allowedPackages(): List<String> = emptyList()
    }

    private object NoOpHome : KioskHomeSwitch {
        override fun setClaimEnabled(enabled: Boolean) = Unit
        override fun showLauncher() = Unit
        override fun showOemHome() = Unit
    }

    private fun newApplier(toggles: () -> ResolvedToggles) = ConfigApplier(
        toggles = toggles,
        kiosk = KioskApplier(NoOpController, InMemoryKioskStateStore(), NoOpHome, ComponentName("a", "b")) { false },
        setLocationMode = {},
        store = InMemoryConfigStateStore(),
    )

    @Test
    fun `all 8 cellular policies apply, allow, and release on omit`() = runTest {
        val access = FakeRestrictionAccess()
        val allToggles = KEYS.associateWith {
            requireNotNull(UserRestrictionToggle.create(it, access, sdkInt = 34))
        }
        val applier = newApplier { ResolvedToggles(allToggles) }

        val blockDoc = ConfigApplyPayload(revision = "cell-1", policies = KEYS.associateWith { false })
        val blocked = applier.apply(blockDoc)
        assertTrue(ConfigApplier.succeeded(blocked))
        for (key in KEYS) {
            assertEquals(ConfigOutcome.APPLIED, blocked.outcomes["policies.$key"])
        }
        assertEquals(ALL_RESTRICTIONS, access.held)

        val allowDoc = ConfigApplyPayload(revision = "cell-2", policies = KEYS.associateWith { true })
        val allowed = applier.apply(allowDoc)
        assertTrue(ConfigApplier.succeeded(allowed))
        assertEquals(emptySet<String>(), access.held)

        applier.apply(ConfigApplyPayload(revision = "cell-3", policies = KEYS.associateWith { false }))
        assertEquals(ALL_RESTRICTIONS, access.held)

        val released = applier.apply(ConfigApplyPayload(revision = "cell-4"))
        assertTrue(ConfigApplier.succeeded(released))
        assertEquals(emptySet<String>(), access.held)
    }

    @Test
    fun `below min API airplaneMode and bluetoothSharing report unsupported while floor keys apply`() = runTest {
        val access = FakeRestrictionAccess()
        val api25Toggles = KEYS.mapNotNull { key ->
            UserRestrictionToggle.create(key, access, sdkInt = 25)?.let { key to it }
        }.toMap()
        val result = newApplier { ResolvedToggles(api25Toggles) }.apply(
            ConfigApplyPayload(
                revision = "cell-25",
                policies = mapOf("mobileNetworks" to false, "airplaneMode" to false, "bluetoothSharing" to false),
            ),
        )
        assertEquals(ConfigOutcome.APPLIED, result.outcomes["policies.mobileNetworks"])
        assertEquals(ConfigOutcome.UNSUPPORTED, result.outcomes["policies.airplaneMode"])
        assertEquals(ConfigOutcome.UNSUPPORTED, result.outcomes["policies.bluetoothSharing"])
        assertEquals(setOf(UserRestrictions.DISALLOW_CONFIG_MOBILE_NETWORKS), access.held)

        val api27Access = FakeRestrictionAccess()
        val api27Toggles = KEYS.mapNotNull { key ->
            UserRestrictionToggle.create(key, api27Access, sdkInt = 27)?.let { key to it }
        }.toMap()
        val api27Result = newApplier { ResolvedToggles(api27Toggles) }.apply(
            ConfigApplyPayload(
                revision = "cell-27",
                policies = mapOf("airplaneMode" to false, "bluetoothSharing" to false),
            ),
        )
        assertEquals(ConfigOutcome.UNSUPPORTED, api27Result.outcomes["policies.airplaneMode"])
        assertEquals(ConfigOutcome.APPLIED, api27Result.outcomes["policies.bluetoothSharing"])
        assertEquals(setOf(UserRestrictions.DISALLOW_BLUETOOTH_SHARING), api27Access.held)
    }

    private companion object {
        val KEYS = listOf(
            "mobileNetworks", "dataRoaming", "airplaneMode", "tethering",
            "outgoingCalls", "sms", "networkReset", "bluetoothSharing",
        )
        val ALL_RESTRICTIONS = KEYS.flatMap { UserRestrictions.forKey(it)!! }.toSet()
    }
}
