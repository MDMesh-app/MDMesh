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
 * API 28 / 31 / 35 (API 28+ system settings + timezone, API 30+ `setAutoTime`/`getAutoTime`).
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
        }

        @Implementation
        override fun setTimeZone(admin: ComponentName?, timeZone: String?): Boolean {
            calls += "timeZone:$timeZone"
            if (timeZone == null) return false
            TimeZone.setDefault(TimeZone.getTimeZone(timeZone))
            return true
        }

        @Implementation
        override fun setAutoTimeEnabled(admin: ComponentName?, enabled: Boolean) {
            calls += "autoTime:$enabled"
            autoTimeState = enabled
        }

        @Implementation
        override fun getAutoTimeEnabled(admin: ComponentName?): Boolean = autoTimeState

        companion object {
            val calls = mutableListOf<String>()
            var autoTimeState = false
        }
    }

    private lateinit var app: Application
    private lateinit var dpm: DevicePolicyManager
    private lateinit var admin: ComponentName
    private lateinit var handle: DpmHandle
    private lateinit var control: DpmSystemSettingsControl
    private lateinit var originalTimeZone: TimeZone

    @Before
    fun setUp() {
        originalTimeZone = TimeZone.getDefault()
        SystemSettingsDpmShadow.calls.clear()
        SystemSettingsDpmShadow.autoTimeState = false
        app = ApplicationProvider.getApplicationContext()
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
    fun `API 28+ applies all system settings, uses setAutoTime on API 30+, and advertises dateTime`() {
        assertTrue(control.isSupported())

        assertEquals(PolicyOutcome.Applied, control.applyScreenTimeout(120))
        assertEquals("120000", Settings.System.getString(app.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT))

        assertEquals(PolicyOutcome.Applied, control.applyTimeZone("America/New_York"))
        assertEquals("America/New_York", TimeZone.getDefault().id)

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
}
