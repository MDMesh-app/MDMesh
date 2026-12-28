/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.rest.json.agent.DesiredOrganization;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/**
 * Validator, normalizer, and desired-config projector for {@code configurations.policies["organization"]}
 * and {@code configurations.policies["kioskTitle"]}.
 */
public final class OrganizationPolicies {

    public static final String KEY_NAME = "name";
    public static final String KEY_LOCK_SCREEN_INFO = "lockScreenInfo";
    public static final String KEY_SHORT_SUPPORT_MESSAGE = "shortSupportMessage";
    public static final String KEY_LONG_SUPPORT_MESSAGE = "longSupportMessage";

    public static final int MAX_NAME_LENGTH = 128;
    public static final int MAX_LOCK_SCREEN_INFO_LENGTH = 256;
    public static final int MAX_SHORT_SUPPORT_MESSAGE_LENGTH = 200;
    public static final int MAX_LONG_SUPPORT_MESSAGE_LENGTH = 1000;
    public static final int MAX_KIOSK_TITLE_LENGTH = 80;

    public static final String ERROR_INVALID = "error.policies.organization.invalid";
    public static final String ERROR_UNKNOWN_KEY = "error.policies.organization.unknownKey";
    public static final String ERROR_NAME_INVALID = "error.policies.organization.name.invalid";
    public static final String ERROR_NAME_TOO_LONG = "error.policies.organization.name.tooLong";
    public static final String ERROR_LOCK_SCREEN_INFO_INVALID = "error.policies.organization.lockScreenInfo.invalid";
    public static final String ERROR_LOCK_SCREEN_INFO_TOO_LONG = "error.policies.organization.lockScreenInfo.tooLong";
    public static final String ERROR_SHORT_SUPPORT_INVALID = "error.policies.organization.shortSupportMessage.invalid";
    public static final String ERROR_SHORT_SUPPORT_TOO_LONG = "error.policies.organization.shortSupportMessage.tooLong";
    public static final String ERROR_LONG_SUPPORT_INVALID = "error.policies.organization.longSupportMessage.invalid";
    public static final String ERROR_LONG_SUPPORT_TOO_LONG = "error.policies.organization.longSupportMessage.tooLong";

    public static final String ERROR_KIOSK_TITLE_INVALID = "error.policies.kioskTitle.invalid";
    public static final String ERROR_KIOSK_TITLE_TOO_LONG = "error.policies.kioskTitle.tooLong";

