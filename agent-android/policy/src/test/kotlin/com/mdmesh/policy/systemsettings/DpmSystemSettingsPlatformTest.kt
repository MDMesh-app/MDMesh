/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.systemsettings

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.CapabilityRegistry
import com.mdmesh.policy.DpmRestrictionAccess
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.DpmHandle
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDevicePolicyManager

/**
 * Robolectric framework tests exercising [DpmSystemSettingsPlatform], [DpmSystemSettingsControl],
 * and [CapabilityRegistry] across API 27 (pre-API 28, no `NewApi`/`NoClassDefFoundError`) and
 * API 28 / 31 / 35 (API 28+ system settings + timezone with `AUTO_TIME_ZONE` disabled first and
 * stale `TimeZone.getDefault()` cache cleared, API 30+ `setAutoTimeEnabled`/`setAutoTimeZoneEnabled`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [DpmSystemSettingsPlatformTest.SystemSettingsDpmShadow::class])
class DpmSystemSettingsPlatformTest {

    @Implements(DevicePolicyManager::class)
    class SystemSettingsDpmShadow : ShadowDevicePolicyManager() {
        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setSystemSetting(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
            setting: String?,
            value: String?,
        ) {
            calls += "system:$setting=$value"
            val ctx = ApplicationProvider.getApplicationContext<Application>()
            Settings.System.putString(ctx.contentResolver, setting, value)
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setGlobalSetting(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
            setting: String?,
            value: String?,
        ) {
            calls += "global:$setting=$value"
            val ctx = ApplicationProvider.getApplicationContext<Application>()
            Settings.Global.putString(ctx.contentResolver, setting, value)
            if (setting == "auto_time_zone") {
                autoTimeZoneState = value != "0"
            }
        }

        @Implementation
        override fun setTimeZone(admin: ComponentName?, timeZone: String?): Boolean {
            calls += "timeZone:$timeZone"
            // Match real AOSP behavior: setTimeZone returns false whenever AUTO_TIME_ZONE is enabled.
            if (timeZone == null || autoTimeZoneState) return false
            // Update user.timezone without touching TimeZone.setDefault(...) so readback proves
            // DpmSystemSettingsPlatform clears the stale process-cached default TimeZone.
            System.setProperty("user.timezone", timeZone)
            return true
        }

        @Implementation
        override fun setAutoTimeEnabled(admin: ComponentName?, enabled: Boolean) {
            calls += "autoTime:$enabled"
            autoTimeState = enabled
        }

        @Implementation
        override fun getAutoTimeEnabled(admin: ComponentName?): Boolean = autoTimeState

        @Implementation
        override fun setAutoTimeZoneEnabled(admin: ComponentName?, enabled: Boolean) {
            calls += "autoTimeZone:$enabled"
            autoTimeZoneState = enabled
        }

        @Implementation
        override fun getAutoTimeZoneEnabled(admin: ComponentName?): Boolean = autoTimeZoneState

        companion object {
            val calls = mutableListOf<String>()
            var autoTimeState = false
            var autoTimeZoneState = true
        }
    }

    private lateinit var app: Application
    private lateinit var dpm: DevicePolicyManager
    private lateinit var admin: ComponentName
    private lateinit var handle: DpmHandle
    private lateinit var control: DpmSystemSettingsControl
    private lateinit var originalTimeZone: TimeZone
    private var originalUserTimeZone: String? = null

    @Before
    fun setUp() {
        originalTimeZone = TimeZone.getDefault()
        originalUserTimeZone = System.getProperty("user.timezone")
        SystemSettingsDpmShadow.calls.clear()
        SystemSettingsDpmShadow.autoTimeState = false
        SystemSettingsDpmShadow.autoTimeZoneState = true
        app = ApplicationProvider.getApplicationContext()
        Settings.Global.putString(app.contentResolver, "auto_time_zone", "1")
        dpm = app.getSystemService(DevicePolicyManager::class.java)
        admin = ComponentName(app.packageName, "com.mdmesh.agent.admin.AdminReceiver")
        shadowOf(dpm).setDeviceOwner(admin)
        handle = DpmHandle(
            dpm = dpm,
            admin = admin,
            users = app.getSystemService(UserManager::class.java),
        )
        control = DpmSystemSettingsControl(handle, app.contentResolver)
    }

    @After
    fun tearDown() {
        if (originalUserTimeZone == null) {
            System.clearProperty("user.timezone")
        } else {
            System.setProperty("user.timezone", originalUserTimeZone!!)
        }
        TimeZone.setDefault(originalTimeZone)
    }

    @Test
    @Config(sdk = [27])
    fun `API 27 supports autoTime via global setting and keepScreenOn, returns Unsupported for API 28+ settings`() {
        assertTrue(control.isSupported())
        assertEquals(PolicyOutcome.Unsupported, control.applyScreenTimeout(120))
        assertEquals(PolicyOutcome.Unsupported, control.applyTimeZone("UTC"))
        assertEquals(PolicyOutcome.Unsupported, control.applyAutoBrightness(false))
        assertEquals(PolicyOutcome.Unsupported, control.applyBrightness(50))

        assertEquals(PolicyOutcome.Applied, control.applyAutoTime(true))
        assertEquals("1", Settings.Global.getString(app.contentResolver, "auto_time"))
        assertEquals(PolicyOutcome.Applied, control.applyAutoTime(false))
        assertEquals("0", Settings.Global.getString(app.contentResolver, "auto_time"))

        assertEquals(PolicyOutcome.Applied, control.applyKeepScreenOn(true))
        assertEquals("7", Settings.Global.getString(app.contentResolver, Settings.Global.STAY_ON_WHILE_PLUGGED_IN))
        assertEquals(PolicyOutcome.Applied, control.releaseKeepScreenOn())
        assertEquals("0", Settings.Global.getString(app.contentResolver, Settings.Global.STAY_ON_WHILE_PLUGGED_IN))

        val registry = CapabilityRegistry(
            handle = handle,
            restrictions = DpmRestrictionAccess(handle, app.getSystemService(UserManager::class.java)),
            systemSettings = control,
        )
        val keys = registry.supportedPolicyKeys()
        assertTrue("system.settings advertised on API 27", SystemSettingsControl.CAPABILITY_KEY in keys)
        assertFalse("dateTime requires API 28+", "dateTime" in keys)
    }

    @Test
    @Config(sdk = [28, 31, 35])
    fun `API 28+ disables autoTimeZone before setTimeZone, clears stale TimeZone cache, and advertises dateTime`() {
        assertTrue(control.isSupported())

        assertEquals(PolicyOutcome.Applied, control.applyScreenTimeout(120))
        assertEquals("120000", Settings.System.getString(app.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT))

        // Seed a stale cached default TimeZone different from the target; shadow starts with AUTO_TIME_ZONE=1
        // and only updates user.timezone so readback fails unless autoTimeZone is disabled first AND cache cleared.
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"))
        SystemSettingsDpmShadow.calls.clear()
        assertEquals(PolicyOutcome.Applied, control.applyTimeZone("America/New_York"))
        assertFalse(SystemSettingsDpmShadow.autoTimeZoneState)
        assertEquals("America/New_York", TimeZone.getDefault().id)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            assertEquals(listOf("autoTimeZone:false", "timeZone:America/New_York"), SystemSettingsDpmShadow.calls)
        } else {
            assertEquals(
                listOf("global:auto_time_zone=0", "timeZone:America/New_York"),
                SystemSettingsDpmShadow.calls,
            )
            assertEquals("0", Settings.Global.getString(app.contentResolver, "auto_time_zone"))
        }

        SystemSettingsDpmShadow.calls.clear()
        assertEquals(PolicyOutcome.Applied, control.applyAutoTime(true))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            assertTrue("autoTime:true" in SystemSettingsDpmShadow.calls)
            assertTrue(SystemSettingsDpmShadow.autoTimeState)
        } else {
            assertTrue("global:auto_time=1" in SystemSettingsDpmShadow.calls)
            assertEquals("1", Settings.Global.getString(app.contentResolver, "auto_time"))
        }

        assertEquals(PolicyOutcome.Applied, control.applyAutoBrightness(false))
        assertEquals("0", Settings.System.getString(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE))

        assertEquals(PolicyOutcome.Applied, control.applyBrightness(50))
        assertEquals("128", Settings.System.getString(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS))

        assertEquals(PolicyOutcome.Applied, control.applyKeepScreenOn(true))
        assertEquals("7", Settings.Global.getString(app.contentResolver, Settings.Global.STAY_ON_WHILE_PLUGGED_IN))
        assertEquals(PolicyOutcome.Applied, control.releaseKeepScreenOn())
        assertEquals("0", Settings.Global.getString(app.contentResolver, Settings.Global.STAY_ON_WHILE_PLUGGED_IN))

        val registry = CapabilityRegistry(
            handle = handle,
            restrictions = DpmRestrictionAccess(handle, app.getSystemService(UserManager::class.java)),
            systemSettings = control,
        )
        val keys = registry.supportedPolicyKeys()
        assertTrue(SystemSettingsControl.CAPABILITY_KEY in keys)
        assertTrue("dateTime" in keys)
    }

    @Test
    @Config(sdk = [31])
    fun `DpmSystemSettingsPlatform invokes clearTimeZoneCache on every readTimeZone call`() {
        var cleared = 0
        val platform = DpmSystemSettingsPlatform(handle, app.contentResolver) {
            cleared++
            TimeZone.setDefault(null)
        }
        val customControl = DpmSystemSettingsControl(platform)
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"))

        assertEquals(PolicyOutcome.Applied, customControl.applyTimeZone("Europe/Berlin"))
        assertEquals(1, cleared)
        assertEquals("Europe/Berlin", TimeZone.getDefault().id)
    }
}
