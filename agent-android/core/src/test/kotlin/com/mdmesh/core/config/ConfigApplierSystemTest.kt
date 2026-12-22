package com.mdmesh.core.config

import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.SystemSettings
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.ConfigSystem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `system` section (1.13): screen timeout and time zone, each its own outcome key. */
class ConfigApplierSystemTest {

    private class Settings(var outcome: PolicyOutcome = PolicyOutcome.Applied) : SystemSettings {
        val calls = mutableListOf<String>()
        override fun setScreenTimeout(seconds: Int): PolicyOutcome { calls += "timeout=$seconds"; return outcome }
        override fun setTimeZone(zoneId: String): PolicyOutcome { calls += "zone=$zoneId"; return outcome }
        override fun setAutoTimeZone(): PolicyOutcome { calls += "auto"; return outcome }
    }

    private val store = InMemoryConfigStateStore()
    private val settings = Settings()
    private val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, systemSettings = settings)

    private fun doc(rev: String, system: ConfigSystem?) = ConfigApplyPayload(revision = rev, system = system)

    @Test fun `a timeout and a time zone are both set and reported`() = runTest {
        val r = applier.apply(doc("s1", ConfigSystem(screenTimeout = 600, timeZone = "Europe/Oslo")))
        assertEquals(
            mapOf("system.screenTimeout" to ConfigOutcome.APPLIED, "system.timeZone" to ConfigOutcome.APPLIED),
            r.outcomes,
        )
        assertEquals(listOf("timeout=600", "zone=Europe/Oslo"), settings.calls)
        assertEquals("s1", store.revision())
    }

    @Test fun `auto turns automatic time zone on`() = runTest {
        val r = applier.apply(doc("s2", ConfigSystem(timeZone = ConfigSystem.TIME_ZONE_AUTO)))
        assertEquals(mapOf("system.timeZone" to ConfigOutcome.APPLIED), r.outcomes)
        assertEquals(listOf("auto"), settings.calls)
    }

    @Test fun `a document without the section, or a member, leaves that setting alone`() = runTest {
        applier.apply(doc("s3", ConfigSystem(screenTimeout = 60)))
        val r = applier.apply(doc("s4", null))
        assertFalse(r.outcomes.keys.any { it.startsWith("system") })
        assertEquals("nothing is lifted", listOf("timeout=60"), settings.calls)
        assertEquals("s4", store.revision())
    }

    @Test fun `a time zone the device doesn't know fails, is not set, and doesn't stop the timeout`() = runTest {
        val r = applier.apply(doc("s5", ConfigSystem(screenTimeout = 120, timeZone = "Mars/Olympus")))
        assertEquals(ConfigOutcome.failed("unknown time zone Mars/Olympus"), r.outcomes["system.timeZone"])
        assertEquals(ConfigOutcome.APPLIED, r.outcomes["system.screenTimeout"])
        assertEquals(listOf("timeout=120"), settings.calls)
        assertFalse(ConfigApplier.succeeded(r))
    }

    @Test fun `a timeout out of range fails and is not set`() = runTest {
        for (seconds in listOf(0, -1, 86_401)) {
            val r = applier.apply(doc("s6", ConfigSystem(screenTimeout = seconds)))
            assertTrue("$seconds", ConfigOutcome.isFailed(r.outcomes.getValue("system.screenTimeout")))
        }
        assertTrue(settings.calls.isEmpty())
    }

    @Test fun `an Android that can't do it reports unsupported, which is final`() = runTest {
        settings.outcome = PolicyOutcome.Unsupported
        val r = applier.apply(doc("s7", ConfigSystem(screenTimeout = 600, timeZone = "Europe/Oslo")))
        assertEquals(ConfigOutcome.UNSUPPORTED, r.outcomes["system.screenTimeout"])
        assertEquals(ConfigOutcome.UNSUPPORTED, r.outcomes["system.timeZone"])
        assertEquals("s7", store.revision())
    }

    @Test fun `a refusal from Android fails the key`() = runTest {
        settings.outcome = PolicyOutcome.Failed("refused")
        val r = applier.apply(doc("s8", ConfigSystem(screenTimeout = 600)))
        assertEquals(ConfigOutcome.failed("refused"), r.outcomes["system.screenTimeout"])
    }

    @Test fun `after boot the saved settings are set again`() = runTest {
        store.save(doc("s9", ConfigSystem(screenTimeout = 300, timeZone = "auto")))
        val r = applier.reapplyPersisted()
        assertEquals(ConfigOutcome.APPLIED, r?.outcomes?.get("system.screenTimeout"))
        assertEquals(listOf("timeout=300", "auto"), settings.calls)
    }
}
