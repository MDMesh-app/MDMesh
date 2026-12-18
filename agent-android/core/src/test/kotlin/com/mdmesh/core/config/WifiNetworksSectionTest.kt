package com.mdmesh.core.config

import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.WifiNetworks
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.ConfigWifiNetwork
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Wi-Fi networks section: what it sets, removes, leaves alone, and what it never keeps or reports. */
class WifiNetworksSectionTest {
    /** The device's networks; [theirs] were added by a person, [connected] is the one the device is on. */
    private class Device : WifiNetworks {
        val ours = mutableMapOf<String, String>()
        val theirs = mutableSetOf("Home")
        var connected: String? = null
        val calls = mutableListOf<String>()
        var failing = false
        override fun set(ssid: String, security: String, password: String?, hidden: Boolean): PolicyOutcome {
            calls += "set $ssid"
            if (failing) return PolicyOutcome.Failed("boom")
            ours[ssid] = "$security/$password/$hidden"
            return PolicyOutcome.Applied
        }
        override fun isConfigured(ssid: String) = ssid in ours || ssid in theirs
        override fun remove(ssid: String): PolicyOutcome {
            calls += "remove $ssid"
            if (ssid == connected) return PolicyOutcome.Deferred(WifiNetworks.IN_USE)
            ours.remove(ssid)
            return PolicyOutcome.Applied
        }
    }

    private val store = InMemoryConfigStateStore()
    private val device = Device()
    private val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, wifiNetworks = device)

    private fun net(ssid: String, password: String? = "correct-horse", security: String = "wpa2") =
        ConfigWifiNetwork(ssid, security, password)

    private suspend fun apply(revision: String, vararg nets: ConfigWifiNetwork) =
        applier.apply(ConfigApplyPayload(revision = revision, wifiNetworks = nets.toList()))

    @Test fun `a network is added, and not set again while it is unchanged`() = runTest {
        val r = apply("w1", net("Warehouse-5G"))
        assertEquals(ConfigOutcome.APPLIED, r.outcomes["wifiNetworks.Warehouse-5G"])
        assertEquals(listOf("set Warehouse-5G"), device.calls)
        device.calls.clear()
        apply("w2", net("Warehouse-5G"))
        assertEquals(emptyList<String>(), device.calls)
    }

    @Test fun `a changed password is set again, and one the user removed comes back`() = runTest {
        apply("w1", net("Warehouse-5G"))
        device.calls.clear()
        apply("w2", net("Warehouse-5G", "another-secret"))
        assertEquals(listOf("set Warehouse-5G"), device.calls)
        device.ours.clear()
        device.calls.clear()
        apply("w3", net("Warehouse-5G", "another-secret"))
        assertEquals(listOf("set Warehouse-5G"), device.calls)
    }

    @Test fun `a failed network is tried again at the next document`() = runTest {
        device.failing = true
        assertTrue(ConfigOutcome.isFailed(apply("w1", net("Net")).outcomes.getValue("wifiNetworks.Net")))
        device.failing = false
        device.calls.clear()
        assertEquals(ConfigOutcome.APPLIED, apply("w2", net("Net")).outcomes.getValue("wifiNetworks.Net"))
        assertEquals(listOf("set Net"), device.calls)
    }

    @Test fun `a network Android refused is not recorded, so it is never removed later`() = runTest {
        device.failing = true
        apply("w1", net("Theirs"))
        assertEquals(emptySet<String>(), store.activeWifiNetworks.keys)
        device.failing = false
        device.calls.clear()
        apply("w2")
        assertEquals(emptyList<String>(), device.calls)
    }

    @Test fun `a network the document drops is removed, and one a person added is never touched`() = runTest {
        apply("w1", net("Old-Site"), net("Home"))
        assertEquals(setOf("Old-Site", "Home"), store.activeWifiNetworks.keys)
        device.calls.clear()
        apply("w2", net("New-Site"))
        assertEquals(listOf("set New-Site", "remove Old-Site", "remove Home"), device.calls)
        assertEquals(setOf("New-Site"), store.activeWifiNetworks.keys)

        apply("w3")
        assertEquals(emptySet<String>(), store.activeWifiNetworks.keys)
    }

    @Test fun `a person's network is not removed by an empty list`() = runTest {
        apply("w1", net("Warehouse-5G"))
        device.calls.clear()
        val r = apply("w2")
        assertEquals(listOf("remove Warehouse-5G"), device.calls)
        assertTrue(device.theirs.contains("Home"))
        assertTrue(ConfigApplier.succeeded(r))
    }

    @Test fun `an omitted section leaves every network alone`() = runTest {
        apply("w1", net("Warehouse-5G"))
        device.calls.clear()
        val r = applier.apply(ConfigApplyPayload(revision = "w2"))
        assertEquals(emptyList<String>(), device.calls)
        assertEquals(setOf("Warehouse-5G"), store.activeWifiNetworks.keys)
        assertEquals(emptyMap<String, String>(), r.outcomes)
    }

    @Test fun `the connected network is only deferred and kept, and goes once the device is off it`() = runTest {
        apply("w1", net("Old-Site"), net("New-Site"))
        device.connected = "Old-Site"
        val r = apply("w2", net("New-Site"))
        val held = ConfigOutcome.deferred(WifiNetworks.IN_USE)
        assertEquals(held, r.outcomes["wifiNetworks.Old-Site"])
        assertTrue(ConfigApplier.succeeded(r))
        assertEquals(setOf("Old-Site", "New-Site"), store.activeWifiNetworks.keys)
        assertEquals(ConfigStateStoreStale, store.revision())

        device.connected = "New-Site"
        val later = apply("w3", net("New-Site"))
        assertEquals(emptyMap<String, String>(), later.outcomes - "wifiNetworks.New-Site")
        assertFalse(device.ours.containsKey("Old-Site"))
        assertEquals(setOf("New-Site"), store.activeWifiNetworks.keys)
        assertEquals("w3", store.revision())
    }

    @Test fun `a password never reaches an outcome or the record`() = runTest {
        val r = apply("w1", net("Warehouse-5G", "correct-horse"))
        assertFalse(r.toString().contains("correct-horse"))
        assertFalse(store.activeWifiNetworks.toString().contains("correct-horse"))
    }

    private companion object {
        val ConfigStateStoreStale = com.mdmesh.core.store.ConfigStateStore.STALE_REVISION
    }
}
