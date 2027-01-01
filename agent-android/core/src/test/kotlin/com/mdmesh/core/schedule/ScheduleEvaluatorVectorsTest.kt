package com.mdmesh.core.schedule

import com.mdmesh.core.testing.protoVector
import com.mdmesh.proto.ConfigCheckInSchedule
import com.mdmesh.proto.DailyTimeWindow
import com.mdmesh.proto.ProtocolJson
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Executes all shared jitter (8) and instant-timeline / DST / overnight / wire-pair (15) vectors
 * directly from `proto/vectors/checkin-schedule.json`, plus boundary and fail-open invariants.
 */
class ScheduleEvaluatorVectorsTest {

    @Test
    fun `all 8 jitter vectors match SHA-256 and unsigned big-endian mod 301`() {
        val jitterCases = protoVector("checkin-schedule.json").getValue("jitter").jsonArray
        assertEquals("expected 8 shared jitter vectors", 8, jitterCases.size)

        for (entry in jitterCases) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val deviceId = obj.getValue("deviceId").jsonPrimitive.content
            val startLocalDate = LocalDate.parse(obj.getValue("startLocalDate").jsonPrimitive.content)
            val expectedSeed = obj.getValue("seed").jsonPrimitive.content
            val expectedHex = obj.getValue("sha256Hex").jsonPrimitive.content
            val expectedJitter = obj.getValue("jitterSec").jsonPrimitive.int

            val actualSeed = "$deviceId:$startLocalDate"
            assertEquals("$name seed", expectedSeed, actualSeed)

            val actualHex = MessageDigest.getInstance("SHA-256")
                .digest(actualSeed.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            assertEquals("$name sha256Hex", expectedHex, actualHex)

            val actualJitter = ScheduleEvaluator.jitterSeconds(deviceId, startLocalDate)
            assertEquals("$name jitterSec", expectedJitter, actualJitter)
            assertTrue("$name range 0..300", actualJitter in 0..300)
        }
    }

    @Test
    fun `all 15 timeline DST overnight and wire-pair vectors match exact instants`() {
        val timelineCases = protoVector("checkin-schedule.json").getValue("timeline").jsonArray
        assertEquals("expected 15 shared timeline vectors", 15, timelineCases.size)
        for (entry in timelineCases) {
            assertTimelineVector(entry.jsonObject)
        }
    }

    private fun assertTimelineVector(obj: JsonObject) {
        val name = obj.getValue("name").jsonPrimitive.content
        val window = ProtocolJson.json.decodeFromJsonElement(DailyTimeWindow.serializer(), obj.getValue("window"))
        val zone = ZoneId.of(obj.getValue("timeZone").jsonPrimitive.content)
        val deviceId = obj.getValue("deviceId").jsonPrimitive.content
        val nowZoned = ZonedDateTime.parse(obj.getValue("now").jsonPrimitive.content).toInstant()
        val nowUtc = Instant.parse(obj.getValue("nowUtc").jsonPrimitive.content)
        assertEquals("$name vector now == nowUtc", nowUtc, nowZoned)

        val expected = obj.getValue("expected").jsonObject
        val eval = ScheduleEvaluator.evaluate(ConfigCheckInSchedule(window = window), deviceId, nowUtc, zone)
        val expectedOpen = expected.getValue("effectiveOpen").jsonPrimitive.boolean
        assertEquals("$name effectiveOpen", expectedOpen, eval.effectiveOpen)

        if (expectedOpen) {
            assertOpenVector(name, expected, eval)
        } else {
            assertClosedVector(name, expected, eval)
        }

        val expectedQuietIn = expected.getValue("quietInSec").let {
            if (it is JsonNull) null else it.jsonPrimitive.long
        }
        val expectedQuietFor = expected.getValue("quietForSec").let {
            if (it is JsonNull) null else it.jsonPrimitive.long
        }
        assertEquals("$name quietInSec", expectedQuietIn, eval.quietInSec)
        assertEquals("$name quietForSec", expectedQuietFor, eval.quietForSec)
    }

    private fun assertOpenVector(name: String, expected: JsonObject, eval: ScheduleEvaluator.ScheduleEvaluation) {
        val cur = eval.currentOpening
        assertNotNull("$name currentOpening", cur)
        assertEquals(
            "$name startLocalDate",
            LocalDate.parse(expected.getValue("startLocalDate").jsonPrimitive.content),
            cur!!.startLocalDate,
        )
        assertEquals("$name jitterSec", expected.getValue("jitterSec").jsonPrimitive.int, cur.jitterSec)
        assertEquals(
            "$name rawOpenAtUtc",
            Instant.parse(expected.getValue("rawOpenAtUtc").jsonPrimitive.content),
            cur.rawOpenAt,
        )
        assertEquals(
            "$name effectiveOpenAtUtc",
            Instant.parse(expected.getValue("effectiveOpenAtUtc").jsonPrimitive.content),
            cur.effectiveOpenAt,
        )
        val expectedClose = Instant.parse(expected.getValue("closeAtUtc").jsonPrimitive.content)
        assertEquals("$name closeAtUtc", expectedClose, cur.closeAt)
        assertEquals("$name nextBoundaryAt == closeAt", expectedClose, eval.nextBoundaryAt)
        assertEquals(
            "$name nextEffectiveOpenAtUtc",
            Instant.parse(expected.getValue("nextEffectiveOpenAtUtc").jsonPrimitive.content),
            eval.nextOpening?.effectiveOpenAt,
        )
    }

