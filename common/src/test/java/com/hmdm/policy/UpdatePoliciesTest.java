/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.rest.json.agent.DesiredSystemUpdate;
import com.hmdm.testsupport.RepoRoot;
import org.junit.Test;

import java.io.File;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class UpdatePoliciesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode loadVectors() throws Exception {
        return MAPPER.readTree(new File(RepoRoot.get(), "proto/vectors/system-update-policy.json"));
    }

    @Test
    public void sharedVectorsValidCasesValidateAndRoundTrip() throws Exception {
        JsonNode valid = loadVectors().get("valid");
        assertTrue(valid.isArray() && valid.size() > 0);
        Configuration cfg = new Configuration();
        for (JsonNode entry : valid) {
            String name = entry.get("name").asText();
            JsonNode input = entry.get("input");
            ObjectNode normalized = UpdatePolicies.validateSystemUpdate(input, cfg);
            assertNotNull(name, normalized);
            ObjectNode reparsed = UpdatePolicies.validateSystemUpdate(normalized, cfg);
            assertEquals(name + ": canonical round-trip", normalized, reparsed);
            assertNotNull(name + ": toDesired", UpdatePolicies.toDesired(normalized));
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
            try {
                UpdatePolicies.validateSystemUpdate(input, cfg);
                fail(name + ": expected ValidationException");
            } catch (ValidationException expected) {
                assertTrue(name + ": error key prefix",
                        expected.getErrorKey().startsWith("error.policies.systemUpdate."));
            }
            assertNull(name + ": toDesired must return null", UpdatePolicies.toDesired(input));
        }
    }

    @Test
    public void acceptsAutomaticPostponeAndWindowedIncludingOvernight() {
        Configuration cfg = new Configuration();

        ObjectNode auto = MAPPER.createObjectNode().put("policy", "automatic");
        ObjectNode outAuto = UpdatePolicies.validateSystemUpdate(auto, cfg);
        assertEquals("automatic", outAuto.get("policy").asText());
        assertFalse(outAuto.has("windowStart"));
        assertFalse(outAuto.has("windowEnd"));
        assertFalse(outAuto.has("freezePeriods"));

        ObjectNode postpone = MAPPER.createObjectNode().put("policy", "postpone");
        ObjectNode outPostpone = UpdatePolicies.validateSystemUpdate(postpone, cfg);
        assertEquals("postpone", outPostpone.get("policy").asText());

        ObjectNode daytime = MAPPER.createObjectNode()
                .put("policy", "windowed")
                .put("windowStart", 120)
                .put("windowEnd", 300);
        ObjectNode outDaytime = UpdatePolicies.validateSystemUpdate(daytime, cfg);
        assertEquals("windowed", outDaytime.get("policy").asText());
        assertEquals(120, outDaytime.get("windowStart").asInt());
        assertEquals(300, outDaytime.get("windowEnd").asInt());

        // Overnight wrap (22:00 -> 04:00) is valid.
        ObjectNode overnight = MAPPER.createObjectNode()
                .put("policy", "windowed")
                .put("windowStart", 1320)
                .put("windowEnd", 240);
        ObjectNode outOvernight = UpdatePolicies.validateSystemUpdate(overnight, cfg);
        assertEquals(1320, outOvernight.get("windowStart").asInt());
        assertEquals(240, outOvernight.get("windowEnd").asInt());
    }

    @Test
    public void rejectsInvalidPolicyEnumAndUnknownFields() {
        Configuration cfg = new Configuration();
        expectError(UpdatePolicies.ERROR_INVALID, () -> UpdatePolicies.validateSystemUpdate(MAPPER.createArrayNode(), cfg));

        ObjectNode missingPolicy = MAPPER.createObjectNode();
        expectError(UpdatePolicies.ERROR_POLICY_INVALID, () -> UpdatePolicies.validateSystemUpdate(missingPolicy, cfg));

        ObjectNode badPolicy = MAPPER.createObjectNode().put("policy", "immediate");
        expectError(UpdatePolicies.ERROR_POLICY_INVALID, () -> UpdatePolicies.validateSystemUpdate(badPolicy, cfg));

        ObjectNode numericPolicy = MAPPER.createObjectNode().put("policy", 1);
        expectError(UpdatePolicies.ERROR_POLICY_INVALID, () -> UpdatePolicies.validateSystemUpdate(numericPolicy, cfg));

        ObjectNode extraKey = MAPPER.createObjectNode().put("policy", "automatic").put("unknownField", true);
        expectError(UpdatePolicies.ERROR_INVALID, () -> UpdatePolicies.validateSystemUpdate(extraKey, cfg));
    }

    @Test
    public void validatesWindowBoundsPresenceAndForbiddenOnNonWindowed() {
        Configuration cfg = new Configuration();

        ObjectNode missingBoth = MAPPER.createObjectNode().put("policy", "windowed");
        expectError(UpdatePolicies.ERROR_WINDOW_REQUIRED, () -> UpdatePolicies.validateSystemUpdate(missingBoth, cfg));

        ObjectNode missingEnd = MAPPER.createObjectNode().put("policy", "windowed").put("windowStart", 60);
        expectError(UpdatePolicies.ERROR_WINDOW_REQUIRED, () -> UpdatePolicies.validateSystemUpdate(missingEnd, cfg));

        ObjectNode equalStartEnd = MAPPER.createObjectNode()
                .put("policy", "windowed").put("windowStart", 120).put("windowEnd", 120);
        expectError(UpdatePolicies.ERROR_WINDOW_INVALID, () -> UpdatePolicies.validateSystemUpdate(equalStartEnd, cfg));

        ObjectNode negativeStart = MAPPER.createObjectNode()
                .put("policy", "windowed").put("windowStart", -1).put("windowEnd", 120);
        expectError(UpdatePolicies.ERROR_WINDOW_INVALID, () -> UpdatePolicies.validateSystemUpdate(negativeStart, cfg));

        ObjectNode outOfRangeEnd = MAPPER.createObjectNode()
                .put("policy", "windowed").put("windowStart", 0).put("windowEnd", 1440);
        expectError(UpdatePolicies.ERROR_WINDOW_INVALID, () -> UpdatePolicies.validateSystemUpdate(outOfRangeEnd, cfg));

        ObjectNode floatStart = MAPPER.createObjectNode()
                .put("policy", "windowed").put("windowStart", 120.5).put("windowEnd", 300);
        expectError(UpdatePolicies.ERROR_WINDOW_INVALID, () -> UpdatePolicies.validateSystemUpdate(floatStart, cfg));

        ObjectNode windowOnAuto = MAPPER.createObjectNode()
                .put("policy", "automatic").put("windowStart", 120).put("windowEnd", 300);
        expectError(UpdatePolicies.ERROR_WINDOW_FORBIDDEN, () -> UpdatePolicies.validateSystemUpdate(windowOnAuto, cfg));

        ObjectNode windowOnPostpone = MAPPER.createObjectNode()
                .put("policy", "postpone").put("windowStart", 0);
        expectError(UpdatePolicies.ERROR_WINDOW_FORBIDDEN, () -> UpdatePolicies.validateSystemUpdate(windowOnPostpone, cfg));
    }

    @Test
    public void normalizesEmptyFreezePeriodsToOmitted() {
        ObjectNode raw = MAPPER.createObjectNode().put("policy", "automatic");
        raw.putArray("freezePeriods");
        ObjectNode normalized = UpdatePolicies.validateSystemUpdate(raw, new Configuration());
        assertFalse(normalized.has("freezePeriods"));

        DesiredSystemUpdate desired = UpdatePolicies.toDesired(raw);
        assertNotNull(desired);
        assertNull(desired.getFreezePeriods());
    }

    @Test
    public void validatesFreezePeriodCalendarLengthAndLeapDay() {
        Configuration cfg = new Configuration();

        // Single-day period and exact 90-day period (Jan 1 .. Mar 31 in non-leap year = 90 days) are valid.
        ObjectNode oneDay = withFreeze("automatic", new String[][]{{"05-01", "05-01"}});
        assertEquals(1, UpdatePolicies.validateSystemUpdate(oneDay, cfg).get("freezePeriods").size());

        ObjectNode exact90 = withFreeze("automatic", new String[][]{{"01-01", "03-31"}});
        assertEquals(1, UpdatePolicies.validateSystemUpdate(exact90, cfg).get("freezePeriods").size());

        // 91 days (Jan 1 .. Apr 1) exceeds 90-day Android limit.
        ObjectNode tooLong91 = withFreeze("automatic", new String[][]{{"01-01", "04-01"}});
        expectError(UpdatePolicies.ERROR_FREEZE_TOO_LONG, () -> UpdatePolicies.validateSystemUpdate(tooLong91, cfg));

        // Year-wrapping period within 90 days (Nov 20 .. Jan 10 = 42 + 10 = 52 days) is valid.
        ObjectNode yearWrapOk = withFreeze("automatic", new String[][]{{"11-20", "01-10"}});
        assertEquals(1, UpdatePolicies.validateSystemUpdate(yearWrapOk, cfg).get("freezePeriods").size());

        // Year-wrapping period over 90 days (Oct 15 .. Jan 20 = 78 + 20 = 98 days) is rejected.
        ObjectNode yearWrapLong = withFreeze("automatic", new String[][]{{"10-15", "01-20"}});
        expectError(UpdatePolicies.ERROR_FREEZE_TOO_LONG, () -> UpdatePolicies.validateSystemUpdate(yearWrapLong, cfg));

        // 02-29 is a valid MonthDay (consistent with Android FreezePeriod); 02-29 -> 02-28 wraps full year (> 90d).
        ObjectNode leapOk = withFreeze("automatic", new String[][]{{"02-28", "02-29"}});
        assertEquals(1, UpdatePolicies.validateSystemUpdate(leapOk, cfg).get("freezePeriods").size());

        ObjectNode leapBackwards = withFreeze("automatic", new String[][]{{"02-29", "02-28"}});
        expectError(UpdatePolicies.ERROR_FREEZE_TOO_LONG, () -> UpdatePolicies.validateSystemUpdate(leapBackwards, cfg));

        // Invalid calendar dates and bad formats are rejected.
        for (String bad : new String[]{"02-30", "04-31", "13-01", "00-10", "1-01", "2026-01-01", ""}) {
            ObjectNode badDate = withFreeze("automatic", new String[][]{{bad, "05-05"}});
            expectError(UpdatePolicies.ERROR_FREEZE_INVALID, () -> UpdatePolicies.validateSystemUpdate(badDate, cfg));
        }

        // Unknown fields on a freeze period entry are rejected.
        ObjectNode extraFreezeField = MAPPER.createObjectNode().put("policy", "automatic");
        ArrayNode arr = extraFreezeField.putArray("freezePeriods");
        arr.addObject().put("start", "11-20").put("end", "12-31").put("label", "Holiday");
        expectError(UpdatePolicies.ERROR_FREEZE_INVALID, () -> UpdatePolicies.validateSystemUpdate(extraFreezeField, cfg));
    }

    @Test
    public void validatesFreezePeriodSeparationIncludingYearWrapAndMaxCount() {
        Configuration cfg = new Configuration();

        // Exact 60-day separation: Jan 1..Jan 10 (days 1..10), Mar 12..Mar 20 (days 71..79) -> gap = 71 - 10 - 1 = 60.
        ObjectNode exact60 = withFreeze("automatic", new String[][]{{"01-01", "01-10"}, {"03-12", "03-20"}});
        assertEquals(2, UpdatePolicies.validateSystemUpdate(exact60, cfg).get("freezePeriods").size());

        // 59-day separation: Jan 1..Jan 10 (days 1..10), Mar 11..Mar 20 (days 70..79) -> gap = 59.
        ObjectNode gap59 = withFreeze("automatic", new String[][]{{"01-01", "01-10"}, {"03-11", "03-20"}});
        expectError(UpdatePolicies.ERROR_FREEZE_TOO_CLOSE, () -> UpdatePolicies.validateSystemUpdate(gap59, cfg));

        // Year-wrap separation: Dec 1..Dec 31 and Jan 1..Jan 10 have 0-day gap across Dec 31 -> Jan 1.
        ObjectNode yearWrapTooClose = withFreeze("automatic", new String[][]{{"01-01", "01-10"}, {"12-01", "12-31"}});
        expectError(UpdatePolicies.ERROR_FREEZE_TOO_CLOSE, () -> UpdatePolicies.validateSystemUpdate(yearWrapTooClose, cfg));

        // Year-wrap exact 60-day separation: Nov 1 (day 305) -> Jan 1 (day 1): (365 - 305) + 0 = 60.
        ObjectNode yearWrapExact60 = withFreeze("automatic", new String[][]{{"01-01", "01-10"}, {"10-20", "11-01"}});
        assertEquals(2, UpdatePolicies.validateSystemUpdate(yearWrapExact60, cfg).get("freezePeriods").size());

        // Year-wrap 59-day separation: Nov 2 (day 306) -> Jan 1 (day 1): (365 - 306) + 0 = 59.
        ObjectNode yearWrap59 = withFreeze("automatic", new String[][]{{"01-01", "01-10"}, {"10-20", "11-02"}});
        expectError(UpdatePolicies.ERROR_FREEZE_TOO_CLOSE, () -> UpdatePolicies.validateSystemUpdate(yearWrap59, cfg));

        // One wrapping period + one non-wrapping period: Dec 1..Jan 15 (end day 15) + Mar 17..Mar 20 (start day 76) -> gap 60.
        ObjectNode wrapPlusNormalOk = withFreeze("automatic", new String[][]{{"12-01", "01-15"}, {"03-17", "03-20"}});
        assertEquals(2, UpdatePolicies.validateSystemUpdate(wrapPlusNormalOk, cfg).get("freezePeriods").size());

        // Dec 1..Jan 15 (end day 15) + Mar 16..Mar 20 (start day 75) -> gap 59.
        ObjectNode wrapPlusNormalClose = withFreeze("automatic", new String[][]{{"12-01", "01-15"}, {"03-16", "03-20"}});
        expectError(UpdatePolicies.ERROR_FREEZE_TOO_CLOSE, () -> UpdatePolicies.validateSystemUpdate(wrapPlusNormalClose, cfg));

        // Two wrapping periods always overlap across Dec 31 / Jan 1.
        ObjectNode twoWraps = withFreeze("automatic", new String[][]{{"12-01", "01-05"}, {"12-20", "01-10"}});
        expectError(UpdatePolicies.ERROR_FREEZE_TOO_CLOSE, () -> UpdatePolicies.validateSystemUpdate(twoWraps, cfg));

        // Max 10 freeze periods rejected at 11.
        ObjectNode eleven = MAPPER.createObjectNode().put("policy", "automatic");
        ArrayNode arr = eleven.putArray("freezePeriods");
        for (int i = 0; i < 11; i++) {
            arr.addObject().put("start", "01-01").put("end", "01-01");
        }
        expectError(UpdatePolicies.ERROR_FREEZE_TOO_MANY, () -> UpdatePolicies.validateSystemUpdate(eleven, cfg));
    }

    @Test
    public void toDesiredReturnsNullForMissingOrInvalid() {
        assertNull(UpdatePolicies.toDesired(null));
        assertNull(UpdatePolicies.toDesired(MAPPER.nullNode()));
        assertNull(UpdatePolicies.toDesired(MAPPER.createObjectNode().put("policy", "bogus")));
        JsonNode valid = withFreeze("windowed", new String[][]{{"11-20", "12-31"}});
        ((ObjectNode) valid).put("windowStart", 120).put("windowEnd", 300);
        DesiredSystemUpdate d = UpdatePolicies.toDesired(valid);
        assertNotNull(d);
        assertEquals("windowed", d.getPolicy());
        assertEquals(Integer.valueOf(120), d.getWindowStart());
        assertEquals(Integer.valueOf(300), d.getWindowEnd());
        assertEquals(1, d.getFreezePeriods().size());
        assertEquals("11-20", d.getFreezePeriods().get(0).getStart());
        assertEquals("12-31", d.getFreezePeriods().get(0).getEnd());
    }

    @Test
    public void formatsFreezePeriodsWithAsciiDigitsUnderNonLatinLocale() {
        Locale previous = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG"));
            ObjectNode raw = withFreeze("windowed", new String[][]{{"02-29", "03-15"}, {"11-01", "12-15"}});
            raw.put("windowStart", 120).put("windowEnd", 300);

            JsonNode normalized = UpdatePolicies.validateSystemUpdate(raw, new Configuration());
            assertNotNull(normalized);
            assertEquals("02-29", normalized.get("freezePeriods").get(0).get("start").asText());
            assertEquals("03-15", normalized.get("freezePeriods").get(0).get("end").asText());
            assertEquals("11-01", normalized.get("freezePeriods").get(1).get("start").asText());
            assertEquals("12-15", normalized.get("freezePeriods").get(1).get("end").asText());

            DesiredSystemUpdate desired = UpdatePolicies.toDesired(normalized);
            assertNotNull(desired);
            assertEquals(2, desired.getFreezePeriods().size());
            assertEquals("02-29", desired.getFreezePeriods().get(0).getStart());
            assertEquals("03-15", desired.getFreezePeriods().get(0).getEnd());
            assertEquals("11-01", desired.getFreezePeriods().get(1).getStart());
            assertEquals("12-15", desired.getFreezePeriods().get(1).getEnd());
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previous);
        }
    }

    private static ObjectNode withFreeze(String policy, String[][] pairs) {
        ObjectNode root = MAPPER.createObjectNode().put("policy", policy);
        ArrayNode arr = root.putArray("freezePeriods");
        for (String[] pair : pairs) {
            arr.addObject().put("start", pair[0]).put("end", pair[1]);
        }
        return root;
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
