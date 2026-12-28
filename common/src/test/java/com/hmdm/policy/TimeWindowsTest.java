/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.testsupport.RepoRoot;
import org.junit.Test;

import java.io.File;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Verifies {@link TimeWindows} and {@link DailyTimeWindow} against {@code proto/vectors/daily-time-window.json}. */
public class TimeWindowsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode loadVectors() throws Exception {
        return MAPPER.readTree(new File(RepoRoot.get(), "proto/vectors/daily-time-window.json"));
    }

    @Test
    public void validVectorsParseAndRoundTrip() throws Exception {
        JsonNode valid = loadVectors().get("valid");
        assertTrue(valid.isArray() && valid.size() > 0);
        for (JsonNode entry : valid) {
            String name = entry.get("name").asText();
            JsonNode input = entry.get("input");
            DailyTimeWindow parsed = TimeWindows.parse(input);
            assertNotNull(name, parsed);
            assertEquals(name + ": startMinute", input.get("startMinute").intValue(), parsed.startMinute());
            assertEquals(name + ": endMinute", input.get("endMinute").intValue(), parsed.endMinute());
            if (!input.has("days") || input.get("days").isNull()) {
                assertNull(name + ": days", parsed.days());
            } else {
                assertEquals(name + ": days size", input.get("days").size(), parsed.days().size());
            }
            ObjectNode json = TimeWindows.toJson(parsed, MAPPER);
            DailyTimeWindow reparsed = TimeWindows.parse(json);
            assertEquals(name + ": reparsed startMinute", parsed.startMinute(), reparsed.startMinute());
            assertEquals(name + ": reparsed endMinute", parsed.endMinute(), reparsed.endMinute());
            assertEquals(name + ": reparsed days", parsed.days(), reparsed.days());
            assertEquals(name + ": round-trip", parsed, reparsed);
        }
    }

    @Test
    public void invalidVectorsThrowInvalidValue() throws Exception {
        JsonNode invalid = loadVectors().get("invalid");
        assertTrue(invalid.isArray() && invalid.size() > 0);
        for (JsonNode entry : invalid) {
            String name = entry.get("name").asText();
            JsonNode input = entry.get("input");
            try {
                TimeWindows.parse(input);
                fail(name + ": expected ValidationException(" + CorePolicies.ERROR_INVALID_VALUE + ")");
            } catch (ValidationException e) {
                assertEquals(name, CorePolicies.ERROR_INVALID_VALUE, e.getErrorKey());
            }
        }
    }

    @Test
    public void containsVectorsMatchExpected() throws Exception {
        JsonNode cases = loadVectors().get("contains");
        assertTrue(cases.isArray() && cases.size() > 0);
        for (JsonNode entry : cases) {
            String name = entry.get("name").asText();
            DailyTimeWindow window = TimeWindows.parse(entry.get("window"));
            int day = entry.get("day").intValue();
            int minute = entry.get("minute").intValue();
            boolean expected = entry.get("expected").booleanValue();
            assertEquals(name, expected, window.contains(day, minute));
        }
    }

    @Test
    public void toJsonCanonicalizesDaysInAscendingOrder() {
        DailyTimeWindow window = new DailyTimeWindow(1320, 240, Arrays.asList(5, 1, 3));
        ObjectNode json = TimeWindows.toJson(window, MAPPER);
        assertEquals(1320, json.get("startMinute").intValue());
        assertEquals(240, json.get("endMinute").intValue());
        assertEquals("[1,3,5]", json.get("days").toString());

        DailyTimeWindow everyDay = new DailyTimeWindow(480, 1020, null);
        ObjectNode everyDayJson = TimeWindows.toJson(everyDay, MAPPER);
        assertFalse(everyDayJson.has("days"));
    }
}
