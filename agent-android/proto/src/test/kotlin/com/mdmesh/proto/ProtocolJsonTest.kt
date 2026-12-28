package com.mdmesh.proto

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolJsonTest {

    private val json = ProtocolJson.json

    @Test
    fun `eventsAccepted is null from servers before protocol 1_12`() {
        fun decode(raw: String) = ProtocolJson.json.decodeFromString(AgentCheckInResponse.serializer(), raw)
        assertNull(decode("""{"protocolVersion":"1.11","commands":[],"resultsAccepted":0}""").eventsAccepted)
        assertEquals(7, decode("""{"protocolVersion":"1.12","commands":[],"eventsAccepted":7}""").eventsAccepted)
    }

    @Test
    fun `a check-in says which protocol the agent speaks`() {
        // The server keeps a check-in retryable for an agent that can't take a partial eventsAccepted (before 1.12):
        // it knows this one can only from the version it sends, though encodeDefaults is off.
        val encoded = json.encodeToString(
            AgentCheckInRequest.serializer(),
            AgentCheckInRequest(deviceId = "d", capabilities = Capabilities()),
        )
        assertTrue(encoded, "\"protocolVersion\":\"${ProtocolJson.PROTOCOL_VERSION}\"" in encoded)
    }

    @Test
    fun `ignores unknown keys for forward compatibility`() {
        val payload = """
            {
              "protocolVersion": "1.0",
              "commandId": "abc",
              "issuedAt": "2026-01-01T00:00:00Z",
              "type": "device.lock",
              "futureField": { "added": "by a newer server" }
            }
        """.trimIndent()

        val command = json.decodeFromString(CommandEnvelope.serializer(), payload)

        assertEquals("device.lock", command.type)
        assertEquals("abc", command.commandId)
    }

    @Test
    fun `omits null and default fields when encoding`() {
        val command = CommandEnvelope(
            commandId = "id-1",
            issuedAt = "2026-01-01T00:00:00Z",
            type = "config.sync",
        )

        val encoded = json.encodeToString(CommandEnvelope.serializer(), command)

        // explicitNulls=false + encodeDefaults=false -> these are absent.
        assertTrue("ttlSeconds" !in encoded)
        assertTrue("requiresCapability" !in encoded)
        assertTrue("payload" !in encoded)
    }

    @Test
    fun `kioskWaitsFor is sent only when set (protocol 1_13)`() {
        val state = DynamicState(
            batteryPct = 80, batteryHealth = "good", batteryTempC = 30.0, batteryVoltageMv = 4000,
            chargingSource = "none", freeStorageBytes = 1, freeRamBytes = 1, networkType = "none", screenOn = true,
            locked = false, kioskActive = false, uptimeMs = 1, lastBootAt = 0,
        )

        assertTrue("kioskWaitsFor" !in json.encodeToString(DynamicState.serializer(), state))
        val waiting = json.encodeToString(DynamicState.serializer(), state.copy(kioskWaitsFor = "setupWizard"))
        assertTrue("\"kioskWaitsFor\":\"setupWizard\"" in waiting)
    }

    @Test
    fun `additive network telemetry fields are omitted when absent and round-trip when set (protocol 1_13)`() {
        val bareIdentity = json.encodeToString(IdentityInfo.serializer(), IdentityInfo())
        assertTrue("wifiMac" !in bareIdentity)

        val withMac = IdentityInfo(wifiMac = "a4:5e:60:c1:22:33")
        val encodedIdentity = json.encodeToString(IdentityInfo.serializer(), withMac)
        assertTrue("\"wifiMac\":\"a4:5e:60:c1:22:33\"" in encodedIdentity)
        assertEquals(withMac, json.decodeFromString(IdentityInfo.serializer(), encodedIdentity))

        val bareDynamic = DynamicState(
            batteryPct = 80, batteryHealth = "good", batteryTempC = 30.0, batteryVoltageMv = 4000,
            chargingSource = "none", freeStorageBytes = 1, freeRamBytes = 1, networkType = "wifi", screenOn = true,
            locked = false, kioskActive = false, uptimeMs = 1, lastBootAt = 0,
        )
        val encodedBare = json.encodeToString(DynamicState.serializer(), bareDynamic)
        for (field in listOf(
            "wifiRandomizedMac", "wifiMacRandomization", "wifiFrequencyMhz", "wifiStandard",
            "wifiSecurityType", "ipv6Address", "gateway", "dnsServers", "vpnActive", "cellularNetworkType",
        )) {
            assertTrue("$field should be omitted when null", field !in encodedBare)
        }

        val rich = bareDynamic.copy(
            wifiRandomizedMac = "da:a1:19:44:55:66",
            wifiMacRandomization = "persistent",
            wifiFrequencyMhz = 5180,
            wifiStandard = "11ax",
            wifiSecurityType = "wpa3Sae",
            ipv6Address = "2001:db8::51",
            gateway = "10.20.4.1",
            dnsServers = listOf("10.20.0.10", "10.20.0.11"),
            vpnActive = true,
        )
        val encodedRich = json.encodeToString(DynamicState.serializer(), rich)
        assertEquals(rich, json.decodeFromString(DynamicState.serializer(), encodedRich))
    }

    @Test
    fun `command status serializes with registry names`() {
        val result = CommandResult(
            commandId = "id-1",
            status = CommandStatus.UNSUPPORTED,
            completedAt = "2026-01-01T00:00:00Z",
        )

        val encoded = json.encodeToString(CommandResult.serializer(), result)

        assertTrue("\"status\":\"unsupported\"" in encoded)
    }

    @Test
    fun `payload survives round trip as json object`() {
        val command = CommandEnvelope(
            commandId = "id-1",
            issuedAt = "2026-01-01T00:00:00Z",
            type = "policy.apply",
            payload = buildJsonObject {
                put("policy", "wifi")
                put("value", false)
            },
        )

        val encoded = json.encodeToString(CommandEnvelope.serializer(), command)
        val decoded = json.decodeFromString(CommandEnvelope.serializer(), encoded)

        assertEquals(command, decoded)
        assertNull(decoded.ttlSeconds)
    }
}
