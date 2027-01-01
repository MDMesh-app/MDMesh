package com.mdmesh.core.command

import android.content.ComponentName
import com.mdmesh.core.command.handlers.ConfigApplyHandler
import com.mdmesh.core.config.ConfigApplier
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskHomeSwitch
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.kiosk.StubKioskController
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandStatus
import com.mdmesh.proto.ConfigApplyResult
import com.mdmesh.proto.ProtocolJson
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ConfigApplyHandlerTest {
    private class Toggle(private val o: PolicyOutcome) : TogglePolicy {
        override val capabilityKey = "wifi"; override fun isSupported() = true; override fun setEnabled(enabled: Boolean) = o
    }
    private object NoHome : KioskHomeSwitch { override fun setClaimEnabled(enabled: Boolean) {}; override fun showLauncher() {}; override fun showOemHome() {} }
    private fun handler(o: PolicyOutcome) = ConfigApplyHandler(
        ConfigApplier(fixedToggles("wifi" to Toggle(o)),
            KioskApplier(StubKioskController(), InMemoryKioskStateStore(), NoHome, ComponentName("a", "b")) { false },
            {},
            InMemoryConfigStateStore(),
            setPowerMode = {},
        ),
    )
    private fun cmd(payload: kotlinx.serialization.json.JsonObject?) = CommandEnvelope(commandId = "9", issuedAt = "2026-01-01T00:00:00Z", type = "config.apply", payload = payload)
    private val doc = buildJsonObject { put("revision", "r1"); put("configurationId", 1); putJsonObject("policies") { put("wifi", true) } }

    @Test fun `done with outcomes json in detail`() = runTest {
        val r = handler(PolicyOutcome.Applied).handle(cmd(doc))
        assertEquals(CommandStatus.DONE, r.status)
        val parsed = ProtocolJson.json.decodeFromString(ConfigApplyResult.serializer(), r.detail!!)
        assertEquals("r1", parsed.revision); assertEquals("applied", parsed.outcomes["policies.wifi"])
    }
    @Test fun `failed when a key fails, detail still carries outcomes`() = runTest {
        val r = handler(PolicyOutcome.Failed("x")).handle(cmd(doc))
        assertEquals(CommandStatus.FAILED, r.status)
        assertEquals("failed: x", ProtocolJson.json.decodeFromString(ConfigApplyResult.serializer(), r.detail!!).outcomes["policies.wifi"])
    }
    @Test fun `missing or bad payload fails`() = runTest {
        assertEquals(CommandStatus.FAILED, handler(PolicyOutcome.Applied).handle(cmd(null)).status)
        assertEquals(CommandStatus.FAILED, handler(PolicyOutcome.Applied).handle(cmd(buildJsonObject { put("revision", 5) })).status)
    }

    @Test fun `malformed or present checkInSchedule never blocks unrelated policies`() = runTest {
        val absentPayload = Json.parseToJsonElement(
            """{"revision":"r-omitted","configurationId":1,"policies":{"wifi":true}}""",
        ).jsonObject
        val absentResult = handler(PolicyOutcome.Applied).handle(cmd(absentPayload))
        assertEquals(CommandStatus.DONE, absentResult.status)
        val absentParsed = ProtocolJson.json.decodeFromString(ConfigApplyResult.serializer(), absentResult.detail!!)
        assertEquals("applied", absentParsed.outcomes["policies.wifi"])
        assertFalse(absentParsed.outcomes.containsKey("checkInSchedule"))

        val nullPayload = Json.parseToJsonElement(
            """{"revision":"r-null","configurationId":1,"policies":{"wifi":true},"checkInSchedule":null}""",
        ).jsonObject
        val nullResult = handler(PolicyOutcome.Applied).handle(cmd(nullPayload))
        assertEquals(CommandStatus.DONE, nullResult.status)
        val nullParsed = ProtocolJson.json.decodeFromString(ConfigApplyResult.serializer(), nullResult.detail!!)
        assertEquals("applied", nullParsed.outcomes["policies.wifi"])
        assertFalse(nullParsed.outcomes.containsKey("checkInSchedule"))

        val validRaw = """{"revision":"r-valid","configurationId":1,"policies":{"wifi":true},""" +
            """"checkInSchedule":{"window":{"days":[1,2,3,4,5],"startMinute":435,"endMinute":945}}}"""
        val validResult = handler(PolicyOutcome.Applied).handle(cmd(Json.parseToJsonElement(validRaw).jsonObject))
        assertEquals("valid: handler should finish DONE", CommandStatus.DONE, validResult.status)
        val validParsed = ProtocolJson.json.decodeFromString(ConfigApplyResult.serializer(), validResult.detail!!)
        assertEquals("applied", validParsed.outcomes["policies.wifi"])
        assertEquals("applied", validParsed.outcomes["checkInSchedule"])

        val invalidCases: List<Pair<String, String>> = listOf(
            "empty-window" to """{"window":{}}""",
            "day-float" to """{"window":{"days":[1.5],"startMinute":420,"endMinute":480}}""",
            "day-null" to """{"window":{"days":[null],"startMinute":420,"endMinute":480}}""",
            "day-string" to """{"window":{"days":["1"],"startMinute":420,"endMinute":480}}""",
            "day-int32-overflow" to """{"window":{"days":[4294967297],"startMinute":420,"endMinute":480}}""",
            "non-object-number" to "123",
            "non-object-string" to "\"bad\"",
            "non-object-array" to "[]",
        )
        for ((label, scheduleJson) in invalidCases) {
            val raw = """{"revision":"r-$label","configurationId":1,"policies":{"wifi":true},""" +
                """"checkInSchedule":$scheduleJson}"""
            val payload: JsonObject = Json.parseToJsonElement(raw).jsonObject
            val result = handler(PolicyOutcome.Applied).handle(cmd(payload))
            assertEquals("$label: handler should report FAILED", CommandStatus.FAILED, result.status)
            val parsed = ProtocolJson.json.decodeFromString(ConfigApplyResult.serializer(), result.detail!!)
            assertEquals("$label: wifi policy must still apply", "applied", parsed.outcomes["policies.wifi"])
            val outcome = parsed.outcomes["checkInSchedule"].orEmpty()
            assertEquals(
                "$label: invalid checkInSchedule must fail section ($outcome)",
                true,
                outcome.startsWith("failed: "),
            )
        }
    }
}
