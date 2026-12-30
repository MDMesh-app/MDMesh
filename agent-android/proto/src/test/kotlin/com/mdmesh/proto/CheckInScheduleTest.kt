package com.mdmesh.proto

import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToString
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies [ConfigCheckInSchedule], [CheckInScheduleValidator], [ConfigApplyPayload.checkInSchedule],
 * and [AgentDeviceStateDto] quiet fields against `proto/vectors/checkin-schedule.json`.
 */
class CheckInScheduleTest {

    private val strictJson: Json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = false
    }

    private fun loadVectors(): JsonObject {
        val path = "proto/vectors/checkin-schedule.json"
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, path).isFile }
        return Json.parseToJsonElement(File(root, path).readText()).jsonObject
    }

    private fun decodesValid(json: Json, raw: String): Boolean {
        val decoded = json.decodeFromString(ConfigCheckInSchedule.serializer(), raw)
        return CheckInScheduleValidator.isValid(decoded)
    }

    @Test
    fun `valid vectors decode canonicalize and round-trip inside ConfigApplyPayload`() {
        val valid = loadVectors().getValue("valid").jsonArray
        assertTrue(valid.isNotEmpty())
        for (entry in valid) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val raw = obj.getValue("input").toString()
            val expectedRaw = obj.getValue("expected").toString()

            val fromProtocol = ProtocolJson.json.decodeFromString(ConfigCheckInSchedule.serializer(), raw)
            val fromStrict = strictJson.decodeFromString(ConfigCheckInSchedule.serializer(), raw)
            assertEquals(name, fromStrict, fromProtocol)
            assertTrue("$name should pass validator", CheckInScheduleValidator.isValid(fromProtocol))

            val expected = strictJson.decodeFromString(ConfigCheckInSchedule.serializer(), expectedRaw)
            val canonical = CheckInScheduleValidator.canonicalize(fromProtocol)
            assertNotNull("$name should canonicalize", canonical)
            assertEquals("$name canonical form", expected, canonical)

            val payload = ConfigApplyPayload(revision = "r1", checkInSchedule = canonical)
            val wire = ProtocolJson.json.encodeToString(payload)
            val roundTripped = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), wire)
            assertEquals("$name payload round-trip", canonical, roundTripped.checkInSchedule)
        }
    }

    @Test
    fun `invalid vectors are rejected without throwing and never break enclosing ConfigApplyPayload`() {
        val invalid = loadVectors().getValue("invalid").jsonArray
        assertTrue(invalid.isNotEmpty())
        val forwardCompatUnknownKeyCases = setOf("unknown-top-level-key", "unknown-window-key")
        for (entry in invalid) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val raw = obj.getValue("input").toString()
            assertFalse("$name should be rejected by strict Json", decodesValid(strictJson, raw))
            if (name in forwardCompatUnknownKeyCases) {
                val decoded = ProtocolJson.json.decodeFromString(ConfigCheckInSchedule.serializer(), raw)
                assertTrue(
                    "$name is intentionally tolerated by forward-compatible ProtocolJson",
                    CheckInScheduleValidator.isValid(decoded),
                )
            } else {
                assertFalse("$name should be rejected by ProtocolJson", decodesValid(ProtocolJson.json, raw))
            }

            val enclosing = """{"revision":"r1","policies":{"wifi":true},"checkInSchedule":$raw}"""
            val payload = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), enclosing)
            assertEquals("$name keeps unrelated policies intact", mapOf("wifi" to true), payload.policies)
        }
    }

    @Test
    fun `strict integer parsing rejects zero-fraction float and exponent literals`() {
        val floatLiteral = """{"window":{"days":[1.0],"startMinute":420,"endMinute":480}}"""
        val expLiteral = """{"window":{"days":[1e0],"startMinute":420,"endMinute":480}}"""
        assertFalse(decodesValid(ProtocolJson.json, floatLiteral))
        assertFalse(decodesValid(ProtocolJson.json, expLiteral))
        assertFalse(decodesValid(strictJson, floatLiteral))
        assertFalse(decodesValid(strictJson, expLiteral))
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun `malformed schedule never serializes as valid and non-JSON decoder throws`() {
        val poisoned = ConfigCheckInSchedule(
            window = DailyTimeWindow(60, 120, listOf(1)),
            malformed = true,
        )
        val encoded = ProtocolJson.json.encodeToString(ConfigCheckInSchedule.serializer(), poisoned)
        assertEquals("{}", encoded)
        val decoded = ProtocolJson.json.decodeFromString(ConfigCheckInSchedule.serializer(), encoded)
        assertTrue(decoded.malformed)
        assertNull(decoded.window)
        assertFalse(CheckInScheduleValidator.isValid(decoded))

        val nonJsonDecoder = object : AbstractDecoder() {
            override val serializersModule: SerializersModule = EmptySerializersModule()
            override fun decodeElementIndex(descriptor: SerialDescriptor): Int = 0
        }
        val error = runCatching { ConfigCheckInSchedule.serializer().deserialize(nonJsonDecoder) }.exceptionOrNull()
        assertTrue("Expected SerializationException, got $error", error is SerializationException)
    }

    @Test
    fun `ConfigApplyPayload omits checkInSchedule when null and defaults absent field to null`() {
        val absent = ProtocolJson.json.decodeFromString(
            ConfigApplyPayload.serializer(),
            """{"revision":"r1"}""",
        )
        assertNull(absent.checkInSchedule)
        val encoded = ProtocolJson.json.encodeToString(ConfigApplyPayload(revision = "r1"))
        assertFalse(encoded.contains("checkInSchedule"))
    }

    @Test
    fun `AgentDeviceStateDto omits quiet fields when null and round-trips when set`() {
        val unscheduled = AgentDeviceStateDto(
            battery = 80,
            charging = true,
            locked = false,
            kioskActive = false,
            androidRelease = "14",
            lastBootAt = 1_700_000_000_000L,
        )
        val unscheduledJson = ProtocolJson.json.encodeToString(unscheduled)
        assertFalse(unscheduledJson.contains("quietInSec"))
        assertFalse(unscheduledJson.contains("quietForSec"))

        val scheduled = unscheduled.copy(quietInSec = 20_700L, quietForSec = 76_530L)
        val scheduledJson = ProtocolJson.json.encodeToString(scheduled)
        assertTrue(scheduledJson.contains("\"quietInSec\":20700"))
        assertTrue(scheduledJson.contains("\"quietForSec\":76530"))
        val decoded = ProtocolJson.json.decodeFromString(AgentDeviceStateDto.serializer(), scheduledJson)
        assertEquals(20_700L, decoded.quietInSec)
        assertEquals(76_530L, decoded.quietForSec)
    }

    @Test
    fun `connectivitySchedule capability is not advertised in PR 1`() {
        assertFalse(
            "PR 1 must not advertise connectivitySchedule before PR 2 enforcement lands",
            DeviceAction.CONNECTIVITY_SCHEDULE_KEY in DeviceAction.ADVERTISED_KEYS,
        )
    }
}
