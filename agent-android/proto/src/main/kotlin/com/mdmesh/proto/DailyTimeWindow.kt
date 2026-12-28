package com.mdmesh.proto

import kotlinx.serialization.Serializable

/**
 * A recurring daily time window in local device time, optionally restricted to ISO-8601 weekdays
 * (`1` = Monday .. `7` = Sunday). Pinned by `proto/vectors/daily-time-window.json`.
 *
 * When [startMinute] > [endMinute], the window wraps past midnight: the evening half
 * (`minuteOfDay >= startMinute`) matches [days] on the current day and the morning spillover half
 * (`minuteOfDay < endMinute`) matches [days] on the previous ISO weekday.
 */
@Serializable
data class DailyTimeWindow(
    val startMinute: Int,
    val endMinute: Int,
    val days: List<Int>? = null,
) {
    fun isValid(): Boolean {
        val validMinutes = startMinute in MIN_MINUTE..MAX_MINUTE &&
            endMinute in MIN_MINUTE..MAX_MINUTE &&
            startMinute != endMinute
        val validDays = days == null || (
            days.isNotEmpty() &&
                days.all { it in MIN_ISO_DAY..MAX_ISO_DAY } &&
                days.toSet().size == days.size
            )
        return validMinutes && validDays
    }

    fun contains(isoDayOfWeek: Int, minuteOfDay: Int): Boolean {
        if (!isValid() || isoDayOfWeek !in MIN_ISO_DAY..MAX_ISO_DAY || minuteOfDay !in MIN_MINUTE..MAX_MINUTE) {
            return false
        }
        return when {
            startMinute < endMinute -> minuteOfDay in startMinute until endMinute && matchesDay(isoDayOfWeek)
            minuteOfDay >= startMinute -> matchesDay(isoDayOfWeek)
            minuteOfDay < endMinute -> matchesDay(previousIsoDay(isoDayOfWeek))
            else -> false
        }
    }

    private fun matchesDay(isoDayOfWeek: Int): Boolean = days == null || isoDayOfWeek in days

    companion object {
        const val MIN_MINUTE: Int = 0
        const val MAX_MINUTE: Int = 1439
        const val MIN_ISO_DAY: Int = 1
        const val MAX_ISO_DAY: Int = 7

        private fun previousIsoDay(isoDayOfWeek: Int): Int =
            if (isoDayOfWeek == MIN_ISO_DAY) MAX_ISO_DAY else isoDayOfWeek - 1
    }
}
