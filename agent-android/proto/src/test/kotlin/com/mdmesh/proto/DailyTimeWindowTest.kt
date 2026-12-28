package com.mdmesh.proto

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Verifies [DailyTimeWindow] against `proto/vectors/daily-time-window.json`. */
class DailyTimeWindowTest {

    private val strictJson: Json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = false
    }

    private fun loadVectors(): JsonObject {
        val path = "proto/vectors/daily-time-window.json"
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, path).isFile }
        return Json.parseToJsonElement(File(root, path).readText()).jsonObject
    }

    private fun isValidStrictElement(element: JsonElement): Boolean {
        val obj = element as? JsonObject
        val primitivesValid = obj != null &&
            isUnquotedPrimitive(obj["startMinute"]) &&
            isUnquotedPrimitive(obj["endMinute"]) &&
            hasValidRawDays(obj["days"])
        return primitivesValid && try {
            strictJson.decodeFromJsonElement(DailyTimeWindow.serializer(), element).isValid()
        } catch (_: SerializationException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private fun isUnquotedPrimitive(element: JsonElement?): Boolean =
        element is JsonPrimitive && !element.isString

    private fun hasValidRawDays(element: JsonElement?): Boolean =
        element == null || element is JsonNull || (
            element is JsonArray && element.all { isUnquotedPrimitive(it) }
            )

    @Test
    fun `valid vectors decode and pass isValid`() {
        val valid = loadVectors().getValue("valid").jsonArray
        assertTrue(valid.isNotEmpty())
        for (entry in valid) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val input = obj.getValue("input")
            val fromProtocol = ProtocolJson.json.decodeFromJsonElement(DailyTimeWindow.serializer(), input)
            val fromStrict = strictJson.decodeFromJsonElement(DailyTimeWindow.serializer(), input)
            assertEquals(name, fromStrict, fromProtocol)
            assertTrue("$name should be valid", fromProtocol.isValid())
        }
    }

    @Test
    fun `invalid vectors are rejected`() {
        val invalid = loadVectors().getValue("invalid").jsonArray
        assertTrue(invalid.isNotEmpty())
        for (entry in invalid) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val input = obj.getValue("input")
            assertFalse("$name should be invalid", isValidStrictElement(input))
        }
    }

    @Test
    fun `contains vectors match expected`() {
        val cases = loadVectors().getValue("contains").jsonArray
        assertTrue(cases.isNotEmpty())
        for (entry in cases) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val window = ProtocolJson.json.decodeFromJsonElement(
                DailyTimeWindow.serializer(),
                obj.getValue("window"),
            )
            val day = obj.getValue("day").jsonPrimitive.int
            val minute = obj.getValue("minute").jsonPrimitive.int
            val expected = obj.getValue("expected").jsonPrimitive.boolean
            assertEquals(name, expected, window.contains(day, minute))
        }
    }

    @Test
    fun `contains returns false on invalid window instances`() {
        assertFalse(DailyTimeWindow(60, 60).contains(1, 60))
        assertFalse(DailyTimeWindow(60, 120, emptyList()).contains(1, 90))
        assertFalse(DailyTimeWindow(60, 120, listOf(1, 1)).contains(1, 90))
    }
}
