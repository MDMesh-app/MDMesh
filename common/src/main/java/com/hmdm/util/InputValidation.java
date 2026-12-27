/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.util;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.persistence.ValidationException;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure static domain validators enforced at DAO and write-resource boundaries.
 * Every refusal throws {@link ValidationException} with a named client error key.
 */
public final class InputValidation {

    public static final int MAX_APP_NAME = 500;
    public static final int MAX_APP_PKG = 100;
    public static final int MAX_APP_VERSION = 50;
    public static final int MAX_APP_URL = 500;
    public static final int MAX_APP_PARTS_JSON = 65_536;
    public static final int MAX_APP_PARTS_COUNT = 64;

    public static final int MAX_CONFIG_NAME = 100;
    public static final int MAX_QR_PARAMETERS = 16_384;

    public static final int MAX_USER_LOGIN = 30;
    public static final int MAX_USER_NAME = 50;
    public static final int MAX_USER_EMAIL = 50;

    public static final int MAX_GROUP_NAME = 100;
    public static final int MAX_ICON_NAME = 64;

    public static final int MAX_ROLLOUT_VERSION = 64;
    public static final int MAX_ROLLOUT_PACKAGE = 255;

    /** Android package name: >= 2 dot-separated segments, each starting with an ASCII letter. */
    private static final Pattern ANDROID_PACKAGE =
            Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$");

    /**
     * Pragmatic email format: allows single-label {@code localhost} (e.g. {@code admin@localhost} in dev seeding)
     * or standard dotted domains; rejects whitespace and ASCII control characters.
     */
    private static final Pattern EMAIL =
            Pattern.compile("^[^\\s@\\p{Cntrl}]+@(localhost|[^\\s@\\p{Cntrl}]+\\.[^\\s@\\p{Cntrl}.]{2,})$",
                    Pattern.CASE_INSENSITIVE);

    private static final Pattern HEX_64 = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern HH_MM = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");

    private static final Pattern TRAILING_COMMA_BEFORE_BRACE = Pattern.compile(",\\s*}\\s*$");
    private static final Pattern TRAILING_COMMA_AT_END = Pattern.compile(",\\s*$");

