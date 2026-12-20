package com.mdmesh.proto

import kotlinx.serialization.encodeToString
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
        assertEquals("1.13", ProtocolJson.PROTOCOL_VERSION)
    }
    @Test
    fun `app access decodes, and a document without it, or from an older server, gives null (protocol 1_13)`() {
        val json = """{"revision":"r","appAccess":[{"packageName":"com.android.chrome","state":"hidden"},""" +
            """{"packageName":"com.google.android.youtube","state":"suspended"}]}"""
        val p = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), json)
        assertEquals(
            listOf(
                ConfigAppAccess("com.android.chrome", ConfigAppAccess.HIDDEN),
                ConfigAppAccess("com.google.android.youtube", ConfigAppAccess.SUSPENDED),
            ),
            p.appAccess,
        )
        val doc = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), """{"revision":"r"}""")
        assertNull(doc.appAccess)
        assertEquals(
            emptyList<ConfigAppAccess>(),
            ProtocolJson.json.decodeFromString(
                ConfigApplyPayload.serializer(), """{"revision":"r","appAccess":[]}""",
            ).appAccess,
        )
    }

    @Test
    fun `an app access state this agent doesn't know decodes, so it can be reported unsupported`() {
        val json = """{"revision":"r","appAccess":[{"packageName":"org.x","state":"required","future":1}]}"""
        val p = ProtocolJson.json.decodeFromString(ConfigApplyPayload.serializer(), json)
        assertEquals("required", p.appAccess?.single()?.state)
        assertEquals("hidden", ConfigAppAccess.HIDDEN)
        assertEquals("suspended", ConfigAppAccess.SUSPENDED)
    }

    @Test
    fun `not-installed and refused outcomes don't block, a failed one does`() {
        assertEquals("not-installed", ConfigOutcome.NOT_INSTALLED)
        val why = "Android doesn't allow hiding this app"
        assertEquals("refused: $why", ConfigOutcome.refused(why))
        assertTrue(!ConfigOutcome.isFailed(ConfigOutcome.NOT_INSTALLED))
        assertTrue(!ConfigOutcome.isFailed(ConfigOutcome.refused("no")))
        assertTrue(!ConfigOutcome.isDeferred(ConfigOutcome.refused("no")))
        assertTrue(ConfigOutcome.isDeferred(ConfigOutcome.deferred("kept: Settings")))
        assertTrue(ConfigOutcome.isFailed(ConfigOutcome.failed("boom")))
    }

    @Test
    fun `app access is advertised among the Device Owner app management keys`() {
        assertEquals("appAccess", AppManagement.APP_ACCESS)
        assertTrue(AppManagement.APP_ACCESS in AppManagement.DEVICE_OWNER_KEYS)
        assertEquals(AppManagement.DEVICE_OWNER_KEYS.size, AppManagement.DEVICE_OWNER_KEYS.toSet().size)
    }
}