    private static final Set<String> ALLOWED_KEYS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(KEY_NAME, KEY_LOCK_SCREEN_INFO, KEY_SHORT_SUPPORT_MESSAGE, KEY_LONG_SUPPORT_MESSAGE)));

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OrganizationPolicies() {}

    /**
     * Validates and canonicalizes {@code policies.organization}.
     *
     * <p>Trims whitespace, strips blank/null sub-keys, and returns {@code null} when no sub-key remains
     * so empty {@code {}} causes zero desired-config revision drift.</p>
     */
    public static ObjectNode validateOrganization(JsonNode value, Configuration configuration) {
        DesiredOrganization desired = parseAndValidateOrganization(value);
        return desired == null ? null : toJson(desired);
    }

    /**
     * Validates and canonicalizes {@code policies.kioskTitle}.
     *
     * <p>Three states: {@code null}/absent omits the key (agent default, zero revision drift);
     * empty/whitespace-only string normalizes to {@code ""} (explicitly hides the launcher header);
     * non-empty text is stripped of leading/trailing Unicode whitespace (up to 80 characters).</p>
     */
    public static JsonNode validateKioskTitle(JsonNode value, Configuration configuration) {
        String clean = validateKioskTitleString(value);
        return clean == null ? null : TextNode.valueOf(clean);
    }

    /**
     * Converts a stored {@code policies.organization} JSON node into a {@link DesiredOrganization},
     * or returns {@code null} when absent, empty, or invalid.
     */
    public static DesiredOrganization toDesired(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return parseAndValidateOrganization(value);
        } catch (ValidationException e) {
            return null;
        }
    }

    /**
     * Converts a stored {@code policies.kioskTitle} JSON node into {@code null} (agent default),
     * {@code ""} (explicitly hidden header), or a stripped custom title string.
     */
    public static String toDesiredKioskTitle(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return validateKioskTitleString(value);
        } catch (ValidationException e) {
            return null;
        }
    }

    private static DesiredOrganization parseAndValidateOrganization(JsonNode value) {
        if (value == null || !value.isObject()) {
            throw new ValidationException(ERROR_INVALID);
        }
        Iterator<String> fieldNames = value.fieldNames();
        while (fieldNames.hasNext()) {
            if (!ALLOWED_KEYS.contains(fieldNames.next())) {
                throw new ValidationException(ERROR_UNKNOWN_KEY);
            }
        }

        String name = validateSingleLine(value.get(KEY_NAME), MAX_NAME_LENGTH,
                ERROR_NAME_INVALID, ERROR_NAME_TOO_LONG);
        String lockScreenInfo = validateMultiLine(value.get(KEY_LOCK_SCREEN_INFO), MAX_LOCK_SCREEN_INFO_LENGTH,
                ERROR_LOCK_SCREEN_INFO_INVALID, ERROR_LOCK_SCREEN_INFO_TOO_LONG);
        String shortSupport = validateMultiLine(value.get(KEY_SHORT_SUPPORT_MESSAGE), MAX_SHORT_SUPPORT_MESSAGE_LENGTH,
                ERROR_SHORT_SUPPORT_INVALID, ERROR_SHORT_SUPPORT_TOO_LONG);
        String longSupport = validateMultiLine(value.get(KEY_LONG_SUPPORT_MESSAGE), MAX_LONG_SUPPORT_MESSAGE_LENGTH,
                ERROR_LONG_SUPPORT_INVALID, ERROR_LONG_SUPPORT_TOO_LONG);

        if (name == null && lockScreenInfo == null && shortSupport == null && longSupport == null) {
            return null;
        }

        DesiredOrganization desired = new DesiredOrganization();
        desired.setName(name);
        desired.setLockScreenInfo(lockScreenInfo);
        desired.setShortSupportMessage(shortSupport);
        desired.setLongSupportMessage(longSupport);
        return desired;
    }

    private static String validateKioskTitleString(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new ValidationException(ERROR_KIOSK_TITLE_INVALID);
        }
        String raw = node.asText();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isISOControl(ch) || ch == '\u2028' || ch == '\u2029') {
                throw new ValidationException(ERROR_KIOSK_TITLE_INVALID);
            }
        }
        String stripped = stripWhitespace(raw);
        if (stripped.length() > MAX_KIOSK_TITLE_LENGTH) {
            throw new ValidationException(ERROR_KIOSK_TITLE_TOO_LONG);
        }
        return stripped;
    }

    private static String validateSingleLine(JsonNode node, int maxLength, String invalidError, String tooLongError) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new ValidationException(invalidError);
        }
        String raw = node.asText();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isISOControl(ch) || ch == '\u2028' || ch == '\u2029') {
                throw new ValidationException(invalidError);
            }
        }
        String stripped = stripWhitespace(raw);
        if (stripped.isEmpty()) {
            return null;
        }
        if (stripped.length() > maxLength) {
            throw new ValidationException(tooLongError);
        }
        return stripped;
    }

    private static String validateMultiLine(JsonNode node, int maxLength, String invalidError, String tooLongError) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new ValidationException(invalidError);
        }
        String raw = node.asText().replace("\r\n", "\n");
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isISOControl(ch) && ch != '\n') {
                throw new ValidationException(invalidError);
            }
        }
        String stripped = stripWhitespace(raw);
        if (stripped.isEmpty()) {
            return null;
        }
        if (stripped.length() > maxLength) {
            throw new ValidationException(tooLongError);
        }
        return stripped;
    }

    /** Unicode-aware strip matching Java 11+ {@code String.strip()}, Kotlin {@code trim()}, and JS {@code trim()}. */
    private static String stripWhitespace(String s) {
        int start = 0;
        int end = s.length();
        while (start < end) {
            int cp = s.codePointAt(start);
            if (!Character.isWhitespace(cp)) break;
            start += Character.charCount(cp);
        }
        while (end > start) {
            int cp = s.codePointBefore(end);
            if (!Character.isWhitespace(cp)) break;
            end -= Character.charCount(cp);
        }
        return s.substring(start, end);
    }

    private static ObjectNode toJson(DesiredOrganization desired) {
        ObjectNode out = MAPPER.createObjectNode();
        if (desired.getName() != null) {
            out.put(KEY_NAME, desired.getName());
        }
        if (desired.getLockScreenInfo() != null) {
            out.put(KEY_LOCK_SCREEN_INFO, desired.getLockScreenInfo());
        }
        if (desired.getShortSupportMessage() != null) {
            out.put(KEY_SHORT_SUPPORT_MESSAGE, desired.getShortSupportMessage());
        }
        if (desired.getLongSupportMessage() != null) {
            out.put(KEY_LONG_SUPPORT_MESSAGE, desired.getLongSupportMessage());
        }
        return out;
    }
}
