/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.rest.json.agent.DesiredOrganization;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

public class OrganizationPoliciesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    public void emptyOrBlankOrganizationNormalizesToNullForZeroDrift() {
        Configuration cfg = new Configuration();
        assertNull(OrganizationPolicies.validateOrganization(MAPPER.createObjectNode(), cfg));

        ObjectNode allBlank = MAPPER.createObjectNode();
        allBlank.put("name", " \u3000 ");
        allBlank.put("lockScreenInfo", " \n  \r\n ");
        allBlank.putNull("shortSupportMessage");
        allBlank.put("longSupportMessage", "");
        assertNull(OrganizationPolicies.validateOrganization(allBlank, cfg));
        assertNull(OrganizationPolicies.toDesired(allBlank));
    }

    @Test
    public void trimsAndCanonicalizesValidOrganizationFields() {
        Configuration cfg = new Configuration();
        ObjectNode raw = MAPPER.createObjectNode();
        raw.put("name", "  Acme Logistics  ");
        raw.put("lockScreenInfo", "  Property of Acme\r\nCall IT: +1-555-0100  ");
        raw.put("shortSupportMessage", "  Contact IT support  ");
        raw.put("longSupportMessage", "  Managed by Acme IT.\r\nEmail help@acme.example  ");

        ObjectNode clean = OrganizationPolicies.validateOrganization(raw, cfg);
        assertNotNull(clean);
        assertEquals("Acme Logistics", clean.get("name").asText());
        assertEquals("Property of Acme\nCall IT: +1-555-0100", clean.get("lockScreenInfo").asText());
        assertEquals("Contact IT support", clean.get("shortSupportMessage").asText());
        assertEquals("Managed by Acme IT.\nEmail help@acme.example", clean.get("longSupportMessage").asText());

        DesiredOrganization desired = OrganizationPolicies.toDesired(clean);
        assertNotNull(desired);
        assertEquals("Acme Logistics", desired.getName());
        assertEquals("Property of Acme\nCall IT: +1-555-0100", desired.getLockScreenInfo());
        assertEquals("Contact IT support", desired.getShortSupportMessage());
        assertEquals("Managed by Acme IT.\nEmail help@acme.example", desired.getLongSupportMessage());
    }

    @Test
    public void omitsBlankSubKeysWhileKeepingSetSubKeys() {
        ObjectNode raw = MAPPER.createObjectNode();
        raw.put("name", "Acme");
        raw.put("lockScreenInfo", "   ");
        raw.putNull("shortSupportMessage");

        ObjectNode clean = OrganizationPolicies.validateOrganization(raw, new Configuration());
        assertNotNull(clean);
        assertEquals(1, clean.size());
        assertEquals("Acme", clean.get("name").asText());
        assertFalse(clean.has("lockScreenInfo"));
        assertFalse(clean.has("shortSupportMessage"));
    }

    @Test
    public void rejectsNonObjectAndUnknownSubKeys() {
        Configuration cfg = new Configuration();
        expectError(OrganizationPolicies.ERROR_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.getNodeFactory().textNode("Acme"), cfg));
        expectError(OrganizationPolicies.ERROR_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.createArrayNode(), cfg));

        ObjectNode unknown = MAPPER.createObjectNode().put("brand", "Acme");
        expectError(OrganizationPolicies.ERROR_UNKNOWN_KEY,
                () -> OrganizationPolicies.validateOrganization(unknown, cfg));
    }

    @Test
    public void rejectsNonStringsControlCharsAndOversizedOrganizationSubKeys() {
        Configuration cfg = new Configuration();

        // Non-strings
        expectError(OrganizationPolicies.ERROR_NAME_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.createObjectNode().put("name", 123), cfg));
        expectError(OrganizationPolicies.ERROR_LOCK_SCREEN_INFO_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.createObjectNode().put("lockScreenInfo", true), cfg));
        expectError(OrganizationPolicies.ERROR_SHORT_SUPPORT_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.createObjectNode().put("shortSupportMessage", 42), cfg));
        ObjectNode badLong = MAPPER.createObjectNode();
        badLong.putObject("longSupportMessage");
        expectError(OrganizationPolicies.ERROR_LONG_SUPPORT_INVALID,
                () -> OrganizationPolicies.validateOrganization(badLong, cfg));

        // Control chars (including leading/trailing before trim)
        expectError(OrganizationPolicies.ERROR_NAME_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.createObjectNode().put("name", "Acme\nCorp"), cfg));
        expectError(OrganizationPolicies.ERROR_NAME_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.createObjectNode().put("name", "\tAcme"), cfg));
        expectError(OrganizationPolicies.ERROR_NAME_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.createObjectNode().put("name", "Acme\u0007"), cfg));
        expectError(OrganizationPolicies.ERROR_LOCK_SCREEN_INFO_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.createObjectNode().put("lockScreenInfo", "Call\tIT"), cfg));
        expectError(OrganizationPolicies.ERROR_LOCK_SCREEN_INFO_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.createObjectNode().put("lockScreenInfo", "\u0001Call IT"), cfg));
        expectError(OrganizationPolicies.ERROR_SHORT_SUPPORT_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.createObjectNode().put("shortSupportMessage", "Help\u0008"), cfg));
        expectError(OrganizationPolicies.ERROR_LONG_SUPPORT_INVALID,
                () -> OrganizationPolicies.validateOrganization(MAPPER.createObjectNode().put("longSupportMessage", "Line1\rLine2"), cfg));

        // Max length boundaries: exact max passes, max + 1 fails
        ObjectNode exactMax = MAPPER.createObjectNode();
        exactMax.put("name", repeat('a', OrganizationPolicies.MAX_NAME_LENGTH));
        exactMax.put("lockScreenInfo", repeat('b', OrganizationPolicies.MAX_LOCK_SCREEN_INFO_LENGTH));
        exactMax.put("shortSupportMessage", repeat('c', OrganizationPolicies.MAX_SHORT_SUPPORT_MESSAGE_LENGTH));
        exactMax.put("longSupportMessage", repeat('d', OrganizationPolicies.MAX_LONG_SUPPORT_MESSAGE_LENGTH));
        assertNotNull(OrganizationPolicies.validateOrganization(exactMax, cfg));

        expectError(OrganizationPolicies.ERROR_NAME_TOO_LONG,
                () -> OrganizationPolicies.validateOrganization(
                        MAPPER.createObjectNode().put("name", repeat('a', OrganizationPolicies.MAX_NAME_LENGTH + 1)), cfg));
        expectError(OrganizationPolicies.ERROR_LOCK_SCREEN_INFO_TOO_LONG,
                () -> OrganizationPolicies.validateOrganization(
                        MAPPER.createObjectNode().put("lockScreenInfo", repeat('b', OrganizationPolicies.MAX_LOCK_SCREEN_INFO_LENGTH + 1)), cfg));
        expectError(OrganizationPolicies.ERROR_SHORT_SUPPORT_TOO_LONG,
                () -> OrganizationPolicies.validateOrganization(
                        MAPPER.createObjectNode().put("shortSupportMessage", repeat('c', OrganizationPolicies.MAX_SHORT_SUPPORT_MESSAGE_LENGTH + 1)), cfg));
        expectError(OrganizationPolicies.ERROR_LONG_SUPPORT_TOO_LONG,
                () -> OrganizationPolicies.validateOrganization(
                        MAPPER.createObjectNode().put("longSupportMessage", repeat('d', OrganizationPolicies.MAX_LONG_SUPPORT_MESSAGE_LENGTH + 1)), cfg));
    }

    @Test
    public void validatesAndNormalizesAllThreeKioskTitleStates() {
        Configuration cfg = new Configuration();
        // 1. Null -> omitted (agent default)
        assertNull(OrganizationPolicies.validateKioskTitle(null, cfg));
        assertNull(OrganizationPolicies.validateKioskTitle(MAPPER.getNodeFactory().nullNode(), cfg));
        assertNull(OrganizationPolicies.toDesiredKioskTitle(MAPPER.getNodeFactory().nullNode()));

        // 2. Empty or whitespace-only -> "" (explicitly hidden header)
        JsonNode hidden = OrganizationPolicies.validateKioskTitle(MAPPER.getNodeFactory().textNode(""), cfg);
        assertNotNull(hidden);
        assertEquals("", hidden.asText());
        assertEquals("", OrganizationPolicies.toDesiredKioskTitle(hidden));

        JsonNode unicodeBlank = OrganizationPolicies.validateKioskTitle(MAPPER.getNodeFactory().textNode(" \u3000 "), cfg);
        assertNotNull(unicodeBlank);
        assertEquals("", unicodeBlank.asText());
        assertEquals("", OrganizationPolicies.toDesiredKioskTitle(unicodeBlank));

        // 3. Non-empty -> stripped custom title
        JsonNode trimmed = OrganizationPolicies.validateKioskTitle(
                MAPPER.getNodeFactory().textNode("\u3000 Store #42 POS \u3000"), cfg);
        assertEquals("Store #42 POS", trimmed.asText());
        assertEquals("Store #42 POS", OrganizationPolicies.toDesiredKioskTitle(trimmed));

        JsonNode exactMax = OrganizationPolicies.validateKioskTitle(
                MAPPER.getNodeFactory().textNode(repeat('k', OrganizationPolicies.MAX_KIOSK_TITLE_LENGTH)), cfg);
        assertEquals(OrganizationPolicies.MAX_KIOSK_TITLE_LENGTH, exactMax.asText().length());

        expectError(OrganizationPolicies.ERROR_KIOSK_TITLE_INVALID,
                () -> OrganizationPolicies.validateKioskTitle(MAPPER.getNodeFactory().numberNode(42), cfg));
        expectError(OrganizationPolicies.ERROR_KIOSK_TITLE_INVALID,
                () -> OrganizationPolicies.validateKioskTitle(MAPPER.getNodeFactory().textNode("Store\nPOS"), cfg));
        expectError(OrganizationPolicies.ERROR_KIOSK_TITLE_INVALID,
                () -> OrganizationPolicies.validateKioskTitle(MAPPER.getNodeFactory().textNode("\tStore POS"), cfg));
        expectError(OrganizationPolicies.ERROR_KIOSK_TITLE_TOO_LONG,
                () -> OrganizationPolicies.validateKioskTitle(
                        MAPPER.getNodeFactory().textNode(repeat('k', OrganizationPolicies.MAX_KIOSK_TITLE_LENGTH + 1)), cfg));
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        java.util.Arrays.fill(chars, c);
        return new String(chars);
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
