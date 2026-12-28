package com.mdmesh.policy.systemupdate

import com.mdmesh.proto.ConfigFreezePeriod
import com.mdmesh.proto.ConfigSystemUpdate

/**
 * Pure-Kotlin validator for `config.apply.systemUpdate` shared across all Android API levels (no `java.time` or
 * API 28+ framework types), matching `proto/vectors/system-update-policy.json`, server `UpdatePolicies.java`, and
 * console `systemUpdatePolicy.ts`.
 */
object SystemUpdateValidator {
    const val MAX_FREEZE_PERIODS = 10
    const val MAX_FREEZE_DAYS = 90
    const val MIN_FREEZE_SEPARATION_DAYS = 60
    private const val MIN_MINUTE = 0
    private const val MAX_MINUTE = 1439
    private const val DAYS_IN_YEAR = 365
    private const val MONTHS_IN_YEAR = 12
    private const val FEB_MONTH = 2
    private const val FEB_LEAP_DAY = 29
    private const val FEB_NON_LEAP_DAY = 28

    private val MONTH_DAY_REGEX = Regex("^(\\d{2})-(\\d{2})$")

    // Days per month in a leap year (02-29 is valid; 02-30 and 04-31 are not).
    @Suppress("MagicNumber")
    private val LEAP_MONTH_DAYS = intArrayOf(0, 31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)

    // Cumulative days before each 1-indexed month in non-leap year 2001 (matches AOSP FreezePeriod).
    @Suppress("MagicNumber")
    private val NON_LEAP_CUMULATIVE = intArrayOf(0, 0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334)

    val VALID_POLICIES: Set<String> = setOf(
        SystemUpdateControl.POLICY_AUTOMATIC,
        SystemUpdateControl.POLICY_WINDOWED,
        SystemUpdateControl.POLICY_POSTPONE,
    )

    data class MonthDaySpec(
        val month: Int,
        val day: Int,
        /** 1..365 day-of-year in a non-leap year (02-29 maps to day 59 = 02-28, matching AOSP FreezePeriod). */
        val dayOfYear: Int,
    ) {
        fun isAfter(other: MonthDaySpec): Boolean =
            month > other.month || (month == other.month && day > other.day)
    }

    data class ParsedFreezePeriod(
        val start: MonthDaySpec,
        val end: MonthDaySpec,
        val wraps: Boolean,
    ) {
        /** Canonical non-leap day-of-year pair (02-29 == 02-28 == day 59), used for readback matching. */
        val canonicalDayPair: Pair<Int, Int> get() = start.dayOfYear to end.dayOfYear
    }

    sealed class Result {
        data class Valid(
            val policy: String,
            val windowStart: Int?,
            val windowEnd: Int?,
            val freezePeriods: List<ParsedFreezePeriod>,
        ) : Result()

        data object UnknownPolicy : Result()
        data class Invalid(val reason: String) : Result()
    }

    /** Parses strict `MM-DD` (no surrounding whitespace); returns null on malformed or impossible dates. */
    fun parseMonthDay(raw: String): MonthDaySpec? {
        val match = MONTH_DAY_REGEX.matchEntire(raw) ?: return null
        val month = match.groupValues[1].toInt()
        val day = match.groupValues[2].toInt()
        val valid = month in 1..MONTHS_IN_YEAR && day in 1..LEAP_MONTH_DAYS[month]
        return if (valid) {
            val nonLeapDay = if (month == FEB_MONTH && day == FEB_LEAP_DAY) FEB_NON_LEAP_DAY else day
            MonthDaySpec(month, day, NON_LEAP_CUMULATIVE[month] + nonLeapDay)
        } else {
            null
        }
    }

    /** Converts freeze periods into their canonical non-leap day-of-year set, or null if any entry is malformed. */
    fun canonicalDayPairs(periods: List<ConfigFreezePeriod>): Set<Pair<Int, Int>>? {
        val out = LinkedHashSet<Pair<Int, Int>>(periods.size)
        for (period in periods) {
            val start = parseMonthDay(period.start)
            val end = parseMonthDay(period.end)
            if (start == null || end == null) return null
            out.add(start.dayOfYear to end.dayOfYear)
        }
        return out
    }

