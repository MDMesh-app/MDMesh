/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.core.config

import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.systemsettings.SystemSettingsControl
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.ConfigSystemSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemSettingsSectionTest {

    private class FakeControl : SystemSettingsControl {
        val calls = mutableListOf<String>()
        var releaseKeepScreenOnOutcome: PolicyOutcome = PolicyOutcome.Applied
        var outcomes = mutableMapOf<String, PolicyOutcome>()

        override fun isSupported(): Boolean = true

        override fun applyScreenTimeout(seconds: Int): PolicyOutcome {
            calls += "screenTimeout:$seconds"
            return outcomes["screenTimeout"] ?: PolicyOutcome.Applied
        }

        override fun applyTimeZone(timeZone: String): PolicyOutcome {
            calls += "timeZone:$timeZone"
            return outcomes["timeZone"] ?: PolicyOutcome.Applied
        }

        override fun applyAutoTime(enabled: Boolean): PolicyOutcome {
            calls += "autoTime:$enabled"
            return outcomes["autoTime"] ?: PolicyOutcome.Applied
        }

        override fun applyAutoBrightness(enabled: Boolean): PolicyOutcome {
            calls += "autoBrightness:$enabled"
            return outcomes["autoBrightness"] ?: PolicyOutcome.Applied
        }

        override fun applyBrightness(percent: Int): PolicyOutcome {
            calls += "brightness:$percent"
            return outcomes["brightness"] ?: PolicyOutcome.Applied
        }

        override fun applyKeepScreenOn(enabled: Boolean): PolicyOutcome {
            calls += "keepScreenOn:$enabled"
            return outcomes["keepScreenOn"] ?: PolicyOutcome.Applied
        }

        override fun releaseKeepScreenOn(): PolicyOutcome {
            calls += "release:keepScreenOn"
            return releaseKeepScreenOnOutcome
        }
    }

    @Test
    fun `unmanaged device is left untouched and never released`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakeControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, systemSettings = control)

        val result = applier.apply(ConfigApplyPayload(revision = "r1"))
        assertTrue(ConfigApplier.succeeded(result))
        assertEquals(emptyList<String>(), control.calls)
        assertEquals(emptyMap<String, String>(), result.outcomes)
    }

    @Test
    fun `applies every present sub-key in order with autoBrightness before brightness`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakeControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, systemSettings = control)

        val desired = ConfigSystemSettings(
            screenTimeout = 120,
            timeZone = "UTC",
            autoTime = true,
            autoBrightness = false,
            brightness = 70,
            keepScreenOn = true,
        )
        val r = applier.apply(ConfigApplyPayload(revision = "r1", system = desired))
        assertTrue(ConfigApplier.succeeded(r))
        assertEquals(
            listOf(
                "screenTimeout:120",
                "timeZone:UTC",
                "autoTime:true",
                "autoBrightness:false",
                "brightness:70",
                "keepScreenOn:true",
            ),
            control.calls,
        )
        assertEquals(
            mapOf(
                SystemSettingsSection.KEY_SCREEN_TIMEOUT to ConfigOutcome.APPLIED,
                SystemSettingsSection.KEY_TIME_ZONE to ConfigOutcome.APPLIED,
                SystemSettingsSection.KEY_AUTO_TIME to ConfigOutcome.APPLIED,
                SystemSettingsSection.KEY_AUTO_BRIGHTNESS to ConfigOutcome.APPLIED,
                SystemSettingsSection.KEY_BRIGHTNESS to ConfigOutcome.APPLIED,
                SystemSettingsSection.KEY_KEEP_SCREEN_ON to ConfigOutcome.APPLIED,
            ),
            r.outcomes,
        )
    }

    @Test
    fun `releasing drops other sub-keys cleanly without clobbering and resets keepScreenOn only once`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakeControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, systemSettings = control)

        applier.apply(
            ConfigApplyPayload(
                revision = "r1",
                system = ConfigSystemSettings(
                    screenTimeout = 60,
                    timeZone = "UTC",
                    keepScreenOn = true,
                ),
            ),
        )
        control.calls.clear()

        // Drop keepScreenOn and timeZone while keeping screenTimeout managed: only keepScreenOn writes on release.
        val r2 = applier.apply(
            ConfigApplyPayload(
                revision = "r2",
                system = ConfigSystemSettings(screenTimeout = 60),
            ),
        )
        assertTrue(ConfigApplier.succeeded(r2))
        assertEquals(listOf("screenTimeout:60", "release:keepScreenOn"), control.calls)
        assertEquals(mapOf(SystemSettingsSection.KEY_SCREEN_TIMEOUT to ConfigOutcome.APPLIED), r2.outcomes)

        control.calls.clear()
        // Drop remaining system section completely: screenTimeout releases cleanly without writing;
        // keepScreenOn is not re-released.
        val r3 = applier.apply(ConfigApplyPayload(revision = "r3", system = null))
        assertTrue(ConfigApplier.succeeded(r3))
        assertEquals(emptyList<String>(), control.calls)
        assertEquals(emptyMap<String, String>(), r3.outcomes)
    }

    @Test
    fun `failed keepScreenOn release stays in unreleased and retries on the next document`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakeControl()
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, systemSettings = control)

        applier.apply(ConfigApplyPayload(revision = "r1", system = ConfigSystemSettings(keepScreenOn = true)))
        control.calls.clear()
        control.releaseKeepScreenOnOutcome = PolicyOutcome.Failed("settings locked")

        val r2 = applier.apply(ConfigApplyPayload(revision = "r2", system = null))
        assertFalse(ConfigApplier.succeeded(r2))
        assertEquals(ConfigOutcome.failed("settings locked"), r2.outcomes[SystemSettingsSection.KEY_KEEP_SCREEN_ON])
        assertEquals(setOf(SystemSettingsSection.KEY_KEEP_SCREEN_ON), store.unreleased)

        control.releaseKeepScreenOnOutcome = PolicyOutcome.Applied
        val r3 = applier.apply(ConfigApplyPayload(revision = "r3", system = null))
        assertTrue(ConfigApplier.succeeded(r3))
        assertEquals(listOf("release:keepScreenOn", "release:keepScreenOn"), control.calls)
        assertEquals(emptySet<String>(), store.unreleased)
    }

    @Test
    fun `partial failure on one sub-key still applies other sub-keys and reports per-key outcomes`() = runTest {
        val store = InMemoryConfigStateStore()
        val control = FakeControl().apply {
            outcomes["timeZone"] = PolicyOutcome.Failed("rejected")
            outcomes["brightness"] = PolicyOutcome.Unsupported
        }
        val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, systemSettings = control)

        val r = applier.apply(
            ConfigApplyPayload(
                revision = "r1",
                system = ConfigSystemSettings(timeZone = "UTC", brightness = 50, keepScreenOn = true),
            ),
        )
        assertFalse(ConfigApplier.succeeded(r))
        assertEquals(ConfigOutcome.failed("rejected"), r.outcomes[SystemSettingsSection.KEY_TIME_ZONE])
        assertEquals(ConfigOutcome.UNSUPPORTED, r.outcomes[SystemSettingsSection.KEY_BRIGHTNESS])
        assertEquals(ConfigOutcome.APPLIED, r.outcomes[SystemSettingsSection.KEY_KEEP_SCREEN_ON])
    }
}
