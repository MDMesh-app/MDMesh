package com.mdmesh.core.schedule

import android.util.Log
import com.mdmesh.proto.CheckInScheduleValidator
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.DailyTimeWindow
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.TreeSet

/**
 * Single instant-timeline evaluator for `config.apply.checkInSchedule` (protocol 1.15).
 *
 * Computes actual opening and closing instants on a [ZoneId] timeline rather than relying only on
 * local `(dayOfWeek, minuteOfDay)` membership:
 * - Deterministic per-device opening jitter: `unsigned_big_endian(SHA-256("$deviceId:$startLocalDate")) mod 301`
 *   seconds (`0..300s`), seeded by the opening's logical start date (even after midnight for overnight windows)
 *   and applied once per contiguous actual opening.
 * - DST spring-forward: openings with zero real instants or shortened below `jitterSec` are skipped cleanly and
 *   the evaluator advances to the next real opening on the timeline.
 * - DST fall-back: repeated local times preserve instant-timeline membership across offset transitions (either
 *   splitting into two contiguous passes or staying one continuous opening across the fold without re-jittering).
 * - Relative wire pair (`quietInSec`, `quietForSec`): computed from a single snapshot instant [now]; both are
 *   omitted (`null`) when unscheduled or when `nextEffectiveOpenAt - now > 691200s` (8 days), while keeping the
 *   real [ScheduleEvaluation.nextBoundaryAt] instant for local alarm/timer scheduling.
 */
object ScheduleEvaluator {

    const val JITTER_MODULUS: Int = 301
    const val MAX_WIRE_QUIET_SEC: Long = 8L * 24L * 60L * 60L // 691,200 s (8 days)
    private const val BYTE_RADIX: Int = 256
    private const val BYTE_MASK: Int = 0xFF
    private const val MINUTES_PER_HOUR: Int = 60

    /** Lookback before `now` so an active overnight or DST-folded opening is always captured in full. */
    private const val SCAN_LOOKBACK_DAYS: Long = 3L

    /** Initial forward horizon (covers a weekly schedule even when one Sunday is skipped by DST). */
    private const val INITIAL_SCAN_FORWARD_DAYS: Long = 21L

    /** Safety bound for pathological future zones; any valid schedule has >= 1 day/week. */
    private const val MAX_SCAN_FORWARD_DAYS: Long = 400L

    /** One actual contiguous effective opening on the instant timeline. */
    data class Opening(
        val startLocalDate: LocalDate,
        val jitterSec: Int,
        val rawOpenAt: Instant,
        val effectiveOpenAt: Instant,
        val closeAt: Instant,
    )

    /** Snapshot evaluation of a connectivity schedule at a single instant. */
    data class ScheduleEvaluation(
        val effectiveOpen: Boolean,
        val currentOpening: Opening?,
        val nextOpening: Opening?,
        val nextBoundaryAt: Instant?,
        val quietInSec: Long?,
        val quietForSec: Long?,
    ) {
        companion object {
            val Unscheduled = ScheduleEvaluation(
                effectiveOpen = true,
                currentOpening = null,
                nextOpening = null,
                nextBoundaryAt = null,
                quietInSec = null,
                quietForSec = null,
            )
        }
    }

    /**
     * Deterministic opening jitter in `0..300` seconds:
     * `unsigned_big_endian(SHA-256("$deviceId:$startLocalDate")) mod 301`.
     */
    fun jitterSeconds(deviceId: String, startLocalDate: LocalDate): Int {
        val seed = "$deviceId:$startLocalDate"
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
        var rem = 0
        for (b in digest) {
            rem = (rem * BYTE_RADIX + (b.toInt() and BYTE_MASK)) % JITTER_MODULUS
        }
        return rem
    }