    @Suppress("ReturnCount")
    fun validate(config: ConfigSystemUpdate): Result {
        if (config.policy !in VALID_POLICIES) return Result.UnknownPolicy
        val windowError = validateWindow(config)
        if (windowError != null) return Result.Invalid(windowError)
        val parsed = parseFreezePeriods(config.freezePeriods.orEmpty())
        return if (parsed.error != null) {
            Result.Invalid(parsed.error)
        } else {
            Result.Valid(config.policy, config.windowStart, config.windowEnd, parsed.items)
        }
    }

    private fun validateWindow(config: ConfigSystemUpdate): String? =
        if (config.policy == SystemUpdateControl.POLICY_WINDOWED) {
            val start = config.windowStart
            val end = config.windowEnd
            if (start == null || end == null || !isValidWindow(start, end)) {
                "invalid system update window"
            } else {
                null
            }
        } else if (config.windowStart != null || config.windowEnd != null) {
            "system update window is only allowed for windowed policy"
        } else {
            null
        }

    private class FreezeParseResult(
        val items: List<ParsedFreezePeriod>,
        val error: String? = null,
    )

    @Suppress("ReturnCount")
    private fun parseFreezePeriods(rawPeriods: List<ConfigFreezePeriod>): FreezeParseResult {
        if (rawPeriods.size > MAX_FREEZE_PERIODS) {
            return FreezeParseResult(emptyList(), "too many freeze periods (max $MAX_FREEZE_PERIODS)")
        }
        val parsed = ArrayList<ParsedFreezePeriod>(rawPeriods.size)
        for (item in rawPeriods) {
            val start = parseMonthDay(item.start)
            val end = parseMonthDay(item.end)
            if (start == null || end == null) {
                return FreezeParseResult(emptyList(), "invalid freeze period date")
            }
            val wraps = start.isAfter(end)
            val length = periodLengthDays(start, end, wraps)
            if (length > MAX_FREEZE_DAYS) {
                return FreezeParseResult(emptyList(), "freeze period exceeds $MAX_FREEZE_DAYS days")
            }
            parsed.add(ParsedFreezePeriod(start, end, wraps))
        }
        return if (hasSeparationViolation(parsed)) {
            FreezeParseResult(emptyList(), "freeze periods must be at least $MIN_FREEZE_SEPARATION_DAYS days apart")
        } else {
            FreezeParseResult(parsed)
        }
    }

    private fun periodLengthDays(start: MonthDaySpec, end: MonthDaySpec, wraps: Boolean): Int =
        if (wraps) {
            (DAYS_IN_YEAR - start.dayOfYear + 1) + end.dayOfYear
        } else {
            end.dayOfYear - start.dayOfYear + 1
        }

    private fun isValidWindow(start: Int, end: Int): Boolean =
        start in MIN_MINUTE..MAX_MINUTE && end in MIN_MINUTE..MAX_MINUTE && start != end

    @Suppress("ReturnCount")
    private fun hasSeparationViolation(periods: List<ParsedFreezePeriod>): Boolean {
        if (periods.size <= 1) return false
        var wrapping: ParsedFreezePeriod? = null
        val normal = ArrayList<ParsedFreezePeriod>(periods.size)
        for (p in periods) {
            if (p.wraps) {
                if (wrapping != null) return true
                wrapping = p
            } else {
                normal.add(p)
            }
        }
        normal.sortWith(compareBy<ParsedFreezePeriod> { it.start.dayOfYear }.thenBy { it.end.dayOfYear })
        for (i in 0 until normal.size - 1) {
            val gap = normal[i + 1].start.dayOfYear - normal[i].end.dayOfYear - 1
            if (gap < MIN_FREEZE_SEPARATION_DAYS) return true
        }
        val first = normal.first()
        val last = normal.last()
        return if (wrapping != null) {
            val afterWrap = first.start.dayOfYear - wrapping.end.dayOfYear - 1
            val beforeWrap = wrapping.start.dayOfYear - last.end.dayOfYear - 1
            afterWrap < MIN_FREEZE_SEPARATION_DAYS || beforeWrap < MIN_FREEZE_SEPARATION_DAYS
        } else {
            val wrapGap = (DAYS_IN_YEAR - last.end.dayOfYear) + (first.start.dayOfYear - 1)
            wrapGap < MIN_FREEZE_SEPARATION_DAYS
        }
    }
}
