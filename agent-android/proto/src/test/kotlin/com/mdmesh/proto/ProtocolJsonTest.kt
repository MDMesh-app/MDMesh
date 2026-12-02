package com.mdmesh.proto

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `moreCommands is false when an older server omits it`() {
        fun decode(raw: String) = ProtocolJson.json.decodeFromString(AgentCheckInResponse.serializer(), raw)
        assertFalse(decode("""{"protocolVersion":"1.12","commands":[]}""").moreCommands)
        assertTrue(decode("""{"protocolVersion":"1.13","commands":[],"moreCommands":true}""").moreCommands)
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
        assertTrue(encoded, "\"appInstallWindow\":2" in encoded)
        assertFalse(encoded, "\"resultOnly\"" in encoded)
    }

    @Test
    fun `result-only check-in explicitly asks the server not to deliver commands`() {
        val encoded = json.encodeToString(
            AgentCheckInRequest.serializer(),
            AgentCheckInRequest(deviceId = "d", capabilities = Capabilities(), resultOnly = true),
        )
        assertTrue(encoded, "\"resultOnly\":true" in encoded)
        assertTrue(encoded, "\"appInstallWindow\":2" in encoded)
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
