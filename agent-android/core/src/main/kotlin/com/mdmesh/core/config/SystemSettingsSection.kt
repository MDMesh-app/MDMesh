/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.core.config

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.systemsettings.SystemSettingsControl
import com.mdmesh.proto.ConfigApplyPayload
import java.util.TimeZone

/**
 * Device system and display settings (`config.apply.system`, protocol 1.14).
 *
 * Each sub-key is managed independently under its own outcome key (`system.<subKey>`). Omitting a sub-key
 * leaves it unmanaged without clobbering untouched settings; releasing a previously managed `keepScreenOn`
 * resets `STAY_ON_WHILE_PLUGGED_IN` to `"0"`.
 */
class SystemSettingsSection(
    private val control: SystemSettingsControl,
    private val onTimeZoneApplied: () -> Unit = {},
) : KeyedSection<SystemSettingsSection.Setting>(SECTION_NAME) {

    sealed interface Setting {
        data class ScreenTimeout(val seconds: Int) : Setting
        data class TimeZone(val id: String) : Setting
        data class AutoTime(val enabled: Boolean) : Setting
        data class AutoBrightness(val enabled: Boolean) : Setting
        data class Brightness(val percent: Int) : Setting
        data class KeepScreenOn(val enabled: Boolean) : Setting
    }

    override fun entries(doc: ConfigApplyPayload): Map<String, Setting> {
        val sys = doc.system ?: return emptyMap()
        val out = LinkedHashMap<String, Setting>()
        sys.screenTimeout?.let { out[KEY_SCREEN_TIMEOUT] = Setting.ScreenTimeout(it) }
        sys.timeZone?.let { out[KEY_TIME_ZONE] = Setting.TimeZone(it) }
        sys.autoTime?.let { out[KEY_AUTO_TIME] = Setting.AutoTime(it) }
        // Apply autoBrightness before brightness so turning off adaptive brightness precedes manual level.
        sys.autoBrightness?.let { out[KEY_AUTO_BRIGHTNESS] = Setting.AutoBrightness(it) }
        sys.brightness?.let { out[KEY_BRIGHTNESS] = Setting.Brightness(it) }
        sys.keepScreenOn?.let { out[KEY_KEEP_SCREEN_ON] = Setting.KeepScreenOn(it) }
        return out
    }

    override fun set(key: String, entry: Setting): String = toOutcome(
        when (entry) {
            is Setting.ScreenTimeout -> control.applyScreenTimeout(entry.seconds)
            is Setting.TimeZone -> control.applyTimeZone(entry.id).also { outcome ->
                if (outcome == PolicyOutcome.Applied) {
                    TimeZone.setDefault(null)
                    onTimeZoneApplied()
                }
            }
            is Setting.AutoTime -> control.applyAutoTime(entry.enabled)
            is Setting.AutoBrightness -> control.applyAutoBrightness(entry.enabled)
            is Setting.Brightness -> control.applyBrightness(entry.percent)
            is Setting.KeepScreenOn -> control.applyKeepScreenOn(entry.enabled)
        },
    )

    override fun release(key: String, entry: Setting?): String? =
        if (key == KEY_KEEP_SCREEN_ON) {
            toOutcome(control.releaseKeepScreenOn())
        } else {
            // Other system settings have no OS-default reset API; stop managing them without clobbering device state.
            null
        }

    companion object {
        const val SECTION_NAME = "system"
        const val KEY_SCREEN_TIMEOUT = "system.screenTimeout"
        const val KEY_TIME_ZONE = "system.timeZone"
        const val KEY_AUTO_TIME = "system.autoTime"
        const val KEY_AUTO_BRIGHTNESS = "system.autoBrightness"
        const val KEY_BRIGHTNESS = "system.brightness"
        const val KEY_KEEP_SCREEN_ON = "system.keepScreenOn"
    }
}