    /**
     * Evaluates [schedule] at snapshot instant [now] in [zone] for [deviceId].
     * Null or invalid schedules fail open as [ScheduleEvaluation.Unscheduled].
     */
    fun evaluate(
        schedule: ConfigCheckInSchedule?,
        deviceId: String,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): ScheduleEvaluation {
        val window = CheckInScheduleValidator.canonicalize(schedule)?.window
            ?: return ScheduleEvaluation.Unscheduled

        var forwardDays = INITIAL_SCAN_FORWARD_DAYS
        while (true) {
            val openings = buildEffectiveOpenings(
                window = window,
                deviceId = deviceId,
                zone = zone,
                scanStart = now.minus(Duration.ofDays(SCAN_LOOKBACK_DAYS)),
                scanEnd = now.plus(Duration.ofDays(forwardDays)),
            )
            val current = openings.firstOrNull { !now.isBefore(it.effectiveOpenAt) && now.isBefore(it.closeAt) }
            val next = if (current != null) {
                openings.firstOrNull { !it.effectiveOpenAt.isBefore(current.closeAt) }
            } else {
                openings.firstOrNull { it.effectiveOpenAt.isAfter(now) }
            }
            if (next != null || forwardDays >= MAX_SCAN_FORWARD_DAYS) {
                return buildEvaluation(now, current, next)
            }
            forwardDays = minOf(forwardDays * 2, MAX_SCAN_FORWARD_DAYS)
        }
    }

