/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.rest.json.agent.DesiredPasswordPolicy;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PasswordPoliciesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    public void emptyObjectAndZeroTimeoutNormalizeToNull() {
        Configuration cfg = new Configuration();
        assertNull(PasswordPolicies.validatePasswordPolicy(MAPPER.createObjectNode(), cfg));

        ObjectNode allNulls = MAPPER.createObjectNode();
        allNulls.putNull("complexity");
        allNulls.putNull("maxTimeToLockSec");
        assertNull(PasswordPolicies.validatePasswordPolicy(allNulls, cfg));

        ObjectNode zeroOnly = MAPPER.createObjectNode().put("maxTimeToLockSec", 0);
        assertNull(PasswordPolicies.validatePasswordPolicy(zeroOnly, cfg));

        assertNull(PasswordPolicies.toDesired(MAPPER.createObjectNode()));
        assertNull(PasswordPolicies.toDesired(zeroOnly));
    }

    @Test
    public void acceptsAllValidComplexitiesAndBounds() {
        Configuration cfg = new Configuration();
        for (String tier : new String[]{"none", "low", "medium", "high"}) {
            ObjectNode raw = MAPPER.createObjectNode().put("complexity", tier);
            ObjectNode normalized = PasswordPolicies.validatePasswordPolicy(raw, cfg);
            assertNotNull(normalized);
            assertEquals(tier, normalized.get("complexity").asText());
            assertFalse(normalized.has("maxTimeToLockSec"));

            DesiredPasswordPolicy desired = PasswordPolicies.toDesired(normalized);
            assertNotNull(desired);
            assertEquals(tier, desired.getComplexity());
            assertNull(desired.getMaxTimeToLockSec());
        }

        // Zero timeout with complexity set omits maxTimeToLockSec.
        ObjectNode withZeroTimeout = MAPPER.createObjectNode()
                .put("complexity", "medium")
                .put("maxTimeToLockSec", 0);
        ObjectNode normalizedZero = PasswordPolicies.validatePasswordPolicy(withZeroTimeout, cfg);
        assertEquals("medium", normalizedZero.get("complexity").asText());
        assertFalse(normalizedZero.has("maxTimeToLockSec"));

        // Boundary timeouts: 15 and 86400 seconds.
        for (int sec : new int[]{15, 60, 300, 86400}) {
            ObjectNode raw = MAPPER.createObjectNode().put("maxTimeToLockSec", sec);
            ObjectNode normalized = PasswordPolicies.validatePasswordPolicy(raw, cfg);
            assertNotNull(normalized);
            assertEquals(sec, normalized.get("maxTimeToLockSec").asInt());
            assertFalse(normalized.has("complexity"));
        }

        ObjectNode both = MAPPER.createObjectNode()
                .put("complexity", "high")
                .put("maxTimeToLockSec", 120);
        ObjectNode normalizedBoth = PasswordPolicies.validatePasswordPolicy(both, cfg);
        assertEquals("high", normalizedBoth.get("complexity").asText());
        assertEquals(120, normalizedBoth.get("maxTimeToLockSec").asInt());
    }

    @Test
    public void rejectsUnknownKeysWrongRootAndInvalidValues() {
        Configuration cfg = new Configuration();
        expectError(PasswordPolicies.ERROR_INVALID,
                () -> PasswordPolicies.validatePasswordPolicy(MAPPER.createArrayNode(), cfg));
        expectError(PasswordPolicies.ERROR_INVALID,
                () -> PasswordPolicies.validatePasswordPolicy(
                        MAPPER.createObjectNode().put("complexity", "low").put("extra", true), cfg));

        for (String badTier : new String[]{"", "LOW", "strong", "numeric"}) {
            expectError(PasswordPolicies.ERROR_COMPLEXITY_INVALID,
                    () -> PasswordPolicies.validatePasswordPolicy(
                            MAPPER.createObjectNode().put("complexity", badTier), cfg));
        }
        expectError(PasswordPolicies.ERROR_COMPLEXITY_INVALID,
                () -> PasswordPolicies.validatePasswordPolicy(
                        MAPPER.createObjectNode().put("complexity", 1), cfg));

        for (int badSec : new int[]{-1, 1, 14, 86401}) {
            expectError(PasswordPolicies.ERROR_MAX_TIME_TO_LOCK_INVALID,
                    () -> PasswordPolicies.validatePasswordPolicy(
                            MAPPER.createObjectNode().put("maxTimeToLockSec", badSec), cfg));
        }
        expectError(PasswordPolicies.ERROR_MAX_TIME_TO_LOCK_INVALID,
                () -> PasswordPolicies.validatePasswordPolicy(
                        MAPPER.createObjectNode().put("maxTimeToLockSec", 15.5), cfg));
        expectError(PasswordPolicies.ERROR_MAX_TIME_TO_LOCK_INVALID,
                () -> PasswordPolicies.validatePasswordPolicy(
                        MAPPER.createObjectNode().put("maxTimeToLockSec", "60"), cfg));
    }

    @Test
    public void requiresLockScreenOnlyForLowMediumHigh() {
        assertFalse(PasswordPolicies.requiresLockScreen(null));
        assertFalse(PasswordPolicies.requiresLockScreen(MAPPER.createObjectNode().put("maxTimeToLockSec", 60)));
        assertFalse(PasswordPolicies.requiresLockScreen(MAPPER.createObjectNode().put("complexity", "none")));
        assertTrue(PasswordPolicies.requiresLockScreen(MAPPER.createObjectNode().put("complexity", "low")));
        assertTrue(PasswordPolicies.requiresLockScreen(MAPPER.createObjectNode().put("complexity", "medium")));
        assertTrue(PasswordPolicies.requiresLockScreen(MAPPER.createObjectNode().put("complexity", "high")));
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
