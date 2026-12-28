/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.rest.json.agent.DesiredSystemSettings;
import com.hmdm.testsupport.RepoRoot;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class SystemPoliciesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode loadVectors() throws Exception {
        return MAPPER.readTree(new File(RepoRoot.get(), "proto/vectors/system-settings.json"));
    }

    @Test
    public void sharedVectorsValidCasesValidateAndRoundTrip() throws Exception {
        JsonNode valid = loadVectors().get("valid");
        assertTrue(valid.isArray() && valid.size() > 0);
        Configuration cfg = new Configuration();
        for (JsonNode entry : valid) {
            String name = entry.get("name").asText();
            JsonNode input = entry.get("input");
            boolean empty = entry.has("empty") && entry.get("empty").asBoolean();
            ObjectNode normalized = SystemPolicies.validateSystem(input, cfg);
            if (empty) {
                assertNull(name + ": empty input must normalize to null", normalized);
                assertNull(name + ": toDesired must return null", SystemPolicies.toDesired(input));
            } else {
                assertNotNull(name, normalized);
                assertEquals(name + ": canonical round-trip", normalized,
                        SystemPolicies.validateSystem(normalized, cfg));
                assertNotNull(name + ": toDesired", SystemPolicies.toDesired(normalized));
            }
        }
    }

    @Test
    public void sharedVectorsInvalidCasesAreRejected() throws Exception {
        JsonNode invalid = loadVectors().get("invalid");
        assertTrue(invalid.isArray() && invalid.size() > 0);
        Configuration cfg = new Configuration();
        for (JsonNode entry : invalid) {
            String name = entry.get("name").asText();
            JsonNode input = entry.get("input");
            String expectedKey = entry.get("errorKey").asText();
            try {
                SystemPolicies.validateSystem(input, cfg);
                fail(name + ": expected ValidationException(" + expectedKey + ")");
            } catch (ValidationException expected) {
                assertEquals(name + ": errorKey", expectedKey, expected.getErrorKey());
            }
            assertNull(name + ": toDesired must return null", SystemPolicies.toDesired(input));
        }
    }

    @Test
    public void emptyObjectOrAllNullsNormalizesToNull() {
        Configuration cfg = new Configuration();
        assertNull(SystemPolicies.validateSystem(MAPPER.createObjectNode(), cfg));

        ObjectNode allNulls = MAPPER.createObjectNode();
        allNulls.putNull("screenTimeout");
        allNulls.putNull("timeZone");
        allNulls.putNull("autoTime");
        allNulls.putNull("autoBrightness");
        allNulls.putNull("brightness");
        allNulls.putNull("keepScreenOn");
        assertNull(SystemPolicies.validateSystem(allNulls, cfg));

        assertNull(SystemPolicies.toDesired(null));
        assertNull(SystemPolicies.toDesired(MAPPER.createObjectNode()));
        assertNull(SystemPolicies.toDesired(allNulls));
    }

    @Test
    public void validatesAllSubKeysAtValidBoundaries() {
        Configuration cfg = new Configuration();
        ObjectNode raw = MAPPER.createObjectNode();
        raw.put("screenTimeout", 15);
        raw.put("timeZone", "America/New_York");
        raw.put("autoTime", true);
        raw.put("autoBrightness", false);
        raw.put("brightness", 0);
        raw.put("keepScreenOn", true);

        ObjectNode out = SystemPolicies.validateSystem(raw, cfg);
        assertNotNull(out);
        assertEquals(15, out.get("screenTimeout").asInt());
        assertEquals("America/New_York", out.get("timeZone").asText());
        assertTrue(out.get("autoTime").booleanValue());
        assertFalse(out.get("autoBrightness").booleanValue());
        assertEquals(0, out.get("brightness").asInt());
        assertTrue(out.get("keepScreenOn").booleanValue());

        ObjectNode upper = MAPPER.createObjectNode();
        upper.put("screenTimeout", 3600);
        upper.put("timeZone", "UTC");
        upper.put("autoTime", false);
        upper.put("autoBrightness", true);
        upper.put("brightness", 100);
        upper.put("keepScreenOn", false);

        DesiredSystemSettings desired = SystemPolicies.toDesired(SystemPolicies.validateSystem(upper, cfg));
        assertNotNull(desired);
        assertEquals(Integer.valueOf(3600), desired.getScreenTimeout());
        assertEquals("UTC", desired.getTimeZone());
        assertEquals(Boolean.FALSE, desired.getAutoTime());
        assertEquals(Boolean.TRUE, desired.getAutoBrightness());
        assertEquals(Integer.valueOf(100), desired.getBrightness());
        assertEquals(Boolean.FALSE, desired.getKeepScreenOn());
    }

    @Test
    public void stripsNullSubKeysWhilePreservingSetSubKeys() {
        Configuration cfg = new Configuration();
        ObjectNode raw = MAPPER.createObjectNode();
        raw.put("screenTimeout", 60);
        raw.putNull("timeZone");
        raw.putNull("brightness");

        ObjectNode out = SystemPolicies.validateSystem(raw, cfg);
        assertNotNull(out);
        assertEquals(1, out.size());
        assertEquals(60, out.get("screenTimeout").asInt());
        assertFalse(out.has("timeZone"));
        assertFalse(out.has("brightness"));
    }

    @Test
    public void rejectsNonObjectAndUnknownSubKeys() {
        Configuration cfg = new Configuration();
        expectError(SystemPolicies.ERROR_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.valueToTree("UTC"), cfg));
        expectError(SystemPolicies.ERROR_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createArrayNode(), cfg));
        expectError(SystemPolicies.ERROR_INVALID,
                () -> SystemPolicies.validateSystem(
                        MAPPER.createObjectNode().put("unknownSubKey", true), cfg));
    }

    @Test
    public void rejectsInvalidScreenTimeout() {
        Configuration cfg = new Configuration();
        expectError(SystemPolicies.ERROR_SCREEN_TIMEOUT_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("screenTimeout", 14), cfg));
        expectError(SystemPolicies.ERROR_SCREEN_TIMEOUT_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("screenTimeout", 3601), cfg));
        expectError(SystemPolicies.ERROR_SCREEN_TIMEOUT_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("screenTimeout", 30.5), cfg));
        expectError(SystemPolicies.ERROR_SCREEN_TIMEOUT_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("screenTimeout", "60"), cfg));
        expectError(SystemPolicies.ERROR_SCREEN_TIMEOUT_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("screenTimeout", true), cfg));
    }

    @Test
    public void rejectsInvalidTimeZone() {
        Configuration cfg = new Configuration();
        expectError(SystemPolicies.ERROR_TIME_ZONE_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("timeZone", ""), cfg));
        expectError(SystemPolicies.ERROR_TIME_ZONE_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("timeZone", "Not/A_Zone"), cfg));
        expectError(SystemPolicies.ERROR_TIME_ZONE_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("timeZone", " UTC "), cfg));
        expectError(SystemPolicies.ERROR_TIME_ZONE_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("timeZone", 123), cfg));
    }

    @Test
    public void rejectsInvalidBrightness() {
        Configuration cfg = new Configuration();
        expectError(SystemPolicies.ERROR_BRIGHTNESS_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("brightness", -1), cfg));
        expectError(SystemPolicies.ERROR_BRIGHTNESS_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("brightness", 101), cfg));
        expectError(SystemPolicies.ERROR_BRIGHTNESS_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("brightness", 50.5), cfg));
        expectError(SystemPolicies.ERROR_BRIGHTNESS_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("brightness", "50"), cfg));
    }

    @Test
    public void rejectsNonBooleanFlags() {
        Configuration cfg = new Configuration();
        expectError(SystemPolicies.ERROR_AUTO_TIME_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("autoTime", "true"), cfg));
        expectError(SystemPolicies.ERROR_AUTO_TIME_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("autoTime", 1), cfg));
        expectError(SystemPolicies.ERROR_AUTO_BRIGHTNESS_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("autoBrightness", "false"), cfg));
        expectError(SystemPolicies.ERROR_KEEP_SCREEN_ON_INVALID,
                () -> SystemPolicies.validateSystem(MAPPER.createObjectNode().put("keepScreenOn", 7), cfg));
    }

    private static void expectError(String expectedKey, Runnable action) {
        try {
            action.run();
            fail("Expected ValidationException(" + expectedKey + ")");
        } catch (ValidationException e) {
            assertEquals(expectedKey, e.getErrorKey());
        }
    }
}