    /**
     * [evaluate] for the agent's own check-ins and alarms: a schedule this device can't evaluate (a time zone its
     * Android doesn't know, say) counts as none, so it never ends the process or keeps the device from checking in.
     */
    fun evaluateOrUnscheduled(
        schedule: ConfigCheckInSchedule,
        deviceId: String,
        now: Instant,
        zone: () -> ZoneId,
    ): ScheduleEvaluation = try {
        evaluate(schedule, deviceId, now, zone())
    } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
        runCatching { Log.w("ScheduleEvaluator", "schedule not evaluated; treated as none", e) }
        ScheduleEvaluation.Unscheduled
    }

    private fun buildEvaluation(now: Instant, current: Opening?, next: Opening?): ScheduleEvaluation {
        if (current != null) {
            val closeAt = current.closeAt
            val quietIn = elapsedSecondsCeil(now, closeAt)
            val quietFor = next?.let { elapsedSecondsCeil(now, it.effectiveOpenAt) }
            val validWirePair = quietIn > 0L &&
                quietFor != null &&
                quietFor > quietIn &&
                quietFor <= MAX_WIRE_QUIET_SEC
            return ScheduleEvaluation(
                effectiveOpen = true,
                currentOpening = current,
                nextOpening = next,
                nextBoundaryAt = closeAt,
                quietInSec = if (validWirePair) quietIn else null,
                quietForSec = if (validWirePair) quietFor else null,
            )
        }
        val nextEffective = next?.effectiveOpenAt
        val quietFor = nextEffective?.let { elapsedSecondsCeil(now, it) }
        val validWirePair = quietFor != null && quietFor > 0L && quietFor <= MAX_WIRE_QUIET_SEC
        return ScheduleEvaluation(
            effectiveOpen = false,
            currentOpening = null,
            nextOpening = next,
            nextBoundaryAt = nextEffective,
            quietInSec = if (validWirePair) 0L else null,
            quietForSec = if (validWirePair) quietFor else null,
        )
    }

    /**
     * Constructs all contiguous effective openings `[effectiveOpenAt, closeAt)` overlapping `[scanStart, scanEnd]`.
     *
     * Between any two consecutive candidate boundaries (local `startMinute`/`endMinute` instants across all valid
     * offsets, plus every [java.time.zone.ZoneOffsetTransition] instant), raw membership `window.contains(...)` is
     * strictly constant. Adjacent raw-open segments are merged so a window continuous across midnight or a fall-back
     * fold produces one opening and one jitter roll.
     */
    private fun buildEffectiveOpenings(
        window: DailyTimeWindow,
        deviceId: String,
        zone: ZoneId,
        scanStart: Instant,
        scanEnd: Instant,
    ): List<Opening> {
        val candidates = collectCandidateBoundaries(window, zone, scanStart, scanEnd)
        if (candidates.size < 2) return emptyList()

        val rawIntervals = mutableListOf<Pair<Instant, Instant>>()
        var openStart: Instant? = null
        for (i in 0 until candidates.size - 1) {
            val segStart = candidates[i]
            val segEnd = candidates[i + 1]
            if (!segEnd.isAfter(segStart)) continue
            if (isRawOpen(window, segStart, zone)) {
                if (openStart == null) openStart = segStart
            } else if (openStart != null) {
                rawIntervals += openStart to segStart
                openStart = null
            }
        }
        if (openStart != null) {
            rawIntervals += openStart to candidates.last()
        }

        val openings = ArrayList<Opening>(rawIntervals.size)
        for ((rawOpenAt, closeAt) in rawIntervals) {
            val startDate = startLocalDateOf(rawOpenAt, zone, window)
            val jitterSec = jitterSeconds(deviceId, startDate)
            val effectiveOpenAt = rawOpenAt.plusSeconds(jitterSec.toLong())
            if (effectiveOpenAt.isBefore(closeAt)) {
                openings += Opening(
                    startLocalDate = startDate,
                    jitterSec = jitterSec,
                    rawOpenAt = rawOpenAt,
                    effectiveOpenAt = effectiveOpenAt,
                    closeAt = closeAt,
                )
            }
        }
        return openings
    }

    private fun collectCandidateBoundaries(
        window: DailyTimeWindow,
        zone: ZoneId,
        scanStart: Instant,
        scanEnd: Instant,
    ): List<Instant> {
        val points = TreeSet<Instant>()
        points += scanStart
        points += scanEnd

        val rules = zone.rules
        var transition = rules.nextTransition(scanStart.minusSeconds(1))
        while (transition != null && !transition.instant.isAfter(scanEnd)) {
            val instant = transition.instant
            if (!instant.isBefore(scanStart)) {
                points += instant
            }
            transition = rules.nextTransition(instant)
        }

        val startTime = LocalTime.of(window.startMinute / MINUTES_PER_HOUR, window.startMinute % MINUTES_PER_HOUR)
        val endTime = LocalTime.of(window.endMinute / MINUTES_PER_HOUR, window.endMinute % MINUTES_PER_HOUR)
        val firstDate = scanStart.atZone(zone).toLocalDate().minusDays(1)
        val lastDate = scanEnd.atZone(zone).toLocalDate().plusDays(1)
        val scanRange = scanStart..scanEnd

        var date = firstDate
        while (!date.isAfter(lastDate)) {
            addLocalTimeInstants(points, rules, date, startTime, scanRange)
            addLocalTimeInstants(points, rules, date, endTime, scanRange)
            date = date.plusDays(1)
        }

        return points.toList()
    }

    private fun addLocalTimeInstants(
        points: TreeSet<Instant>,
        rules: java.time.zone.ZoneRules,
        date: LocalDate,
        time: LocalTime,
        scanRange: ClosedRange<Instant>,
    ) {
        val ldt = LocalDateTime.of(date, time)
        for (offset in rules.getValidOffsets(ldt)) {
            val instant = ldt.toInstant(offset)
            if (instant in scanRange) {
                points += instant
            }
        }
    }

    private fun isRawOpen(window: DailyTimeWindow, instant: Instant, zone: ZoneId): Boolean {
        val zdt = instant.atZone(zone)
        return window.contains(zdt.dayOfWeek.value, zdt.hour * MINUTES_PER_HOUR + zdt.minute)
    }

    private fun startLocalDateOf(rawOpenAt: Instant, zone: ZoneId, window: DailyTimeWindow): LocalDate {
        val zdt = rawOpenAt.atZone(zone)
        val minuteOfDay = zdt.hour * MINUTES_PER_HOUR + zdt.minute
        return if (window.startMinute > window.endMinute && minuteOfDay < window.endMinute) {
            zdt.toLocalDate().minusDays(1)
        } else {
            zdt.toLocalDate()
        }
    }

    /**
     * Elapsed seconds from [from] to [to], rounding partial seconds up so an open window with sub-second
     * time remaining never truncates `quietInSec` down to `0`. Exact for whole-second instants.
     */
    private fun elapsedSecondsCeil(from: Instant, to: Instant): Long {
        val duration = Duration.between(from, to)
        if (duration.isNegative || duration.isZero) return 0L
        return if (duration.nano > 0) duration.seconds + 1L else duration.seconds
    }
}