    private fun assertClosedVector(name: String, expected: JsonObject, eval: ScheduleEvaluator.ScheduleEvaluation) {
        assertNull("$name currentOpening when closed", eval.currentOpening)
        val next = eval.nextOpening
        assertNotNull("$name nextOpening", next)
        assertEquals(
            "$name nextStartLocalDate",
            LocalDate.parse(expected.getValue("nextStartLocalDate").jsonPrimitive.content),
            next!!.startLocalDate,
        )
        assertEquals("$name nextJitterSec", expected.getValue("nextJitterSec").jsonPrimitive.int, next.jitterSec)
        assertEquals(
            "$name nextRawOpenAtUtc",
            Instant.parse(expected.getValue("nextRawOpenAtUtc").jsonPrimitive.content),
            next.rawOpenAt,
        )
        val expectedNextEffective = Instant.parse(expected.getValue("nextEffectiveOpenAtUtc").jsonPrimitive.content)
        assertEquals("$name nextEffectiveOpenAtUtc", expectedNextEffective, next.effectiveOpenAt)
        assertEquals("$name nextBoundaryAt == nextEffectiveOpenAt", expectedNextEffective, eval.nextBoundaryAt)
    }

    @Test
    fun `unscheduled and invalid schedules evaluate as always open with no boundaries or wire pair`() {
        val now = Instant.parse("2026-03-02T10:00:00Z")
        val unscheduled = ScheduleEvaluator.evaluate(null, "dev-1", now, ZoneId.of("UTC"))
        assertEquals(ScheduleEvaluator.ScheduleEvaluation.Unscheduled, unscheduled)
        assertTrue(unscheduled.effectiveOpen)
        assertNull(unscheduled.nextBoundaryAt)
        assertNull(unscheduled.quietInSec)
        assertNull(unscheduled.quietForSec)

        val malformed = ScheduleEvaluator.evaluate(
            ConfigCheckInSchedule(window = null, malformed = true),
            "dev-1",
            now,
            ZoneId.of("UTC"),
        )
        assertEquals(ScheduleEvaluator.ScheduleEvaluation.Unscheduled, malformed)
    }

    @Test
    fun `opening jitter crossing midnight keeps start date seed and opens cleanly`() {
        // dev-vec-0098 on 2026-03-02 (Monday) has jitterSec = 300 (boundary vector).
        // Window Mon 23:58..01:00 -> rawOpenAt Mon 23:58:00Z, effectiveOpenAt Tue 00:03:00Z using Monday's seed.
        val schedule = ConfigCheckInSchedule(DailyTimeWindow(startMinute = 1438, endMinute = 60, days = listOf(1)))
        val utc = ZoneId.of("UTC")

        val duringJitterAfterMidnight = ScheduleEvaluator.evaluate(
            schedule,
            "dev-vec-0098",
            Instant.parse("2026-03-03T00:02:00Z"),
            utc,
        )
        assertFalse(duringJitterAfterMidnight.effectiveOpen)
        assertEquals(Instant.parse("2026-03-03T00:03:00Z"), duringJitterAfterMidnight.nextBoundaryAt)
        assertEquals(0L, duringJitterAfterMidnight.quietInSec)
        assertEquals(60L, duringJitterAfterMidnight.quietForSec)

        val atEffectiveOpen = ScheduleEvaluator.evaluate(
            schedule,
            "dev-vec-0098",
            Instant.parse("2026-03-03T00:03:00Z"),
            utc,
        )
        assertTrue(atEffectiveOpen.effectiveOpen)
        assertEquals(LocalDate.parse("2026-03-02"), atEffectiveOpen.currentOpening!!.startLocalDate)
        assertEquals(300, atEffectiveOpen.currentOpening!!.jitterSec)
        assertEquals(Instant.parse("2026-03-03T01:00:00Z"), atEffectiveOpen.nextBoundaryAt)
    }

    @Test
    fun `sub-second instant immediately before close keeps quietInSec strictly positive`() {
        val schedule = ConfigCheckInSchedule(DailyTimeWindow(startMinute = 435, endMinute = 945, days = listOf(1)))
        val zone = ZoneId.of("Africa/Johannesburg")
        // 400 ms before 15:45:00+02:00 (13:45:00Z)
        val now = Instant.parse("2026-03-02T13:44:59.600Z")
        val eval = ScheduleEvaluator.evaluate(schedule, "dev-vec-0002", now, zone)
        assertTrue(eval.effectiveOpen)
        assertEquals(1L, eval.quietInSec)
        assertNotNull(eval.quietForSec)
        assertTrue(eval.quietForSec!! > eval.quietInSec!!)
    }
}
