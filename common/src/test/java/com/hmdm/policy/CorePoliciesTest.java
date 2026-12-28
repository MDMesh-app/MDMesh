/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class CorePoliciesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    public void nullReturnsNullAndEmptyObjectReturnsEmptyObject() {
        Configuration cfg = new Configuration();
        assertNull(CorePolicies.validateAndNormalize(null, cfg));

        ObjectNode empty = MAPPER.createObjectNode();
        ObjectNode out = CorePolicies.validateAndNormalize(empty, cfg);
        assertNotNull(out);
        assertEquals(0, out.size());
    }

    @Test
    public void rejectsAllLegacyColumnKeysEvenWithNullValue() {
        assertEquals(10, CorePolicies.LEGACY_COLUMN_KEYS.size());
        Configuration cfg = new Configuration();
        for (String legacyKey : CorePolicies.LEGACY_COLUMN_KEYS) {
            ObjectNode withBool = MAPPER.createObjectNode().put(legacyKey, true);
            expectValidationError(CorePolicies.ERROR_LEGACY_KEY,
                    () -> CorePolicies.validateAndNormalize(withBool, cfg));

            ObjectNode withNull = MAPPER.createObjectNode();
            withNull.putNull(legacyKey);
            expectValidationError(CorePolicies.ERROR_LEGACY_KEY,
                    () -> CorePolicies.validateAndNormalize(withNull, cfg));
        }
    }

    @Test
    public void rejectsUnknownKeys() {
        ObjectNode raw = MAPPER.createObjectNode().put("unimplementedKey", true);
        expectValidationError(CorePolicies.ERROR_UNKNOWN_KEY,
                () -> CorePolicies.validateAndNormalize(raw, new Configuration()));
    }

    @Test
    public void rejectsPayloadsExceeding32KiB() {
        StringBuilder sb = new StringBuilder(CorePolicies.MAX_BYTES + 16);
        for (int i = 0; i < CorePolicies.MAX_BYTES + 16; i++) {
            sb.append('a');
        }
        ObjectNode raw = MAPPER.createObjectNode().put("big", sb.toString());
        expectValidationError(CorePolicies.ERROR_TOO_LARGE,
                () -> CorePolicies.validateAndNormalize(raw, new Configuration()));
    }

    @Test
    public void rejectsNulBytesInKeysStringsAndNestedArrays() {
        Configuration cfg = new Configuration();
        Set<String> bools = Collections.singleton("flag");
        Map<String, CorePolicies.StructuredValidator> validators = Collections.singletonMap("nested", (v, c) -> v);

        ObjectNode badKey = MAPPER.createObjectNode().put("fl\0ag", true);
        expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                () -> CorePolicies.validateAndNormalize(badKey, cfg, bools, validators));

        ObjectNode badVal = MAPPER.createObjectNode();
        badVal.putObject("nested").put("host", "dns\0.example.com");
        expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                () -> CorePolicies.validateAndNormalize(badVal, cfg, bools, validators));

        ObjectNode badArray = MAPPER.createObjectNode();
        ArrayNode arr = badArray.putArray("nested");
        arr.add("ok");
        arr.add("bad\0item");
        expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                () -> CorePolicies.validateAndNormalize(badArray, cfg, bools, validators));
    }

    @Test
    public void validatesBooleanKeysAndStripsNullValues() {
        Configuration cfg = new Configuration();
        Set<String> bools = new HashSet<String>();
        bools.add("debugging");
        bools.add("tethering");

        ObjectNode raw = MAPPER.createObjectNode();
        raw.put("debugging", false);
        raw.putNull("tethering");

        ObjectNode out = CorePolicies.validateAndNormalize(raw, cfg, bools, Collections.<String, CorePolicies.StructuredValidator>emptyMap());
        assertEquals(1, out.size());
        assertFalse(out.get("debugging").booleanValue());
        assertFalse(out.has("tethering"));

        ObjectNode wrongType = MAPPER.createObjectNode().put("debugging", "false");
        expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                () -> CorePolicies.validateAndNormalize(wrongType, cfg, bools, Collections.<String, CorePolicies.StructuredValidator>emptyMap()));

        ObjectNode numeric = MAPPER.createObjectNode().put("debugging", 1);
        expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                () -> CorePolicies.validateAndNormalize(numeric, cfg, bools, Collections.<String, CorePolicies.StructuredValidator>emptyMap()));
    }

    @Test
    public void validatesRegisteredCellularAndConnectivityBooleanKeys() {
        List<String> expected = Arrays.asList(
                "mobileNetworks", "dataRoaming", "airplaneMode", "tethering",
                "outgoingCalls", "sms", "networkReset", "bluetoothSharing");
        assertTrue(CorePolicies.BOOLEAN_KEYS.containsAll(expected));

        Configuration cfg = new Configuration();
        ObjectNode raw = MAPPER.createObjectNode();
        for (int i = 0; i < expected.size(); i++) {
            raw.put(expected.get(i), i % 2 == 0);
        }
        ObjectNode out = CorePolicies.validateAndNormalize(raw, cfg);
        assertEquals(expected.size(), out.size());
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(i % 2 == 0, out.get(expected.get(i)).booleanValue());
        }

        // Null values are stripped cleanly so unmanaged keys do not persist nulls.
        ObjectNode withNulls = MAPPER.createObjectNode();
        for (String key : expected) {
            withNulls.putNull(key);
        }
        assertEquals(0, CorePolicies.validateAndNormalize(withNulls, cfg).size());

        // Non-boolean values are rejected strictly for every registered key.
        for (String key : expected) {
            ObjectNode badString = MAPPER.createObjectNode().put(key, "true");
            expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                    () -> CorePolicies.validateAndNormalize(badString, cfg));

            ObjectNode badNumber = MAPPER.createObjectNode().put(key, 0);
            expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                    () -> CorePolicies.validateAndNormalize(badNumber, cfg));
        }
    }

    @Test
    public void delegatesStructuredValidatorsAndStripsNulls() {
        Configuration cfg = new Configuration();
        Map<String, CorePolicies.StructuredValidator> validators = new HashMap<String, CorePolicies.StructuredValidator>();
        validators.put("privateDns", (JsonNode value, Configuration c) -> {
            if (!value.isTextual()) {
                throw new ValidationException(CorePolicies.ERROR_INVALID_VALUE);
            }
            String trimmed = value.asText().trim();
            return trimmed.isEmpty() ? null : TextNode.valueOf(trimmed);
        });

        ObjectNode raw = MAPPER.createObjectNode().put("privateDns", "  dns.example.com  ");
        ObjectNode out = CorePolicies.validateAndNormalize(raw, cfg, Collections.<String>emptySet(), validators);
        assertEquals("dns.example.com", out.get("privateDns").asText());

        ObjectNode blank = MAPPER.createObjectNode().put("privateDns", "   ");
        ObjectNode blankOut = CorePolicies.validateAndNormalize(blank, cfg, Collections.<String>emptySet(), validators);
        assertEquals(0, blankOut.size());

        ObjectNode explicitNull = MAPPER.createObjectNode();
        explicitNull.putNull("privateDns");
        ObjectNode nullOut = CorePolicies.validateAndNormalize(explicitNull, cfg, Collections.<String>emptySet(), validators);
        assertEquals(0, nullOut.size());

        ObjectNode invalid = MAPPER.createObjectNode().put("privateDns", 123);
        expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                () -> CorePolicies.validateAndNormalize(invalid, cfg, Collections.<String>emptySet(), validators));
    }

    @Test
    public void registersSystemUpdateStructuredValidator() {
        Configuration cfg = new Configuration();
        ObjectNode raw = MAPPER.createObjectNode();
        ObjectNode su = raw.putObject("systemUpdate");
        su.put("policy", "windowed").put("windowStart", 120).put("windowEnd", 300);
        su.putArray("freezePeriods");

        ObjectNode normalized = CorePolicies.validateAndNormalize(raw, cfg);
        assertEquals("windowed", normalized.get("systemUpdate").get("policy").asText());
        assertEquals(120, normalized.get("systemUpdate").get("windowStart").asInt());
        assertEquals(300, normalized.get("systemUpdate").get("windowEnd").asInt());
        assertFalse(normalized.get("systemUpdate").has("freezePeriods"));

        ObjectNode invalidSu = MAPPER.createObjectNode();
        invalidSu.putObject("systemUpdate").put("policy", "windowed");
        expectValidationError(UpdatePolicies.ERROR_WINDOW_REQUIRED,
                () -> CorePolicies.validateAndNormalize(invalidSu, cfg));
    }

    @Test
    public void usbDebuggingIsRegisteredAndValidated() {
        assertTrue(CorePolicies.BOOLEAN_KEYS.contains("usbDebugging"));
        Configuration cfg = new Configuration();

        ObjectNode blocked = CorePolicies.validateAndNormalize(
                MAPPER.createObjectNode().put("usbDebugging", false), cfg);
        assertEquals(1, blocked.size());
        assertFalse(blocked.get("usbDebugging").booleanValue());

        ObjectNode enabled = CorePolicies.validateAndNormalize(
                MAPPER.createObjectNode().put("usbDebugging", true), cfg);
        assertEquals(1, enabled.size());
        assertTrue(enabled.get("usbDebugging").booleanValue());

        ObjectNode cleared = MAPPER.createObjectNode();
        cleared.putNull("usbDebugging");
        ObjectNode clearedOut = CorePolicies.validateAndNormalize(cleared, cfg);
        assertEquals(0, clearedOut.size());

        expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                () -> CorePolicies.validateAndNormalize(
                        MAPPER.createObjectNode().put("usbDebugging", "true"), cfg));
        expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                () -> CorePolicies.validateAndNormalize(
                        MAPPER.createObjectNode().put("usbDebugging", 1), cfg));
    }

    @Test
    public void registersOrganizationAndKioskTitleStructuredValidators() {
        Configuration cfg = new Configuration();
        ObjectNode raw = MAPPER.createObjectNode();
        ObjectNode org = raw.putObject("organization");
        org.put("name", "  Acme Corp  ");
        org.put("lockScreenInfo", "   ");
        raw.put("kioskTitle", "  Lobby Kiosk  ");

        ObjectNode out = CorePolicies.validateAndNormalize(raw, cfg);
        assertEquals("Acme Corp", out.get("organization").get("name").asText());
        assertFalse(out.get("organization").has("lockScreenInfo"));
        assertEquals("Lobby Kiosk", out.get("kioskTitle").asText());

        // Empty organization and null kioskTitle normalize out completely; empty string kioskTitle is preserved (hidden header).
        ObjectNode empty = MAPPER.createObjectNode();
        empty.putObject("organization");
        empty.putNull("kioskTitle");
        assertEquals(0, CorePolicies.validateAndNormalize(empty, cfg).size());

        ObjectNode hidden = MAPPER.createObjectNode();
        hidden.put("kioskTitle", "");
        assertEquals("", CorePolicies.validateAndNormalize(hidden, cfg).get("kioskTitle").asText());

        ObjectNode badOrg = MAPPER.createObjectNode();
        badOrg.putObject("organization").put("unknown", "x");
        expectValidationError(OrganizationPolicies.ERROR_UNKNOWN_KEY,
                () -> CorePolicies.validateAndNormalize(badOrg, cfg));

        ObjectNode badTitle = MAPPER.createObjectNode().put("kioskTitle", "Line1\nLine2");
        expectValidationError(OrganizationPolicies.ERROR_KIOSK_TITLE_INVALID,
                () -> CorePolicies.validateAndNormalize(badTitle, cfg));
    }

    @Test
    public void appAndHardwareLockdownKeysAreRegisteredAndValidated() {
        List<String> expected = Arrays.asList(
                "installUnknownSources", "uninstallApps", "usbDataSignaling", "keyguard");
        assertTrue(CorePolicies.BOOLEAN_KEYS.containsAll(expected));

        Configuration cfg = new Configuration();
        ObjectNode raw = MAPPER.createObjectNode();
        for (int i = 0; i < expected.size(); i++) {
            raw.put(expected.get(i), i % 2 == 0);
        }
        ObjectNode out = CorePolicies.validateAndNormalize(raw, cfg);
        assertEquals(expected.size(), out.size());
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(i % 2 == 0, out.get(expected.get(i)).booleanValue());
        }

        // Null values are stripped cleanly so unmanaged keys do not persist nulls.
        ObjectNode withNulls = MAPPER.createObjectNode();
        for (String key : expected) {
            withNulls.putNull(key);
        }
        assertEquals(0, CorePolicies.validateAndNormalize(withNulls, cfg).size());

        // Non-boolean values are rejected strictly for every registered key.
        for (String key : expected) {
            ObjectNode badString = MAPPER.createObjectNode().put(key, "false");
            expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                    () -> CorePolicies.validateAndNormalize(badString, cfg));

            ObjectNode badNumber = MAPPER.createObjectNode().put(key, 1);
            expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                    () -> CorePolicies.validateAndNormalize(badNumber, cfg));
        }
    }

    @Test
    public void dateTimeAndSystemPoliciesAreRegisteredAndValidated() {
        assertTrue(CorePolicies.BOOLEAN_KEYS.contains("dateTime"));
        Configuration cfg = new Configuration();

        ObjectNode raw = MAPPER.createObjectNode();
        raw.put("dateTime", false);
        ObjectNode sys = raw.putObject("system");
        sys.put("screenTimeout", 120);
        sys.put("timeZone", "Europe/Berlin");
        sys.put("autoTime", true);
        sys.put("autoBrightness", false);
        sys.put("brightness", 75);
        sys.put("keepScreenOn", true);

        ObjectNode normalized = CorePolicies.validateAndNormalize(raw, cfg);
        assertFalse(normalized.get("dateTime").booleanValue());
        assertEquals(120, normalized.get("system").get("screenTimeout").asInt());
        assertEquals("Europe/Berlin", normalized.get("system").get("timeZone").asText());
        assertEquals(75, normalized.get("system").get("brightness").asInt());

        // Empty system object normalizes to omitted for zero revision drift.
        ObjectNode emptySystem = MAPPER.createObjectNode();
        emptySystem.putObject("system");
        ObjectNode emptyNormalized = CorePolicies.validateAndNormalize(emptySystem, cfg);
        assertEquals(0, emptyNormalized.size());
        assertFalse(emptyNormalized.has("system"));

        ObjectNode badSystem = MAPPER.createObjectNode();
        badSystem.putObject("system").put("brightness", 200);
        expectValidationError(SystemPolicies.ERROR_BRIGHTNESS_INVALID,
                () -> CorePolicies.validateAndNormalize(badSystem, cfg));

        expectValidationError(CorePolicies.ERROR_INVALID_VALUE,
                () -> CorePolicies.validateAndNormalize(
                        MAPPER.createObjectNode().put("dateTime", "false"), cfg));
    }

    @Test
    public void registersPasswordPolicyAndPrivateDnsStructuredValidators() {
        Configuration cfg = new Configuration();

        ObjectNode raw = MAPPER.createObjectNode();
        raw.putObject("passwordPolicy").put("complexity", "medium").put("maxTimeToLockSec", 300);
        raw.putObject("privateDns").put("mode", "hostname").put("host", "DNS.Quad9.Net").put("lock", true);

        ObjectNode out = CorePolicies.validateAndNormalize(raw, cfg);
        assertEquals("medium", out.get("passwordPolicy").get("complexity").asText());
        assertEquals(300, out.get("passwordPolicy").get("maxTimeToLockSec").asInt());
        assertEquals("hostname", out.get("privateDns").get("mode").asText());
        assertEquals("dns.quad9.net", out.get("privateDns").get("host").asText());
        assertTrue(out.get("privateDns").get("lock").booleanValue());

        // Empty objects normalize to omitted for zero revision drift.
        ObjectNode emptyNested = MAPPER.createObjectNode();
        emptyNested.putObject("passwordPolicy");
        emptyNested.putObject("privateDns");
        assertEquals(0, CorePolicies.validateAndNormalize(emptyNested, cfg).size());
    }

    @Test
    public void rejectsPasswordComplexityConflictWithDisabledKeyguard() {
        Configuration cfg = new Configuration();
        for (String tier : new String[]{"low", "medium", "high"}) {
            ObjectNode conflict = MAPPER.createObjectNode().put("keyguard", false);
            conflict.putObject("passwordPolicy").put("complexity", tier);
            expectValidationError(PasswordPolicies.ERROR_CONFLICT_WITH_KEYGUARD,
                    () -> CorePolicies.validateAndNormalize(conflict, cfg));
        }

        // complexity "none" and timeout-only do NOT conflict with keyguard: false.
        ObjectNode noneComplexity = MAPPER.createObjectNode().put("keyguard", false);
        noneComplexity.putObject("passwordPolicy").put("complexity", "none");
        ObjectNode noneOut = CorePolicies.validateAndNormalize(noneComplexity, cfg);
        assertFalse(noneOut.get("keyguard").booleanValue());
        assertEquals("none", noneOut.get("passwordPolicy").get("complexity").asText());

        ObjectNode timeoutOnly = MAPPER.createObjectNode().put("keyguard", false);
        timeoutOnly.putObject("passwordPolicy").put("maxTimeToLockSec", 60);
        ObjectNode timeoutOut = CorePolicies.validateAndNormalize(timeoutOnly, cfg);
        assertEquals(60, timeoutOut.get("passwordPolicy").get("maxTimeToLockSec").asInt());

        // keyguard: true allows any complexity tier.
        ObjectNode keyguardEnabled = MAPPER.createObjectNode().put("keyguard", true);
        keyguardEnabled.putObject("passwordPolicy").put("complexity", "high");
        ObjectNode enabledOut = CorePolicies.validateAndNormalize(keyguardEnabled, cfg);
        assertTrue(enabledOut.get("keyguard").booleanValue());
        assertEquals("high", enabledOut.get("passwordPolicy").get("complexity").asText());
    }

    private static void expectValidationError(String expectedKey, Runnable action) {
        try {
            action.run();
            fail("Expected ValidationException(" + expectedKey + ")");
        } catch (ValidationException e) {
            assertEquals(expectedKey, e.getErrorKey());
        }
    }
}
