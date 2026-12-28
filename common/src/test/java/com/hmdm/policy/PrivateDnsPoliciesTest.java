/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.rest.json.agent.DesiredPrivateDns;
import com.hmdm.testsupport.RepoRoot;
import org.junit.Test;

import java.io.File;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PrivateDnsPoliciesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode loadVectors() throws Exception {
        return MAPPER.readTree(new File(RepoRoot.get(), "proto/vectors/private-dns.json"));
    }

    @Test
    public void sharedVectorsValidCasesNormalizeAndRoundTrip() throws Exception {
        JsonNode valid = loadVectors().get("valid");
        assertTrue(valid.isArray() && valid.size() > 0);
        Configuration cfg = new Configuration();
        for (JsonNode entry : valid) {
            String name = entry.get("name").asText();
            JsonNode input = entry.get("input");
            JsonNode expected = entry.get("expected");
            ObjectNode normalized = PrivateDnsPolicies.validatePrivateDns(input, cfg);
            assertNotNull(name, normalized);
            assertEquals(name + ": canonical output", expected, normalized);
            ObjectNode reparsed = PrivateDnsPolicies.validatePrivateDns(normalized, cfg);
            assertEquals(name + ": canonical round-trip", normalized, reparsed);
            DesiredPrivateDns desired = PrivateDnsPolicies.toDesired(normalized);
            assertNotNull(name + ": toDesired", desired);
            assertEquals(name + ": mode", expected.get("mode").asText(), desired.getMode());
            if (expected.has("host")) {
                assertEquals(name + ": host", expected.get("host").asText(), desired.getHost());
            } else {
                assertNull(name + ": host", desired.getHost());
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
            try {
                PrivateDnsPolicies.validatePrivateDns(input, cfg);
                fail(name + ": expected ValidationException");
            } catch (ValidationException expected) {
                assertTrue(name + ": error key prefix (" + expected.getErrorKey() + ")",
                        expected.getErrorKey().startsWith("error.policies.privateDns."));
            }
            assertNull(name + ": toDesired must return null", PrivateDnsPolicies.toDesired(input));
        }
    }

    @Test
    public void emptyObjectNormalizesToNull() {
        Configuration cfg = new Configuration();
        assertNull(PrivateDnsPolicies.validatePrivateDns(MAPPER.createObjectNode(), cfg));
        assertNull(PrivateDnsPolicies.toDesired(MAPPER.createObjectNode()));
    }

    @Test
    public void errorKeysAreSpecificPerFailureClass() {
        Configuration cfg = new Configuration();
        expectError(PrivateDnsPolicies.ERROR_INVALID,
                () -> PrivateDnsPolicies.validatePrivateDns(MAPPER.createArrayNode(), cfg));
        expectError(PrivateDnsPolicies.ERROR_INVALID,
                () -> PrivateDnsPolicies.validatePrivateDns(
                        MAPPER.createObjectNode().put("mode", "opportunistic").put("extra", 1), cfg));
        expectError(PrivateDnsPolicies.ERROR_MODE_INVALID,
                () -> PrivateDnsPolicies.validatePrivateDns(
                        MAPPER.createObjectNode().put("mode", "off"), cfg));
        expectError(PrivateDnsPolicies.ERROR_HOST_REQUIRED,
                () -> PrivateDnsPolicies.validatePrivateDns(
                        MAPPER.createObjectNode().put("mode", "hostname"), cfg));
        expectError(PrivateDnsPolicies.ERROR_HOST_FORBIDDEN,
                () -> PrivateDnsPolicies.validatePrivateDns(
                        MAPPER.createObjectNode().put("mode", "opportunistic").put("host", "dns.google"), cfg));
        expectError(PrivateDnsPolicies.ERROR_HOST_INVALID,
                () -> PrivateDnsPolicies.validatePrivateDns(
                        MAPPER.createObjectNode().put("mode", "hostname").put("host", "1.1.1.1"), cfg));
        expectError(PrivateDnsPolicies.ERROR_LOCK_INVALID,
                () -> PrivateDnsPolicies.validatePrivateDns(
                        MAPPER.createObjectNode().put("mode", "opportunistic").put("lock", "true"), cfg));
    }

    @Test
    public void normalizesHostnameUsingLocaleRootUnderTurkishLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            ObjectNode raw = MAPPER.createObjectNode()
                    .put("mode", "hostname")
                    .put("host", "DNS.INFO.IO");
            ObjectNode normalized = PrivateDnsPolicies.validatePrivateDns(raw, new Configuration());
            assertNotNull(normalized);
            assertEquals("dns.info.io", normalized.get("host").asText());
        } finally {
            Locale.setDefault(previous);
        }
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
