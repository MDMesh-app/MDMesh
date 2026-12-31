package com.mdmesh.proto

/**
 * Wrapper-only validator and canonicalizer for [ConfigCheckInSchedule] (`config.apply.checkInSchedule`),
 * pinned by `proto/vectors/checkin-schedule.json`.
 *
 * Enforces connectivity-schedule wrapper rules without tightening the shared [DailyTimeWindow] primitive:
 * - `window` is required and valid
 * - `window.days` is required, non-empty, unique ISO-8601 weekdays `1..7`
 * - nominal open duration `(endMinute - startMinute + 1440) % 1440` is in `60..1380` minutes
 */
object CheckInScheduleValidator {

    const val MIN_DURATION_MINUTES: Int = 60
    const val MAX_DURATION_MINUTES: Int = 1380
    const val MINUTES_PER_DAY: Int = 1440

    fun durationMinutes(startMinute: Int, endMinute: Int): Int =
        (endMinute - startMinute + MINUTES_PER_DAY) % MINUTES_PER_DAY

    fun isValid(schedule: ConfigCheckInSchedule?): Boolean {
        val window = schedule?.window
        val days = window?.days
        return schedule != null &&
            !schedule.malformed &&
            window != null &&
            !days.isNullOrEmpty() &&
            window.isValid() &&
            durationMinutes(window.startMinute, window.endMinute) in MIN_DURATION_MINUTES..MAX_DURATION_MINUTES
    }

    /** Returns a canonical copy with `days` sorted ascending, or `null` when invalid. */
    fun canonicalize(schedule: ConfigCheckInSchedule?): ConfigCheckInSchedule? =
        if (!isValid(schedule)) {
            null
        } else {
            val window = schedule!!.window!!
            ConfigCheckInSchedule(
                window = DailyTimeWindow(
                    startMinute = window.startMinute,
                    endMinute = window.endMinute,
                    days = window.days!!.sorted(),
                ),
            )
        }
}
