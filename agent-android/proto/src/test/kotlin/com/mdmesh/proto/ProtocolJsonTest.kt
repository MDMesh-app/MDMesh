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
    fun `prefetch is optional and must be acknowledged by the server`() {
        val request = AgentCheckInRequest(deviceId = "d", capabilities = Capabilities())
        assertTrue("appInstallWindow" !in json.encodeToString(AgentCheckInRequest.serializer(), request))
        val encoded = json.encodeToString(AgentCheckInRequest.serializer(), request.copy(appInstallWindow = 2))
        assertTrue(encoded, "\"appInstallWindow\":2" in encoded)
        assertNull(json.decodeFromString(AgentCheckInResponse.serializer(), """{"commands":[]}""").appInstallWindow)
        val negotiated = """{"commands":[],"appInstallWindow":2}"""
        assertEquals(2, json.decodeFromString(AgentCheckInResponse.serializer(), negotiated).appInstallWindow)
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