    private static final Set<String> WIFI_SECURITY_TYPES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("NONE", "WPA", "WEP", "EAP")));

    /** Largest integer JavaScript's JSON.parse represents without rounding (2^53 - 1). */
    private static final long MAX_SAFE_INTEGER = (1L << 53) - 1;

    private static final ObjectMapper STRICT_JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private InputValidation() {
    }

    /** Requires a non-blank string (trimmed) with at most {@code maxLen} Unicode code points. */
    public static String requireNonBlank(String value, int maxLen, String blankKey, String tooLongKey) {
        if (value == null) {
            throw new ValidationException(blankKey);
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new ValidationException(blankKey);
        }
        if (codePoints(trimmed) > maxLen) {
            throw new ValidationException(tooLongKey);
        }
        return trimmed;
    }

    /**
     * Trims only ASCII space ({@code ' '}) from both ends (matching PostgreSQL {@code btrim(name)} on
     * {@code configurations_customer_name_key}), preserving trailing tabs/newlines while requiring non-empty and
     * at most {@code maxLen} Unicode code points.
     */
    public static String requireNonBlankSpacesTrimmed(String value, int maxLen, String blankKey, String tooLongKey) {
        String raw = value == null ? "" : value;
        int start = 0;
        int end = raw.length();
        while (start < end && raw.charAt(start) == ' ') {
            start++;
        }
        while (end > start && raw.charAt(end - 1) == ' ') {
            end--;
        }
        String trimmed = raw.substring(start, end);
        if (trimmed.isEmpty()) {
            throw new ValidationException(blankKey);
        }
        if (codePoints(trimmed) > maxLen) {
            throw new ValidationException(tooLongKey);
        }
        return trimmed;
    }

    /** Requires a non-blank string with no ASCII control characters and at most {@code maxLen} code points. */
    public static String requireNoControlChars(String value, int maxLen, String blankKey, String tooLongKey,
                                               String invalidKey) {
        if (value == null) {
            throw new ValidationException(blankKey);
        }
        if (hasControlChars(value)) {
            throw new ValidationException(invalidKey);
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new ValidationException(blankKey);
        }
        if (codePoints(trimmed) > maxLen) {
            throw new ValidationException(tooLongKey);
        }
        return trimmed;
    }

    /** Allows null or any string of at most {@code maxLen} Unicode code points. */
    public static String optionalBounded(String value, int maxLen, String tooLongKey) {
        if (value == null) {
            return null;
        }
        if (codePoints(value) > maxLen) {
            throw new ValidationException(tooLongKey);
        }
        return value;
    }

    /** Requires a well-formed {@code http://} or {@code https://} URL of at most {@code maxLen} code points. */
    public static String requireHttpUrl(String value, int maxLen, String invalidKey) {
        if (value == null || hasControlChars(value)) {
            throw new ValidationException(invalidKey);
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || codePoints(trimmed) > maxLen || !HostedFiles.isHttpUrl(trimmed)) {
            throw new ValidationException(invalidKey);
        }
        return trimmed;
    }

    /** Allows null or blank (normalized to null); otherwise enforces {@link #requireHttpUrl}. */
    public static String optionalHttpUrl(String value, int maxLen, String invalidKey) {
        if (value == null) {
            return null;
        }
        if (hasControlChars(value)) {
            throw new ValidationException(invalidKey);
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return requireHttpUrl(trimmed, maxLen, invalidKey);
    }

    /**
     * Requires a valid Android package name of at most {@code maxLen} code points. When {@code allowSystemFramework}
     * is true, the single-segment Android framework package {@code "android"} is also permitted.
     */
    public static String requireAndroidPackage(String value, int maxLen, boolean allowSystemFramework,
                                               String invalidKey) {
        if (value == null || hasControlChars(value)) {
            throw new ValidationException(invalidKey);
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || codePoints(trimmed) > maxLen) {
            throw new ValidationException(invalidKey);
        }
        if (allowSystemFramework && "android".equals(trimmed)) {
            return trimmed;
        }
        if (!ANDROID_PACKAGE.matcher(trimmed).matches()) {
            throw new ValidationException(invalidKey);
        }
        return trimmed;
    }

    /**
     * Allows null or empty string; otherwise trims and enforces length {@code <= maxLen} and pragmatic email format
     * (including {@code @localhost}).
     */
    public static String optionalEmail(String value, int maxLen, String invalidKey) {
        if (value == null) {
            return null;
        }
        if (hasControlChars(value)) {
            throw new ValidationException(invalidKey);
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (codePoints(trimmed) > maxLen || !EMAIL.matcher(trimmed).matches()) {
            throw new ValidationException(invalidKey);
        }
        return trimmed;
    }

    /** Allows null or blank (normalized to null); otherwise requires 64 hexadecimal characters. */
    public static String optionalSha256(String value, String invalidKey) {
        if (value == null) {
            return null;
        }
        if (hasControlChars(value)) {
            throw new ValidationException(invalidKey);
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (!HEX_64.matcher(trimmed).matches()) {
            throw new ValidationException(invalidKey);
        }
        return trimmed;
    }

    /**
     * Allows null or blank (normalized to null); otherwise validates split-bundle {@code parts} JSON
     * ({@code [{url, sha256?, name?}]}): a non-empty JSON array of at most {@value #MAX_APP_PARTS_COUNT} objects
     * (at most {@value #MAX_APP_PARTS_JSON} chars total), each with a valid HTTP(S) {@code url}, optional 64-hex
     * {@code sha256}, and optional control-char-free {@code name}.
     */
    public static String optionalParts(String value, String invalidKey, String invalidUrlKey, String invalidSha256Key) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_APP_PARTS_JSON) {
            throw new ValidationException(invalidKey);
        }
        final JsonNode node;
        try {
            node = STRICT_JSON.readTree(trimmed);
        } catch (IOException e) {
            throw new ValidationException(invalidKey);
        }
        if (node == null || !node.isArray() || node.size() == 0 || node.size() > MAX_APP_PARTS_COUNT) {
            throw new ValidationException(invalidKey);
        }
        for (JsonNode part : node) {
            if (part == null || !part.isObject()) {
                throw new ValidationException(invalidKey);
            }
            JsonNode urlNode = part.get("url");
            if (urlNode == null || !urlNode.isTextual()) {
                throw new ValidationException(invalidUrlKey);
            }
            requireHttpUrl(urlNode.asText(), MAX_APP_URL, invalidUrlKey);

            JsonNode shaNode = part.get("sha256");
            if (shaNode != null && !shaNode.isNull()) {
                if (!shaNode.isTextual()) {
                    throw new ValidationException(invalidSha256Key);
                }
                optionalSha256(shaNode.asText(), invalidSha256Key);
            }

            JsonNode nameNode = part.get("name");
            if (nameNode != null && !nameNode.isNull()) {
                if (!nameNode.isTextual() || hasControlChars(nameNode.asText())
                        || codePoints(nameNode.asText()) > MAX_APP_NAME) {
                    throw new ValidationException(invalidKey);
                }
            }
        }
        return trimmed;
    }

    /** Requires a non-null strictly positive integer ({@code > 0}). */
    public static int requirePositiveInt(Integer value, String invalidKey) {
        if (value == null || value <= 0) {
            throw new ValidationException(invalidKey);
        }
        return value;
    }

    /** Allows null or blank (normalized to null); otherwise requires one of {@code NONE}, {@code WPA}, {@code WEP}, {@code EAP}. */
    public static String optionalWifiSecurityType(String value, String invalidKey) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (!WIFI_SECURITY_TYPES.contains(trimmed)) {
            throw new ValidationException(invalidKey);
        }
        return trimmed;
    }

    /** Allows null or blank (normalized to null); otherwise requires {@code HH:MM} (00:00 through 23:59). */
    public static String optionalHhMm(String value, String invalidKey) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (!HH_MM.matcher(trimmed).matches()) {
            throw new ValidationException(invalidKey);
        }
        return trimmed;
    }

    /**
     * Normalizes configuration {@code qrParameters} in parity with {@code web/src/enroll/provisioning.ts} and
     * {@code QRCodeResource.qrParametersMembers}: accepts a JSON object or its brace-less members (with optional
     * trailing comma), rejects non-objects, non-exact numbers, and payloads over {@value #MAX_QR_PARAMETERS} chars.
     * Blank input or an empty {@code {}} normalizes to {@code null}.
     */
    public static String normalizeQrParameters(String raw, String invalidKey) {
        if (raw == null) {
            return null;
        }
        String body = trimEdgeSpaces(raw);
        if (body.isEmpty()) {
            return null;
        }
        if (body.length() > MAX_QR_PARAMETERS) {
            throw new ValidationException(invalidKey);
        }
        if (body.startsWith("{")) {
            body = TRAILING_COMMA_BEFORE_BRACE.matcher(body).replaceFirst("}");
        } else if (!body.startsWith("[")) {
            body = "{" + TRAILING_COMMA_AT_END.matcher(body).replaceFirst("") + "}";
        }
        final JsonNode node;
        try {
            node = STRICT_JSON.readTree(body);
        } catch (IOException e) {
            throw new ValidationException(invalidKey);
        }
        if (node == null || !node.isObject()) {
            throw new ValidationException(invalidKey);
        }
        if (!hasOnlyExactNumbers(node)) {
            throw new ValidationException(invalidKey);
        }
        if (node.size() == 0) {
            return null;
        }
        try {
            String normalized = STRICT_JSON.writeValueAsString(node);
            if (normalized.length() > MAX_QR_PARAMETERS) {
                throw new ValidationException(invalidKey);
            }
            return normalized;
        } catch (IOException e) {
            throw new ValidationException(invalidKey);
        }
    }

    private static boolean hasOnlyExactNumbers(JsonNode node) {
        if (node.isNumber()) {
            if (node.isIntegralNumber()) {
                if (!node.canConvertToLong()) {
                    return false;
                }
                long v = node.longValue();
                return v >= -MAX_SAFE_INTEGER && v <= MAX_SAFE_INTEGER;
            }
            if (node.isFloatingPointNumber()) {
                double v = node.doubleValue();
                if (!Double.isFinite(v)) {
                    return false;
                }
                // Match JS Number.isInteger && !Number.isSafeInteger for whole numbers written as floats (e.g. 1e20).
                if (Math.rint(v) == v && Math.abs(v) > MAX_SAFE_INTEGER) {
                    return false;
                }
                return true;
            }
            return false;
        }
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                if (!hasOnlyExactNumbers(fields.next().getValue())) {
                    return false;
                }
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                if (!hasOnlyExactNumbers(child)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static String trimEdgeSpaces(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isEdgeSpace(text.charAt(start))) {
            start++;
        }
        while (end > start && isEdgeSpace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    private static boolean isEdgeSpace(char c) {
        return c <= ' ' || Character.isSpaceChar(c) || c == '\uFEFF';
    }

    private static boolean hasControlChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static int codePoints(String s) {
        return s.codePointCount(0, s.length());
    }
}
