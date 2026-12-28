package com.mdmesh.proto

import java.io.File
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigCommandTest {
    @Test
    fun `decodes a full document and tolerates unknown keys`() {
        val json = """{"revision":"r1","configurationId":12,"policies":{"wifi":true,"screenshots":false},
            "kiosk":{"mode":"single","pinPackage":"com.acme.pos","allowedPackages":["com.acme.pos"],"future":1},
            "location":{"mode":"active"},"future":true}"""
        val p = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), json)
        assertEquals("r1", p.revision)
        assertEquals(mapOf("wifi" to true, "screenshots" to false), p.policies)
        assertEquals("com.acme.pos", p.kiosk?.pinPackage)
        assertEquals("active", p.location?.mode)
    }

    @Test
    fun `kiosk absent decodes to null`() {
        val p = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), """{"revision":"r","configurationId":1}""")
        assertNull(p.kiosk)
        assertNull(p.location)
    }

    @Test
    fun `result encodes outcomes map`() {
        val s = ProtocolJson.json.encodeToString(ConfigApplyResult("r1", mapOf("policies.wifi" to ConfigOutcome.APPLIED, "kiosk" to ConfigOutcome.failed("nope"))))
        assertTrue(s.contains("\"policies.wifi\":\"applied\""))
        assertTrue(s.contains("\"kiosk\":\"failed: nope\""))
    }

    @Test
    fun `configApply is advertised and state carries appliedConfigRevision`() {
        assertTrue(DeviceAction.ADVERTISED_KEYS.contains(DeviceAction.CONFIG_APPLY_KEY))
        val dto = AgentDeviceStateDto(battery = 1, charging = false, locked = false, kioskActive = false, androidRelease = "14", lastBootAt = 0L, appliedConfigRevision = "r1")
        assertTrue(ProtocolJson.json.encodeToString(dto).contains("\"appliedConfigRevision\":\"r1\""))
    }

    @Test
    fun `location off is advertised and decodes (protocol 1_4)`() {
        assertTrue(DeviceAction.ADVERTISED_KEYS.contains(DeviceAction.LOCATION_OFF_KEY))
        val json = """{"revision":"r","location":{"mode":"off"}}"""
        val p = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), json)
        assertEquals(DeviceAction.LOCATION_OFF, p.location?.mode)
    }

    @Test
    fun `connectivity decodes and is absent by default (protocol 1_5)`() {
        val json = """{"revision":"r","connectivity":{"mode":"alwaysOn"}}"""
        val p = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), json)
        assertEquals(DeviceAction.POWER_ALWAYS_ON, p.connectivity?.mode)
        val absent = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), """{"revision":"r"}""")
        assertNull(absent.connectivity)
    }

    @Test
    fun `app permissions distinguish an old server omission from an explicit release (protocol 1_7)`() {
        val managedJson = """{"revision":"r","appPermissions":[{"packageName":"org.example.maps",""" +
            """"permissions":{"android.permission.CAMERA":"deny"}}]}"""
        val managed = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), managedJson)
        assertEquals("deny", managed.appPermissions?.single()?.permissions?.get("android.permission.CAMERA"))
        val omitted = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), """{"revision":"r"}""")
        assertNull(omitted.appPermissions)
        assertEquals(emptyList<ConfigAppPermissions>(),
            ProtocolJson.json.decodeFromString(
                ConfigApplyPayload.serializer(),
                """{"revision":"r","appPermissions":[]}""",
            ).appPermissions,
        )
        assertEquals("1.14", ProtocolJson.PROTOCOL_VERSION)
    }

    @Test
    fun `systemUpdate decodes windowed policy with freeze periods and defaults to null`() {
        val json = """{"revision":"r","systemUpdate":{"policy":"windowed","windowStart":120,"windowEnd":300,""" +
            """"freezePeriods":[{"start":"11-20","end":"12-31"}]}}"""
        val p = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), json)
        assertEquals("windowed", p.systemUpdate?.policy)
        assertEquals(120, p.systemUpdate?.windowStart)
        assertEquals(300, p.systemUpdate?.windowEnd)
        assertEquals(listOf(ConfigFreezePeriod("11-20", "12-31")), p.systemUpdate?.freezePeriods)

        val absent = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), """{"revision":"r"}""")
        assertNull(absent.systemUpdate)

        val posture = SecurityPosture(
            storageEncrypted = true,
            deviceSecure = true,
            adbEnabled = false,
            devOptionsEnabled = false,
            unknownSourcesAllowed = false,
            patchAgeDays = 10,
            isDeviceOwner = true,
            pendingSystemUpdateAt = 1_735_689_600_000L,
            pendingSystemUpdateSecurityPatch = true,
        )
        val encoded = ProtocolJson.json.encodeToString(posture)
        assertTrue(encoded.contains("\"pendingSystemUpdateAt\":1735689600000"))
        assertTrue(encoded.contains("\"pendingSystemUpdateSecurityPatch\":true"))
    }

    @Test
    fun `organization decodes all fields and defaults to null`() {
        val json = """{"revision":"r","organization":{"name":"Acme","lockScreenInfo":"Call IT",""" +
            """"shortSupportMessage":"Blocked by IT","longSupportMessage":"Contact help@acme.example"}}"""
        val p = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), json)
        assertEquals("Acme", p.organization?.name)
        assertEquals("Call IT", p.organization?.lockScreenInfo)
        assertEquals("Blocked by IT", p.organization?.shortSupportMessage)
        assertEquals("Contact help@acme.example", p.organization?.longSupportMessage)

        val absent = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), """{"revision":"r"}""")
        assertNull(absent.organization)
    }

    @Test
    fun `system settings section decodes all sub-keys and defaults to null`() {
        val json = """{"revision":"r","policies":{"dateTime":false},"system":{"screenTimeout":120,""" +
            """"timeZone":"UTC","autoTime":true,"autoBrightness":false,"brightness":75,"keepScreenOn":true}}"""
        val p = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), json)
        assertEquals(false, p.policies["dateTime"])
        assertEquals(120, p.system?.screenTimeout)
        assertEquals("UTC", p.system?.timeZone)
        assertEquals(true, p.system?.autoTime)
        assertEquals(false, p.system?.autoBrightness)
        assertEquals(75, p.system?.brightness)
        assertEquals(true, p.system?.keepScreenOn)

        val absent = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), """{"revision":"r"}""")
        assertNull(absent.system)
    }

    @Test
    fun `proto vectors system-settings json valid cases decode and invalid wire types are rejected`() {
        val path = "proto/vectors/system-settings.json"
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, path).isFile }
        val vectors = Json.parseToJsonElement(File(root, path).readText()).jsonObject

        val strict = Json {
            ignoreUnknownKeys = false
            isLenient = false
            explicitNulls = false
        }

        val valid = vectors["valid"]!!.jsonArray
        assertTrue(valid.isNotEmpty())
        for (entry in valid) {
            val obj = entry.jsonObject
            val name = obj["name"]!!.jsonPrimitive.content
            val raw = obj["input"]!!.toString()
            val decoded = strict.decodeFromString(ConfigSystemSettings.serializer(), raw)
            if (obj["empty"]?.jsonPrimitive?.content == "true") {
                assertEquals(name, ConfigSystemSettings(), decoded)
            }
        }

        val wireInvalidNames = setOf(
            "root-string",
            "root-array",
            "root-number",
            "unknown-sub-key",
            "screen-timeout-float",
            "screen-timeout-string",
            "screen-timeout-boolean",
            "time-zone-number",
            "brightness-float",
            "brightness-string",
            "brightness-boolean",
            "auto-time-string",
            "auto-time-number",
            "auto-brightness-string",
            "keep-screen-on-number",
        )
        for (entry in vectors["invalid"]!!.jsonArray) {
            val obj = entry.jsonObject
            val name = obj["name"]!!.jsonPrimitive.content
            if (name !in wireInvalidNames) continue
            val raw = obj["input"]!!.toString()
            val failed = try {
                strict.decodeFromString(ConfigSystemSettings.serializer(), raw)
                false
            } catch (_: SerializationException) {
                true
            } catch (_: IllegalArgumentException) {
                true
            }
            assertTrue("$name: expected strict wire rejection", failed)
        }
    }
}
