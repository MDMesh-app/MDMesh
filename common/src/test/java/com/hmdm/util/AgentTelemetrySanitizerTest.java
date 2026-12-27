/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.util.AgentTelemetrySanitizer.SanitizedLocation;
import com.hmdm.util.AgentTelemetrySanitizer.SanitizedTelemetry;
import org.junit.Test;

import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Pure unit tests for {@link AgentTelemetrySanitizer}. */
public class AgentTelemetrySanitizerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long NOW = 1_766_700_000_000L; // 2025-12-25T22:40:00Z

    @Test
    public void batteryClampedOutsideZeroToHundred() {
        assertNull(AgentTelemetrySanitizer.sanitizeBattery(null));
        assertNull(AgentTelemetrySanitizer.sanitizeBattery(-1));
        assertNull(AgentTelemetrySanitizer.sanitizeBattery(-999));
        assertNull(AgentTelemetrySanitizer.sanitizeBattery(101));
        assertNull(AgentTelemetrySanitizer.sanitizeBattery(99_999));
        assertEquals(Integer.valueOf(0), AgentTelemetrySanitizer.sanitizeBattery(0));
        assertEquals(Integer.valueOf(42), AgentTelemetrySanitizer.sanitizeBattery(42));
        assertEquals(Integer.valueOf(100), AgentTelemetrySanitizer.sanitizeBattery(100));
    }

    @Test
    public void timestampsClampNonPositiveAndFarFutureWhilePreservingLegacyPositiveEpochs() {
        long skewLimit = NOW + AgentTelemetrySanitizer.MAX_FUTURE_SKEW_MS;

        // Small positive synthetic/offline epochs (checkin.json 123, tests 1L) are preserved.
        assertEquals(Long.valueOf(1L), AgentTelemetrySanitizer.sanitizeTimestamp(1L, NOW, true));
        assertEquals(Long.valueOf(123L), AgentTelemetrySanitizer.sanitizeTimestamp(123L, NOW, false));
        assertEquals(Long.valueOf(NOW), AgentTelemetrySanitizer.sanitizeTimestamp(NOW, NOW, true));
        assertEquals(Long.valueOf(skewLimit), AgentTelemetrySanitizer.sanitizeTimestamp(skewLimit, NOW, true));

        // Zero, negative, null, and > now + 5m are clamped.
        assertEquals(Long.valueOf(NOW), AgentTelemetrySanitizer.sanitizeTimestamp(null, NOW, true));
        assertNull(AgentTelemetrySanitizer.sanitizeTimestamp(null, NOW, false));
        assertEquals(Long.valueOf(NOW), AgentTelemetrySanitizer.sanitizeTimestamp(0L, NOW, true));
        assertNull(AgentTelemetrySanitizer.sanitizeTimestamp(0L, NOW, false));
        assertEquals(Long.valueOf(NOW), AgentTelemetrySanitizer.sanitizeTimestamp(-5L, NOW, true));
        assertNull(AgentTelemetrySanitizer.sanitizeTimestamp(-5L, NOW, false));
        assertEquals(Long.valueOf(NOW), AgentTelemetrySanitizer.sanitizeTimestamp(skewLimit + 1L, NOW, true));
        assertNull(AgentTelemetrySanitizer.sanitizeTimestamp(skewLimit + 1L, NOW, false));
        assertEquals(Long.valueOf(NOW), AgentTelemetrySanitizer.sanitizeTimestamp(Long.MAX_VALUE, NOW, true));
        assertNull(AgentTelemetrySanitizer.sanitizeTimestamp(4_102_444_800_000L, NOW, false));
    }

    @Test
    public void locationDropsNonNumericNonFiniteAndOutOfRangeCoordinates() throws Exception {
        // Non-numeric strings must NOT coerce to (0.0, 0.0) Null Island.
        assertFalse(AgentTelemetrySanitizer.sanitizeLocation(
                MAPPER.readTree("{\"lat\":\"abc\",\"lon\":\"def\"}"), NOW).isPresent());
        assertFalse(AgentTelemetrySanitizer.sanitizeLocation(
                MAPPER.readTree("{\"lat\":true,\"lon\":false}"), NOW).isPresent());
        assertFalse(AgentTelemetrySanitizer.sanitizeLocation(
                MAPPER.readTree("{\"lat\":null,\"lon\":10.0}"), NOW).isPresent());
        assertFalse(AgentTelemetrySanitizer.sanitizeLocation(
                MAPPER.readTree("{\"lat\":999,\"lon\":-999}"), NOW).isPresent());
        assertFalse(AgentTelemetrySanitizer.sanitizeLocation(
                MAPPER.readTree("{\"lat\":90.0001,\"lon\":0}"), NOW).isPresent());
        assertFalse(AgentTelemetrySanitizer.sanitizeLocation(
                MAPPER.readTree("{\"lat\":-90.0001,\"lon\":0}"), NOW).isPresent());
        assertFalse(AgentTelemetrySanitizer.sanitizeLocation(
                MAPPER.readTree("{\"lat\":0,\"lon\":180.0001}"), NOW).isPresent());
        assertFalse(AgentTelemetrySanitizer.sanitizeLocation(
                MAPPER.readTree("{\"lat\":0,\"lon\":-180.0001}"), NOW).isPresent());

        // Non-finite doubles (NaN / Infinity) constructed programmatically.
        ObjectNode nanLoc = JsonNodeFactory.instance.objectNode();
        nanLoc.put("lat", Double.NaN);
        nanLoc.put("lon", 0.0);
        assertFalse(AgentTelemetrySanitizer.sanitizeLocation(nanLoc, NOW).isPresent());

        ObjectNode infLoc = JsonNodeFactory.instance.objectNode();
        infLoc.put("lat", 10.0);
        infLoc.put("lon", Double.POSITIVE_INFINITY);
        assertFalse(AgentTelemetrySanitizer.sanitizeLocation(infLoc, NOW).isPresent());
    }

    @Test
    public void locationAcceptsBoundaryCoordinatesAndSanitizesSubfields() throws Exception {
        // Boundary coordinates and valid subfields.
        Optional<SanitizedLocation> boundary = AgentTelemetrySanitizer.sanitizeLocation(
                MAPPER.readTree("{\"lat\":-90.0,\"lon\":180.0,\"accuracyM\":12.5,\"provider\":\"fused\",\"capturedAt\":123}"),
                NOW);
        assertTrue(boundary.isPresent());
        assertEquals(-90.0, boundary.get().getLat(), 0.0);
        assertEquals(180.0, boundary.get().getLon(), 0.0);
        assertEquals(12.5f, boundary.get().getAccuracyM(), 0.0f);
        assertEquals("fused", boundary.get().getProvider());
        assertEquals(123L, boundary.get().getCapturedAt());
        assertFalse(boundary.get().isCapturedAtClamped());

        // Invalid accuracyM, invalid provider, and year-2100 capturedAt are sanitized while keeping the valid fix.
        Optional<SanitizedLocation> cleaned = AgentTelemetrySanitizer.sanitizeLocation(
                MAPPER.readTree("{\"lat\":37.77,\"lon\":-122.42,\"accuracyM\":-50,\"provider\":\"<script>\",\"capturedAt\":4102444800000}"),
                NOW);
        assertTrue(cleaned.isPresent());
        assertEquals(37.77, cleaned.get().getLat(), 0.0);
        assertEquals(-122.42, cleaned.get().getLon(), 0.0);
        assertNull(cleaned.get().getAccuracyM());
        assertNull(cleaned.get().getProvider());
        assertEquals(NOW, cleaned.get().getCapturedAt());
        assertTrue(cleaned.get().isCapturedAtClamped());

        // Non-finite and > 1_000_000 accuracyM are dropped.
        ObjectNode hugeAcc = JsonNodeFactory.instance.objectNode();
        hugeAcc.put("lat", 1.0);
        hugeAcc.put("lon", 2.0);
        hugeAcc.put("accuracyM", 1_000_000.1);
        Optional<SanitizedLocation> hugeAccRes = AgentTelemetrySanitizer.sanitizeLocation(hugeAcc, NOW);
        assertTrue(hugeAccRes.isPresent());
        assertNull(hugeAccRes.get().getAccuracyM());
        assertEquals(NOW, hugeAccRes.get().getCapturedAt());
        assertTrue(hugeAccRes.get().isCapturedAtClamped());
    }

    @Test
    public void telemetryStripsRealNulWithoutCorruptingLiteralBackslashU0000() throws Exception {
        // Real U+0000 in values, nested arrays, and field names is stripped; literal 6-char "\u0000" stays valid JSON.
        ObjectNode root = JsonNodeFactory.instance.objectNode();
        root.put("bad\0key", "hello\0world");
        root.put("literal", "\\u0000");
        root.putArray("arr").add("a\0b").add("\\u0000");

        SanitizedTelemetry res = AgentTelemetrySanitizer.sanitizeTelemetry(root, NOW);
        assertFalse(res.isOversized());
        assertNotNull(res.getTelemetryJson());
        assertFalse("serialized JSON must contain no raw NUL", res.getTelemetryJson().contains("\0"));
        assertFalse("serialized JSON must contain no unescaped \\u0000",
                res.getTelemetryJson().matches(".*(?<!\\\\)\\\\u0000.*"));

        // Must re-parse cleanly as valid JSON and preserve the literal 6 characters "\u0000".
        JsonNode reparsed = MAPPER.readTree(res.getTelemetryJson());
        assertEquals("helloworld", reparsed.get("badkey").asText());
        assertEquals("\\u0000", reparsed.get("literal").asText());
        assertEquals("ab", reparsed.get("arr").get(0).asText());
        assertEquals("\\u0000", reparsed.get("arr").get(1).asText());
    }

    @Test
    public void telemetryDropsInvalidLocationFromStoredJsonAndMatchesSanitizedLocation() throws Exception {
        JsonNode invalidTel = MAPPER.readTree(
                "{\"dynamic\":{\"batteryPct\":80,\"location\":{\"lat\":999,\"lon\":-999,\"accuracyM\":-50}}}");
        SanitizedTelemetry invalidRes = AgentTelemetrySanitizer.sanitizeTelemetry(invalidTel, NOW);
        assertFalse(invalidRes.getLocation().isPresent());
        JsonNode invalidStored = MAPPER.readTree(invalidRes.getTelemetryJson());
        assertEquals(80, invalidStored.path("dynamic").path("batteryPct").asInt());
        assertTrue("invalid dynamic.location must be removed from stored telemetry",
                invalidStored.path("dynamic").path("location").isMissingNode());

        JsonNode futureTel = MAPPER.readTree(
                "{\"dynamic\":{\"location\":{\"lat\":37.77,\"lon\":-122.42,\"accuracyM\":-5,\"provider\":\"bad!\",\"capturedAt\":4102444800000,\"bearing\":180}}}");
        SanitizedTelemetry futureRes = AgentTelemetrySanitizer.sanitizeTelemetry(futureTel, NOW);
        assertTrue(futureRes.getLocation().isPresent());
        assertEquals(NOW, futureRes.getLocation().get().getCapturedAt());
        JsonNode futureStored = MAPPER.readTree(futureRes.getTelemetryJson());
        JsonNode loc = futureStored.path("dynamic").path("location");
        assertEquals(NOW, loc.get("capturedAt").asLong());
        assertFalse(loc.has("accuracyM"));
        assertFalse(loc.has("provider"));
        assertEquals("unknown future fields are preserved (ADR-0009)", 180, loc.get("bearing").asInt());
    }

    @Test
    public void oversizedTelemetryIsDroppedWhileKeepingSanitizedLocation() {
        ObjectNode root = JsonNodeFactory.instance.objectNode();
        StringBuilder big = new StringBuilder(AgentTelemetrySanitizer.MAX_TELEMETRY_CHARS + 100);
        for (int i = 0; i < AgentTelemetrySanitizer.MAX_TELEMETRY_CHARS + 100; i++) {
            big.append('a');
        }
        root.put("blob", big.toString());
        ObjectNode loc = root.putObject("dynamic").putObject("location");
        loc.put("lat", 10.0);
        loc.put("lon", 20.0);
        loc.put("capturedAt", NOW);

        SanitizedTelemetry res = AgentTelemetrySanitizer.sanitizeTelemetry(root, NOW);
        assertTrue(res.isOversized());
        assertNull(res.getTelemetryJson());
        assertTrue(res.getLocation().isPresent());
        assertEquals(10.0, res.getLocation().get().getLat(), 0.0);
    }
}
