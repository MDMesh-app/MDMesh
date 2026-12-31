/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.extension.DesiredConfigContributor;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.IconSize;
import com.hmdm.persistence.domain.RequestUpdatesType;
import com.hmdm.rest.json.agent.AgentCheckInRequest;
import com.hmdm.rest.json.agent.AgentDeviceState;
import com.hmdm.rest.json.agent.DesiredCheckInSchedule;
import com.hmdm.rest.json.agent.DesiredConfig;
import com.hmdm.testsupport.RepoRoot;
import com.hmdm.util.ConfigSections;
import com.hmdm.util.DesiredConfigBuilder;
import org.junit.Test;

import java.io.File;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Scanner;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies {@link ConnectivitySchedulePolicies}, {@link DesiredCheckInSchedule}, {@link DesiredConfig},
 * {@link ConfigSections}, and {@link AgentDeviceState} against {@code proto/vectors/checkin-schedule.json}.
 */
public class ConnectivitySchedulePoliciesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long MAX_WIRE_QUIET_HORIZON_SEC = 8L * 86_400L;

    private static JsonNode loadVectors() throws Exception {
        return MAPPER.readTree(new File(RepoRoot.get(), "proto/vectors/checkin-schedule.json"));
    }

    private static String contractResource(String name) {
        InputStream in = ConnectivitySchedulePoliciesTest.class.getResourceAsStream("/contract/v1/" + name);
        return new Scanner(in, StandardCharsets.UTF_8.name()).useDelimiter("\\A").next().trim();
    }

    @Test
    public void validVectorsCanonicalizeRoundTripAndProject() throws Exception {
        JsonNode valid = loadVectors().get("valid");
        assertTrue(valid.isArray() && valid.size() > 0);
        for (JsonNode entry : valid) {
            String name = entry.get("name").asText();
            JsonNode input = entry.get("input");
            JsonNode expected = entry.get("expected");

            ObjectNode normalized = ConnectivitySchedulePolicies.validateCheckInSchedule(input, null);
            assertEquals(name + ": canonical JSON", expected, normalized);

            ObjectNode roundTripped = ConnectivitySchedulePolicies.validateCheckInSchedule(normalized, null);
            assertEquals(name + ": round-trip", normalized, roundTripped);

            DesiredCheckInSchedule desired = ConnectivitySchedulePolicies.toDesired(input);
            assertNotNull(name + ": projected", desired);
            assertNotNull(name + ": projected window", desired.getWindow());
            assertEquals(name + ": projected JSON", expected, MAPPER.valueToTree(desired));
        }
    }

    @Test
    public void invalidVectorsAreRejectedAndProjectToNull() throws Exception {
        JsonNode invalid = loadVectors().get("invalid");
        assertTrue(invalid.isArray() && invalid.size() > 0);
        for (JsonNode entry : invalid) {
            String name = entry.get("name").asText();
            JsonNode input = entry.get("input");
            try {
                ConnectivitySchedulePolicies.validateCheckInSchedule(input, null);
                fail(name + ": expected ValidationException");
            } catch (ValidationException e) {
                assertTrue(name + ": unexpected key " + e.getErrorKey(),
                        e.getErrorKey().startsWith("error.policies.checkInSchedule."));
            }
            assertNull(name + ": toDesired should fail closed to null",
                    ConnectivitySchedulePolicies.toDesired(input));
        }
    }

    @Test
    public void specificValidationErrorKeys() throws Exception {
        assertErrorKey("{}", ConnectivitySchedulePolicies.ERROR_WINDOW_REQUIRED);
        assertErrorKey("{\"window\":null}", ConnectivitySchedulePolicies.ERROR_WINDOW_REQUIRED);
        assertErrorKey("{\"window\":{\"days\":[1],\"startMinute\":420,\"endMinute\":480},\"intervalMin\":15}",
                ConnectivitySchedulePolicies.ERROR_INVALID);
        assertErrorKey("{\"window\":\"07:00-08:00\"}", ConnectivitySchedulePolicies.ERROR_WINDOW_INVALID);
        assertErrorKey("{\"window\":{\"startMinute\":420,\"endMinute\":480}}",
                ConnectivitySchedulePolicies.ERROR_DAYS_REQUIRED);
        assertErrorKey("{\"window\":{\"days\":[],\"startMinute\":420,\"endMinute\":480}}",
                ConnectivitySchedulePolicies.ERROR_DAYS_REQUIRED);
        assertErrorKey("{\"window\":{\"days\":[1,1],\"startMinute\":420,\"endMinute\":480}}",
                ConnectivitySchedulePolicies.ERROR_WINDOW_INVALID);
        assertErrorKey("{\"window\":{\"days\":[1],\"startMinute\":420,\"endMinute\":479}}",
                ConnectivitySchedulePolicies.ERROR_DURATION_INVALID);
        assertErrorKey("{\"window\":{\"days\":[1],\"startMinute\":0,\"endMinute\":1381}}",
                ConnectivitySchedulePolicies.ERROR_DURATION_INVALID);
    }

    private static void assertErrorKey(String json, String expectedKey) throws Exception {
        try {
            ConnectivitySchedulePolicies.validateCheckInSchedule(MAPPER.readTree(json), null);
            fail("Expected " + expectedKey + " for " + json);
        } catch (ValidationException e) {
            assertEquals(json, expectedKey, e.getErrorKey());
        }
    }

    @Test
    public void corePoliciesAcceptsCanonicalCheckInScheduleAndRejectsInvalidWrites() throws Exception {
        ObjectNode raw = MAPPER.createObjectNode();
        raw.set(CorePolicies.KEY_CHECK_IN_SCHEDULE,
                MAPPER.readTree("{\"window\":{\"days\":[5,3,1,4,2],\"startMinute\":435,\"endMinute\":945}}"));
        ObjectNode normalized = CorePolicies.validateAndNormalize(raw, new Configuration());
        assertEquals(
                MAPPER.readTree("{\"window\":{\"days\":[1,2,3,4,5],\"startMinute\":435,\"endMinute\":945}}"),
                normalized.get(CorePolicies.KEY_CHECK_IN_SCHEDULE));

        ObjectNode cleared = MAPPER.createObjectNode();
        cleared.putNull(CorePolicies.KEY_CHECK_IN_SCHEDULE);
        assertFalse(CorePolicies.validateAndNormalize(cleared, new Configuration())
                .has(CorePolicies.KEY_CHECK_IN_SCHEDULE));

        ObjectNode invalidDuration = MAPPER.createObjectNode();
        invalidDuration.set(CorePolicies.KEY_CHECK_IN_SCHEDULE,
                MAPPER.readTree("{\"window\":{\"days\":[1],\"startMinute\":420,\"endMinute\":479}}"));
        try {
            CorePolicies.validateAndNormalize(invalidDuration, new Configuration());
            fail("Expected ValidationException for short window");
        } catch (ValidationException e) {
            assertEquals(ConnectivitySchedulePolicies.ERROR_DURATION_INVALID, e.getErrorKey());
        }

        ObjectNode missingDays = MAPPER.createObjectNode();
        missingDays.set(CorePolicies.KEY_CHECK_IN_SCHEDULE,
                MAPPER.readTree("{\"window\":{\"days\":[],\"startMinute\":420,\"endMinute\":480}}"));
        try {
            CorePolicies.validateAndNormalize(missingDays, new Configuration());
            fail("Expected ValidationException for empty days");
        } catch (ValidationException e) {
            assertEquals(ConnectivitySchedulePolicies.ERROR_DAYS_REQUIRED, e.getErrorKey());
        }
    }

    @Test
    public void nullScheduleOmittedWithZeroRevisionDrift() throws Exception {
        Configuration kiosk = new Configuration();
        kiosk.setId(12);
        kiosk.setWifi(true);
        kiosk.setBluetooth(false);
        kiosk.setUsbStorage(null);
        kiosk.setDisableScreenshots(true);
        kiosk.setKioskMode(true);
        kiosk.setMainAppId(505);
        kiosk.setKioskExit(true);
        kiosk.setKioskHome(true);
        kiosk.setKioskRecents(false);
        kiosk.setPassword("s3cret");
        kiosk.setBackgroundColor("#000000");
        kiosk.setTextColor("#ffffff");
        kiosk.setIconSize(IconSize.LARGE);
        kiosk.setRequestUpdates(RequestUpdatesType.GPS);

        Application app = new Application();
        app.setId(5);
        app.setUsedVersionId(505);
        app.setPkg("com.acme.pos");
        app.setAction(DesiredConfigBuilder.ACTION_INSTALL);
        app.setShowIcon(true);

        DesiredConfig kioskDoc = DesiredConfigBuilder.build(
                kiosk, Collections.singletonList(app), Collections.<DesiredConfigContributor>emptyList());
        assertNull(kioskDoc.getCheckInSchedule());
        assertFalse(DesiredConfigBuilder.canonicalJson(kioskDoc).contains("checkInSchedule"));
        assertFalse(DesiredConfigBuilder.toPayloadJson(kioskDoc).contains("checkInSchedule"));
        assertEquals(contractResource("desired-config-kiosk.sha256"), kioskDoc.getRevision());

        Configuration policies = new Configuration();
        policies.setId(7);
        policies.setWifi(false);
        policies.setBluetooth(true);
        policies.setUsbStorage(true);
        policies.setDisableScreenshots(false);
        policies.setDisableFactoryReset(true);
        policies.setDisableSafeBoot(true);
        policies.setRequestUpdates(RequestUpdatesType.DONOTTRACK);

        DesiredConfig policiesDoc = DesiredConfigBuilder.build(
                policies, Collections.<Application>emptyList(), Collections.<DesiredConfigContributor>emptyList());
        assertNull(policiesDoc.getCheckInSchedule());
        assertEquals(contractResource("desired-config-policies.sha256"), policiesDoc.getRevision());
    }

    @Test
    public void unsortedDaysCanonicalizeToIdenticalRevisionHash() throws Exception {
        Configuration sortedCfg = new Configuration();
        sortedCfg.setId(1);
        ObjectNode sortedPolicies = MAPPER.createObjectNode();
        sortedPolicies.set(CorePolicies.KEY_CHECK_IN_SCHEDULE,
                MAPPER.readTree("{\"window\":{\"days\":[1,2,3,4,5],\"startMinute\":435,\"endMinute\":945}}"));
        sortedCfg.setPolicies(sortedPolicies);

        Configuration unsortedCfg = new Configuration();
        unsortedCfg.setId(1);
        ObjectNode unsortedPolicies = MAPPER.createObjectNode();
        unsortedPolicies.set(CorePolicies.KEY_CHECK_IN_SCHEDULE,
                MAPPER.readTree("{\"window\":{\"days\":[5,3,1,4,2],\"startMinute\":435,\"endMinute\":945}}"));
        unsortedCfg.setPolicies(unsortedPolicies);

        DesiredConfig d1 = DesiredConfigBuilder.build(sortedCfg, Collections.<Application>emptyList(), Collections.emptyList());
        DesiredConfig d2 = DesiredConfigBuilder.build(unsortedCfg, Collections.<Application>emptyList(), Collections.emptyList());
        assertEquals(Arrays.asList(1, 2, 3, 4, 5), d2.getCheckInSchedule().getWindow().getDays());
        assertEquals(d1.getRevision(), d2.getRevision());
        assertEquals(DesiredConfigBuilder.canonicalJson(d1), DesiredConfigBuilder.canonicalJson(d2));
    }

    @Test
    public void configSectionsWithholdsCheckInScheduleWithoutCapability() throws Exception {
        Configuration cfg = new Configuration();
        cfg.setId(7);
        ObjectNode policies = MAPPER.createObjectNode();
        policies.set(CorePolicies.KEY_CHECK_IN_SCHEDULE,
                MAPPER.readTree("{\"window\":{\"days\":[1,2,3,4,5],\"startMinute\":435,\"endMinute\":945}}"));
        cfg.setPolicies(policies);
        DesiredConfig doc = DesiredConfigBuilder.build(cfg, Collections.<Application>emptyList(), Collections.emptyList());

        List<ConfigSections.Section<?>> withheld = ConfigSections.withheld(
                doc, Collections.singleton(DesiredConfigBuilder.CAPABILITY));
        assertEquals(1, withheld.size());
        assertEquals(DesiredConfigBuilder.KEY_CHECK_IN_SCHEDULE, withheld.get(0).name());
        assertEquals(DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY, withheld.get(0).capability());

        Set<String> allowed = Collections.singleton(DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY);
        assertEquals(Collections.emptyList(), ConfigSections.withheld(doc, allowed));
    }

    @Test
    public void strictIntegerParsingRejectsZeroFractionAndExponentLiterals() throws Exception {
        assertErrorKey("{\"window\":{\"days\":[1.0],\"startMinute\":420,\"endMinute\":480}}",
                ConnectivitySchedulePolicies.ERROR_WINDOW_INVALID);
        assertErrorKey("{\"window\":{\"days\":[1e0],\"startMinute\":420,\"endMinute\":480}}",
                ConnectivitySchedulePolicies.ERROR_WINDOW_INVALID);
        assertErrorKey("{\"window\":{\"days\":[1],\"startMinute\":420.0,\"endMinute\":480}}",
                ConnectivitySchedulePolicies.ERROR_WINDOW_INVALID);
    }

    @Test
    public void agentDeviceStateQuietFieldsOptionalAndRoundTrip() throws Exception {
        AgentDeviceState empty = new AgentDeviceState();
        empty.setAndroidRelease("14");
        assertFalse(empty.isQuietInSecPresent());
        assertFalse(empty.isQuietInSecMalformed());
        assertFalse(empty.isQuietForSecPresent());
        assertFalse(empty.isQuietForSecMalformed());
        String emptyJson = MAPPER.writeValueAsString(empty);
        assertFalse(emptyJson.contains("quietInSec"));
        assertFalse(emptyJson.contains("quietForSec"));
        assertFalse(emptyJson.contains("Malformed"));
        assertFalse(emptyJson.contains("Present"));

        AgentDeviceState parsed = MAPPER.readValue(
                "{\"androidRelease\":\"14\",\"quietInSec\":20700,\"quietForSec\":76530}",
                AgentDeviceState.class);
        assertEquals(Long.valueOf(20700L), parsed.getQuietInSec());
        assertEquals(Long.valueOf(76530L), parsed.getQuietForSec());
        assertTrue(parsed.isQuietInSecPresent());
        assertFalse(parsed.isQuietInSecMalformed());
        assertTrue(parsed.isQuietForSecPresent());
        assertFalse(parsed.isQuietForSecMalformed());

        AgentDeviceState explicitNull = MAPPER.readValue(
                "{\"androidRelease\":\"14\",\"quietInSec\":null,\"quietForSec\":null}",
                AgentDeviceState.class);
        assertNull(explicitNull.getQuietInSec());
        assertNull(explicitNull.getQuietForSec());
        assertTrue(explicitNull.isQuietInSecPresent());
        assertFalse(explicitNull.isQuietInSecMalformed());
        assertTrue(explicitNull.isQuietForSecPresent());
        assertFalse(explicitNull.isQuietForSecMalformed());

        AgentDeviceState boundary = MAPPER.readValue(
                "{\"androidRelease\":\"14\",\"quietInSec\":0,\"quietForSec\":691200}",
                AgentDeviceState.class);
        assertEquals(Long.valueOf(0L), boundary.getQuietInSec());
        assertEquals(Long.valueOf(691200L), boundary.getQuietForSec());
        assertFalse(boundary.isQuietInSecMalformed());
        assertFalse(boundary.isQuietForSecMalformed());
        JsonNode boundaryTree = MAPPER.readTree(MAPPER.writeValueAsString(boundary));
        assertEquals(0L, boundaryTree.get("quietInSec").longValue());
        assertEquals(691200L, boundaryTree.get("quietForSec").longValue());
        assertFalse(boundaryTree.has("quietInSecPresent"));
        assertFalse(boundaryTree.has("quietInSecMalformed"));
        assertFalse(boundaryTree.has("quietForSecPresent"));
        assertFalse(boundaryTree.has("quietForSecMalformed"));

        AgentCheckInRequest req = MAPPER.readValue(
                "{\"deviceId\":\"dev\",\"capabilities\":{},\"state\":{\"quietInSec\":0,\"quietForSec\":691200}}",
                AgentCheckInRequest.class);
        JsonNode roundTripState = MAPPER.readTree(MAPPER.writeValueAsString(req)).get("state");
        assertEquals(0L, roundTripState.get("quietInSec").longValue());
        assertEquals(691200L, roundTripState.get("quietForSec").longValue());
        assertFalse(roundTripState.has("quietInSecPresent"));
        assertFalse(roundTripState.has("quietInSecMalformed"));

        AgentDeviceState explicitNullRoundTrip = MAPPER.readValue(
                "{\"androidRelease\":\"14\",\"quietInSec\":null,\"quietForSec\":null}",
                AgentDeviceState.class);
        String nullJson = MAPPER.writeValueAsString(explicitNullRoundTrip);
        assertFalse(nullJson.contains("quietInSec"));
        assertFalse(nullJson.contains("quietForSec"));
        assertFalse(nullJson.contains("Present"));
        assertFalse(nullJson.contains("Malformed"));

        AgentDeviceState malformedRoundTrip = MAPPER.readValue(
                "{\"androidRelease\":\"14\",\"quietInSec\":true,\"quietForSec\":\"1\"}",
                AgentDeviceState.class);
        String malformedJson = MAPPER.writeValueAsString(malformedRoundTrip);
        assertFalse(malformedJson.contains("quietInSec"));
        assertFalse(malformedJson.contains("quietForSec"));
        assertFalse(malformedJson.contains("Present"));
        assertFalse(malformedJson.contains("Malformed"));
    }

    @Test
    public void agentCheckInRequestQuietFieldsNeverThrowOrCoerceOnMalformedTokens() throws Exception {
        String[] malformedTokens = new String[] {
                "true",
                "false",
                "9223372036854775808",
                "1.5",
                "1.0",
                "1e0",
                "\"1\"",
                "{}",
                "[]"
        };
        for (String token : malformedTokens) {
            String json = "{\"protocolVersion\":\"1.15\",\"deviceId\":\"dev-1\","
                    + "\"state\":{\"androidRelease\":\"14\",\"quietInSec\":" + token
                    + ",\"quietForSec\":" + token + "}}";
            AgentCheckInRequest req = MAPPER.readValue(json, AgentCheckInRequest.class);
            assertEquals("token=" + token, "dev-1", req.getDeviceId());
            AgentDeviceState state = req.getState();
            assertNotNull("token=" + token, state);
            assertEquals("token=" + token, "14", state.getAndroidRelease());
            assertNull("quietInSec must not coerce for " + token, state.getQuietInSec());
            assertNull("quietForSec must not coerce for " + token, state.getQuietForSec());
            assertTrue("quietInSecPresent for " + token, state.isQuietInSecPresent());
            assertTrue("quietInSecMalformed for " + token, state.isQuietInSecMalformed());
            assertTrue("quietForSecPresent for " + token, state.isQuietForSecPresent());
            assertTrue("quietForSecMalformed for " + token, state.isQuietForSecMalformed());
        }
    }

    @Test
    public void sharedVectorsJitterAndTimelineAreConsistentInJavaTime() throws Exception {
        JsonNode root = loadVectors();

        JsonNode jitterCases = root.get("jitter");
        assertTrue(jitterCases.isArray() && jitterCases.size() > 0);
        for (JsonNode entry : jitterCases) {
            String name = entry.get("name").asText();
            String seed = entry.get("deviceId").asText() + ":" + entry.get("startLocalDate").asText();
            assertEquals(name + ": seed", entry.get("seed").asText(), seed);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(seed.getBytes(StandardCharsets.UTF_8));
            assertEquals(name + ": sha256Hex", entry.get("sha256Hex").asText(), toHex(digest));
            int jitter = new BigInteger(1, digest).mod(BigInteger.valueOf(301)).intValue();
            assertEquals(name + ": jitterSec", entry.get("jitterSec").intValue(), jitter);
        }

        JsonNode timelineCases = root.get("timeline");
        assertTrue(timelineCases.isArray() && timelineCases.size() > 0);
        for (JsonNode entry : timelineCases) {
            String name = entry.get("name").asText();
            DailyTimeWindow window = TimeWindows.parse(entry.get("window"));
            ZoneId zone = ZoneId.of(entry.get("timeZone").asText());
            String deviceId = entry.get("deviceId").asText();
            Instant now = Instant.parse(entry.get("nowUtc").asText());
            assertEquals(name + ": now matches nowUtc", now, ZonedDateTime.parse(entry.get("now").asText()).toInstant());

            TimelineResult actual = evaluateTimeline(window, zone, deviceId, now);
            JsonNode exp = entry.get("expected");
            assertEquals(name + ": effectiveOpen", exp.get("effectiveOpen").booleanValue(), actual.effectiveOpen);
            assertEquals(name + ": nextEffectiveOpenAtUtc",
                    Instant.parse(exp.get("nextEffectiveOpenAtUtc").asText()), actual.nextEffectiveOpenAt);
            assertEquals(name + ": quietInSec",
                    exp.get("quietInSec").isNull() ? null : Long.valueOf(exp.get("quietInSec").longValue()),
                    actual.quietInSec);
            assertEquals(name + ": quietForSec",
                    exp.get("quietForSec").isNull() ? null : Long.valueOf(exp.get("quietForSec").longValue()),
                    actual.quietForSec);
            if (actual.effectiveOpen) {
                assertEquals(name + ": startLocalDate", exp.get("startLocalDate").asText(), actual.startLocalDate.toString());
                assertEquals(name + ": jitterSec", exp.get("jitterSec").intValue(), actual.jitterSec);
                assertEquals(name + ": rawOpenAtUtc", Instant.parse(exp.get("rawOpenAtUtc").asText()), actual.rawOpenAt);
                assertEquals(name + ": effectiveOpenAtUtc", Instant.parse(exp.get("effectiveOpenAtUtc").asText()), actual.effectiveOpenAt);
                assertEquals(name + ": closeAtUtc", Instant.parse(exp.get("closeAtUtc").asText()), actual.closeAt);
            } else {
                assertEquals(name + ": nextStartLocalDate", exp.get("nextStartLocalDate").asText(), actual.nextStartLocalDate.toString());
                assertEquals(name + ": nextJitterSec", exp.get("nextJitterSec").intValue(), actual.nextJitterSec);
                assertEquals(name + ": nextRawOpenAtUtc", Instant.parse(exp.get("nextRawOpenAtUtc").asText()), actual.nextRawOpenAt);
            }
        }
    }

    private static int deterministicJitterSec(String deviceId, LocalDate startLocalDate) throws Exception {
        String seed = deviceId + ":" + startLocalDate.toString();
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(seed.getBytes(StandardCharsets.UTF_8));
        return new BigInteger(1, digest).mod(BigInteger.valueOf(301)).intValue();
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static final class Interval {
        final LocalDate startLocalDate;
        final int jitterSec;
        final Instant rawOpenAt;
        final Instant effectiveOpenAt;
        final Instant closeAt;

        Interval(LocalDate startLocalDate, int jitterSec, Instant rawOpenAt, Instant effectiveOpenAt, Instant closeAt) {
            this.startLocalDate = startLocalDate;
            this.jitterSec = jitterSec;
            this.rawOpenAt = rawOpenAt;
            this.effectiveOpenAt = effectiveOpenAt;
            this.closeAt = closeAt;
        }
    }

    private static final class TimelineResult {
        final boolean effectiveOpen;
        final LocalDate startLocalDate;
        final int jitterSec;
        final Instant rawOpenAt;
        final Instant effectiveOpenAt;
        final Instant closeAt;
        final LocalDate nextStartLocalDate;
        final int nextJitterSec;
        final Instant nextRawOpenAt;
        final Instant nextEffectiveOpenAt;
        final Long quietInSec;
        final Long quietForSec;

        TimelineResult(boolean effectiveOpen, LocalDate startLocalDate, int jitterSec,
                       Instant rawOpenAt, Instant effectiveOpenAt, Instant closeAt,
                       LocalDate nextStartLocalDate, int nextJitterSec,
                       Instant nextRawOpenAt, Instant nextEffectiveOpenAt,
                       Long quietInSec, Long quietForSec) {
            this.effectiveOpen = effectiveOpen;
            this.startLocalDate = startLocalDate;
            this.jitterSec = jitterSec;
            this.rawOpenAt = rawOpenAt;
            this.effectiveOpenAt = effectiveOpenAt;
            this.closeAt = closeAt;
            this.nextStartLocalDate = nextStartLocalDate;
            this.nextJitterSec = nextJitterSec;
            this.nextRawOpenAt = nextRawOpenAt;
            this.nextEffectiveOpenAt = nextEffectiveOpenAt;
            this.quietInSec = quietInSec;
            this.quietForSec = quietForSec;
        }
    }

    private static TimelineResult evaluateTimeline(DailyTimeWindow window, ZoneId zone, String deviceId, Instant now)
            throws Exception {
        long startEpochMin = (now.getEpochSecond() / 60L) - (2L * 1440L);
        long endEpochMin = (now.getEpochSecond() / 60L) + (16L * 1440L);
        List<Interval> intervals = new ArrayList<Interval>();
        Instant openStart = null;
        LocalDate openStartDate = null;
        for (long m = startEpochMin; m <= endEpochMin; m++) {
            Instant inst = Instant.ofEpochSecond(m * 60L);
            ZonedDateTime zdt = inst.atZone(zone);
            int isoDay = zdt.getDayOfWeek().getValue();
            int minuteOfDay = zdt.getHour() * 60 + zdt.getMinute();
            boolean isOpen = window.contains(isoDay, minuteOfDay);
            if (isOpen && openStart == null) {
                openStart = inst;
                openStartDate = (window.startMinute() > window.endMinute() && minuteOfDay < window.endMinute())
                        ? zdt.toLocalDate().minusDays(1)
                        : zdt.toLocalDate();
            } else if (!isOpen && openStart != null) {
                int jitter = deterministicJitterSec(deviceId, openStartDate);
                Instant effectiveOpen = openStart.plusSeconds(jitter);
                if (effectiveOpen.isBefore(inst)) {
                    intervals.add(new Interval(openStartDate, jitter, openStart, effectiveOpen, inst));
                }
                openStart = null;
                openStartDate = null;
            }
        }
        for (int i = 0; i < intervals.size(); i++) {
            Interval iv = intervals.get(i);
            if (!now.isBefore(iv.effectiveOpenAt) && now.isBefore(iv.closeAt)) {
                Interval next = intervals.get(i + 1);
                long delta = next.effectiveOpenAt.getEpochSecond() - now.getEpochSecond();
                Long quietIn = delta <= MAX_WIRE_QUIET_HORIZON_SEC
                        ? Long.valueOf(iv.closeAt.getEpochSecond() - now.getEpochSecond()) : null;
                Long quietFor = delta <= MAX_WIRE_QUIET_HORIZON_SEC ? Long.valueOf(delta) : null;
                return new TimelineResult(true, iv.startLocalDate, iv.jitterSec, iv.rawOpenAt, iv.effectiveOpenAt, iv.closeAt,
                        next.startLocalDate, next.jitterSec, next.rawOpenAt, next.effectiveOpenAt, quietIn, quietFor);
            }
            if (now.isBefore(iv.effectiveOpenAt)) {
                long delta = iv.effectiveOpenAt.getEpochSecond() - now.getEpochSecond();
                Long quietIn = delta <= MAX_WIRE_QUIET_HORIZON_SEC ? Long.valueOf(0L) : null;
                Long quietFor = delta <= MAX_WIRE_QUIET_HORIZON_SEC ? Long.valueOf(delta) : null;
                return new TimelineResult(false, null, 0, null, null, null,
                        iv.startLocalDate, iv.jitterSec, iv.rawOpenAt, iv.effectiveOpenAt, quietIn, quietFor);
            }
        }
        throw new AssertionError("No future opening found for " + now);
    }
}
