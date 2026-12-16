package com.mdmesh.core.store

import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigAppPermissions
import com.mdmesh.proto.ConfigConnectivity
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigStateStoreTest {
    @Test
    fun `configured kiosk flow follows delivered documents including kiosk-off and legacy saved fallback`() = runTest {
        val store = InMemoryConfigStateStore()
        assertNull(store.configuredKioskFlow().first())
        val kiosk = KioskApplyPayload(password = "staff-pin")
        store.save(ConfigApplyPayload(revision = "saved", kiosk = kiosk))
        assertEquals(kiosk, store.configuredKioskFlow().first())
        store.delivered = ConfigApplyPayload(revision = "off")
        assertNull(store.configuredKioskFlow().first())
        store.save(ConfigApplyPayload(revision = "saved", kiosk = kiosk))
        assertNull("old saved kiosk cannot override a newer delivered off", store.configuredKioskFlow().first())
    }

    @Test
    fun `save load revision clear`() {
        val s = InMemoryConfigStateStore()
        assertNull(s.load()); assertNull(s.revision())
        s.save(ConfigApplyPayload(revision = "r1", configurationId = 3, policies = mapOf("wifi" to true)))
        assertEquals("r1", s.revision())
        assertEquals(mapOf("wifi" to true), s.load()?.policies)
        s.markStale()
        assertEquals("well-formed for the server, never a real revision", 64, s.revision()?.length)
        assertEquals(mapOf("wifi" to true), s.load()?.policies)
        s.clear()
        assertNull(s.revision())
        assertNull(s.delivered)
        assertEquals(emptyList<ConfigAppPermissions>(), s.activeAppPermissions)
        assertEquals(emptySet<String>(), s.unreleased)
    }

    @Test
    fun `codec round-trips and rejects junk`() {
        val doc = ConfigApplyPayload(revision = "r2", configurationId = 1)
        assertEquals(doc, ConfigStateCodec.decode(ConfigStateCodec.encode(doc)))
        assertNull(ConfigStateCodec.decode("{not json"))
    }

    @Test
    fun `codec keeps connectivity, which the boot re-apply sets again`() {
        for (mode in listOf("alwaysOn", "adaptive")) {
            val doc = ConfigApplyPayload(revision = "r3", connectivity = ConfigConnectivity(mode))
            assertEquals(mode, ConfigStateCodec.decode(ConfigStateCodec.encode(doc))?.connectivity?.mode)
        }
        val unmanaged = ConfigApplyPayload(revision = "r4")
        assertNull(ConfigStateCodec.decode(ConfigStateCodec.encode(unmanaged))?.connectivity)
    }
    @Test
    fun `the app access record round-trips, returns a copy, and survives clear`() {
        val s = InMemoryConfigStateStore()
        assertEquals(emptySet<String>(), s.appAccessRecord)
        assertTrue(s.saveAppAccessRecord(setOf("hidden com.a", "suspended com.b")))
        assertEquals(setOf("hidden com.a", "suspended com.b"), s.appAccessRecord)
        s.save(ConfigApplyPayload(revision = "r1"))
        s.clear()
        assertNull(s.revision())
        val why = "without it our hides would look like someone else's"
        assertEquals(why, setOf("hidden com.a", "suspended com.b"), s.appAccessRecord)
        assertTrue(s.saveAppAccessRecord(emptySet()))
        assertEquals(emptySet<String>(), s.appAccessRecord)
    }
}
