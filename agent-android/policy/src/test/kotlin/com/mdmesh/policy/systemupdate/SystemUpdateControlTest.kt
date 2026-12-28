package com.mdmesh.policy.systemupdate

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.proto.ConfigFreezePeriod
import com.mdmesh.proto.ConfigSystemUpdate
import com.mdmesh.proto.ProtocolJson
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SystemUpdateControlTest {

    private val strictJson: Json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = false
    }

    private fun loadVectors(): JsonObject {
        val path = "proto/vectors/system-update-policy.json"
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, path).isFile }
        return Json.parseToJsonElement(File(root, path).readText()).jsonObject
    }

    private fun decodesValid(json: Json, raw: String): Boolean = try {
        val decoded = json.decodeFromString(ConfigSystemUpdate.serializer(), raw)
        SystemUpdateValidator.validate(decoded) is SystemUpdateValidator.Result.Valid
    } catch (_: SerializationException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    private class FakePlatform(
        override var sdkInt: Int = 34,
        var deviceOwner: Boolean = true,
    ) : SystemUpdatePlatform {
        val applyCalls = mutableListOf<SystemUpdateSnapshot>()
        var clearCalls = 0
        var stored: SystemUpdateSnapshot? = null
        var nextApplyOutcome: PolicyOutcome = PolicyOutcome.Applied
        var nextClearOutcome: PolicyOutcome = PolicyOutcome.Applied
        var readResultOverride: Result<SystemUpdateSnapshot?>? = null
        var reorderFreezePeriodsOnRead = false
        var projectLeapDayOnRead = false

        override fun isDeviceOwner(): Boolean = deviceOwner

        override fun apply(
            policy: String,
            windowStart: Int?,
            windowEnd: Int?,
            freezePeriods: List<ConfigFreezePeriod>,
        ): PolicyOutcome {
            val snap = SystemUpdateSnapshot(policy, windowStart, windowEnd, freezePeriods)
            applyCalls += snap
            if (nextApplyOutcome == PolicyOutcome.Applied) {
                stored = snap
            }
            return nextApplyOutcome
        }

        override fun clear(): PolicyOutcome {
            clearCalls++
            if (nextClearOutcome == PolicyOutcome.Applied) {
                stored = null
            }
            return nextClearOutcome
        }

        override fun read(): Result<SystemUpdateSnapshot?> = readResultOverride ?: Result.success(
            stored?.let { current ->
                var periods = current.freezePeriods
                if (projectLeapDayOnRead) {
                    periods = periods.map { fp ->
                        ConfigFreezePeriod(
                            start = if (fp.start == "02-29") "02-28" else fp.start,
                            end = if (fp.end == "02-29") "02-28" else fp.end,
                        )
                    }
                }
                if (reorderFreezePeriodsOnRead) {
                    periods = periods.reversed()
                }
                current.copy(freezePeriods = periods)
            },
        )
    }

    @Test
    fun `shared valid vectors decode, validate, and apply`() {
        val valid = loadVectors().getValue("valid").jsonArray
        assertTrue(valid.isNotEmpty())
        val platform = FakePlatform(sdkInt = 34)
        val control = DpmSystemUpdateControl(platform)
        for (entry in valid) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val raw = obj.getValue("input").toString()
            val fromProtocol = ProtocolJson.json.decodeFromString(ConfigSystemUpdate.serializer(), raw)
            val fromStrict = strictJson.decodeFromString(ConfigSystemUpdate.serializer(), raw)
            assertEquals(name, fromStrict, fromProtocol)
            assertTrue(
                "$name should validate",
                SystemUpdateValidator.validate(fromProtocol) is SystemUpdateValidator.Result.Valid,
            )
            assertEquals("$name should apply", PolicyOutcome.Applied, control.apply(fromProtocol))
        }
    }

    @Test
    fun `shared invalid vectors are rejected by strict json and SystemUpdateValidator`() {
        val invalid = loadVectors().getValue("invalid").jsonArray
        assertTrue(invalid.isNotEmpty())
        val platform = FakePlatform(sdkInt = 34)
        val control = DpmSystemUpdateControl(platform)
        for (entry in invalid) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val raw = obj.getValue("input").toString()
            assertFalse("$name should be rejected by strict Json", decodesValid(strictJson, raw))
            if (name == "unknown-top-level-key" || name == "freeze-item-unknown-key") {
                // Forward-compatible ProtocolJson intentionally ignores unknown fields on wire decode.
                assertTrue("$name ignored by forward-compatible ProtocolJson", decodesValid(ProtocolJson.json, raw))
            } else {
                assertFalse("$name should be rejected by ProtocolJson", decodesValid(ProtocolJson.json, raw))
                // If it decodes as a ConfigSystemUpdate, DpmSystemUpdateControl must refuse without writing.
                val decoded = runCatching {
                    ProtocolJson.json.decodeFromString(ConfigSystemUpdate.serializer(), raw)
                }.getOrNull()
                if (decoded != null) {
                    val outcome = control.apply(decoded)
                    assertTrue("$name must not apply (was $outcome)", outcome != PolicyOutcome.Applied)
                }
            }
        }
        assertTrue("invalid vectors must never invoke platform.apply", platform.applyCalls.isEmpty())
    }

    @Test
    fun `isSupported requires Device Owner and API 24+`() {
        assertTrue(DpmSystemUpdateControl(FakePlatform(sdkInt = 24, deviceOwner = true)).isSupported())
        assertFalse(DpmSystemUpdateControl(FakePlatform(sdkInt = 23, deviceOwner = true)).isSupported())
        assertFalse(DpmSystemUpdateControl(FakePlatform(sdkInt = 34, deviceOwner = false)).isSupported())
    }

    @Test
    fun `applies automatic, windowed (including overnight), and postpone policies`() {
        val platform = FakePlatform(sdkInt = 34)
        val control = DpmSystemUpdateControl(platform)

        assertEquals(PolicyOutcome.Applied, control.apply(ConfigSystemUpdate("automatic")))
        assertEquals(
            PolicyOutcome.Applied,
            control.apply(ConfigSystemUpdate("windowed", windowStart = 1380, windowEnd = 120)),
        )
        assertEquals(PolicyOutcome.Applied, control.apply(ConfigSystemUpdate("postpone")))

        assertEquals(
            listOf(
                SystemUpdateSnapshot("automatic", null, null, emptyList()),
                SystemUpdateSnapshot("windowed", 1380, 120, emptyList()),
                SystemUpdateSnapshot("postpone", null, null, emptyList()),
            ),
            platform.applyCalls,
        )
    }

    @Test
    fun `rejects invalid windowed bounds and window bounds on non-windowed policies without writing`() {
        val platform = FakePlatform()
        val control = DpmSystemUpdateControl(platform)

        assertTrue(control.apply(ConfigSystemUpdate("windowed", null, 300)) is PolicyOutcome.Failed)
        assertTrue(control.apply(ConfigSystemUpdate("windowed", 120, 120)) is PolicyOutcome.Failed)
        assertTrue(control.apply(ConfigSystemUpdate("windowed", -1, 300)) is PolicyOutcome.Failed)
        assertTrue(control.apply(ConfigSystemUpdate("windowed", 120, 1440)) is PolicyOutcome.Failed)
        assertTrue(control.apply(ConfigSystemUpdate("automatic", 120, 300)) is PolicyOutcome.Failed)
        assertTrue(control.apply(ConfigSystemUpdate("automatic", 120, null)) is PolicyOutcome.Failed)
        assertTrue(control.apply(ConfigSystemUpdate("postpone", null, 300)) is PolicyOutcome.Failed)
        assertTrue(platform.applyCalls.isEmpty())
    }

    @Test
    fun `returns Unsupported on API 24-27 when freezePeriods is non-empty without writing`() {
        val platform = FakePlatform(sdkInt = 27)
        val control = DpmSystemUpdateControl(platform)

        val outcome = control.apply(
            ConfigSystemUpdate("automatic", freezePeriods = listOf(ConfigFreezePeriod("11-20", "12-31"))),
        )
        assertEquals(PolicyOutcome.Unsupported, outcome)
        assertTrue(platform.applyCalls.isEmpty())

        // Empty freezePeriods is fine on API 24-27.
        assertEquals(
            PolicyOutcome.Applied,
            control.apply(ConfigSystemUpdate("automatic", freezePeriods = emptyList())),
        )
        assertEquals(1, platform.applyCalls.size)
    }

    @Test
    fun `applies freezePeriods on API 28+ and tolerates AOSP canonical ordering and 02-29 projection on readback`() {
        val platform = FakePlatform(sdkInt = 28).apply {
            reorderFreezePeriodsOnRead = true
            projectLeapDayOnRead = true
        }
        val control = DpmSystemUpdateControl(platform)

        val freezes = listOf(
            ConfigFreezePeriod("11-01", "12-15"),
            ConfigFreezePeriod("02-29", "03-15"),
        )
        assertEquals(
            PolicyOutcome.Applied,
            control.apply(ConfigSystemUpdate("windowed", 120, 300, freezes)),
        )
        assertEquals(freezes, platform.applyCalls.single().freezePeriods)
    }

    @Test
    fun `propagates platform validation failure and readback mismatch`() {
        val platform = FakePlatform(sdkInt = 34)
        val control = DpmSystemUpdateControl(platform)

        platform.nextApplyOutcome = PolicyOutcome.Failed("freeze periods too close")
        assertEquals(
            PolicyOutcome.Failed("freeze periods too close"),
            control.apply(ConfigSystemUpdate("automatic")),
        )

        platform.nextApplyOutcome = PolicyOutcome.Applied
        platform.readResultOverride = Result.success(SystemUpdateSnapshot("postpone"))
        assertTrue(control.apply(ConfigSystemUpdate("automatic")) is PolicyOutcome.Failed)
    }

    @Test
    fun `unknown policy returns Unsupported`() {
        val platform = FakePlatform()
        assertEquals(PolicyOutcome.Unsupported, DpmSystemUpdateControl(platform).apply(ConfigSystemUpdate("future")))
        assertTrue(platform.applyCalls.isEmpty())
    }

    @Test
    fun `release clears policy and checks readback`() {
        val platform = FakePlatform()
        val control = DpmSystemUpdateControl(platform)
        control.apply(ConfigSystemUpdate("automatic"))

        assertEquals(PolicyOutcome.Applied, control.release())
        assertEquals(1, platform.clearCalls)
        assertEquals(null, platform.stored)

        platform.readResultOverride = Result.success(SystemUpdateSnapshot("automatic"))
        assertTrue(control.release() is PolicyOutcome.Failed)

        platform.deviceOwner = false
        assertEquals(PolicyOutcome.Unsupported, control.release())
    }
}
