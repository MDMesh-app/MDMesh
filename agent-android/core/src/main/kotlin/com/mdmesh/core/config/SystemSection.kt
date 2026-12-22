package com.mdmesh.core.config

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.SystemSettings
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.ConfigSystem
import java.util.TimeZone

/** One member of the `system` section: the seconds of a screen timeout, or the id (or `auto`) of a time zone. */
sealed interface SystemEntry {
    data class ScreenTimeout(val seconds: Int) : SystemEntry
    data class Zone(val id: String) : SystemEntry
}

/**
 * The screen timeout and time zone (1.13), each its own outcome key. A member the document lacks is not managed: the
 * device keeps its value, and nothing is lifted when a later document drops it.
 */
class SystemSection(private val settings: SystemSettings) : KeyedSection<SystemEntry>("system") {
    override fun entries(doc: ConfigApplyPayload): Map<String, SystemEntry> = buildMap {
        doc.system?.screenTimeout?.let { put(SCREEN_TIMEOUT, SystemEntry.ScreenTimeout(it)) }
        doc.system?.timeZone?.let { put(TIME_ZONE, SystemEntry.Zone(it)) }
    }

    override fun set(key: String, entry: SystemEntry): String = when (entry) {
        is SystemEntry.ScreenTimeout ->
            if (entry.seconds in 1..MAX_SECONDS) toOutcome(settings.setScreenTimeout(entry.seconds))
            else ConfigOutcome.failed("screen timeout ${entry.seconds} s is not from 1 to $MAX_SECONDS")
        is SystemEntry.Zone -> when {
            entry.id == ConfigSystem.TIME_ZONE_AUTO -> toOutcome(settings.setAutoTimeZone())
            entry.id in TimeZone.getAvailableIDs() -> toOutcome(settings.setTimeZone(entry.id))
            else -> ConfigOutcome.failed("unknown time zone ${entry.id}")
        }
    }

    override fun release(key: String, entry: SystemEntry?): String? = null

    private companion object {
        const val SCREEN_TIMEOUT = "system.screenTimeout"
        const val TIME_ZONE = "system.timeZone"
        const val MAX_SECONDS = 86_400
    }
}
