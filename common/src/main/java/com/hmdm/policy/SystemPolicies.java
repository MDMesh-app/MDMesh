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

import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/**
 * Validator, normalizer, and desired-config projector for {@code configurations.policies["system"]}.
 *
 * <p>Every sub-key is optional. An empty object ({@code {}}) or an object whose sub-keys are all
 * {@code null} normalizes to {@code null} (omitted from {@code configurations.policies}) so untouched
 * configurations keep zero revision drift.</p>
 */
public final class SystemPolicies {

    public static final String KEY_SCREEN_TIMEOUT = "screenTimeout";
    public static final String KEY_TIME_ZONE = "timeZone";
    public static final String KEY_AUTO_TIME = "autoTime";
    public static final String KEY_AUTO_BRIGHTNESS = "autoBrightness";
    public static final String KEY_BRIGHTNESS = "brightness";
    public static final String KEY_KEEP_SCREEN_ON = "keepScreenOn";

    public static final int MIN_SCREEN_TIMEOUT_SECONDS = 15;
    public static final int MAX_SCREEN_TIMEOUT_SECONDS = 3600;
    public static final int MIN_BRIGHTNESS_PERCENT = 0;
    public static final int MAX_BRIGHTNESS_PERCENT = 100;

    public static final String ERROR_INVALID = "error.policies.system.invalid";
    public static final String ERROR_SCREEN_TIMEOUT_INVALID = "error.policies.system.screenTimeout.invalid";
    public static final String ERROR_TIME_ZONE_INVALID = "error.policies.system.timeZone.invalid";
    public static final String ERROR_AUTO_TIME_INVALID = "error.policies.system.autoTime.invalid";
    public static final String ERROR_AUTO_BRIGHTNESS_INVALID = "error.policies.system.autoBrightness.invalid";
    public static final String ERROR_BRIGHTNESS_INVALID = "error.policies.system.brightness.invalid";
    public static final String ERROR_KEEP_SCREEN_ON_INVALID = "error.policies.system.keepScreenOn.invalid";

    private static final Set<String> ALLOWED_KEYS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            KEY_SCREEN_TIMEOUT, KEY_TIME_ZONE, KEY_AUTO_TIME,
            KEY_AUTO_BRIGHTNESS, KEY_BRIGHTNESS, KEY_KEEP_SCREEN_ON)));

    private static final Set<String> AVAILABLE_ZONE_IDS = Collections.unmodifiableSet(ZoneId.getAvailableZoneIds());

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SystemPolicies() {}

    /**
     * Validates and canonicalizes {@code policies.system}. Returns {@code null} when no sub-keys are
     * set so {@link CorePolicies} omits the key and avoids desired-config revision drift.
     */
    public static ObjectNode validateSystem(JsonNode value, Configuration configuration) {
        DesiredSystemSettings desired = parseAndValidate(value);
        return desired == null ? null : toJson(desired);
    }

    /**
     * Converts a stored {@code policies.system} JSON node into a {@link DesiredSystemSettings},
     * or returns {@code null} when absent, empty, or invalid.
     */
    public static DesiredSystemSettings toDesired(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return parseAndValidate(value);
        } catch (ValidationException e) {
            return null;
        }
    }

    private static DesiredSystemSettings parseAndValidate(JsonNode value) {
        if (value == null || !value.isObject()) {
            throw new ValidationException(ERROR_INVALID);
        }
        Iterator<String> fieldNames = value.fieldNames();
        while (fieldNames.hasNext()) {
            if (!ALLOWED_KEYS.contains(fieldNames.next())) {
                throw new ValidationException(ERROR_INVALID);
            }
        }

        Integer screenTimeout = parseIntInRange(
                value.get(KEY_SCREEN_TIMEOUT),
                MIN_SCREEN_TIMEOUT_SECONDS,
                MAX_SCREEN_TIMEOUT_SECONDS,
                ERROR_SCREEN_TIMEOUT_INVALID);
        String timeZone = parseTimeZone(value.get(KEY_TIME_ZONE));
        Boolean autoTime = parseBoolean(value.get(KEY_AUTO_TIME), ERROR_AUTO_TIME_INVALID);
        Boolean autoBrightness = parseBoolean(value.get(KEY_AUTO_BRIGHTNESS), ERROR_AUTO_BRIGHTNESS_INVALID);
        Integer brightness = parseIntInRange(
                value.get(KEY_BRIGHTNESS),
                MIN_BRIGHTNESS_PERCENT,
                MAX_BRIGHTNESS_PERCENT,
                ERROR_BRIGHTNESS_INVALID);
        Boolean keepScreenOn = parseBoolean(value.get(KEY_KEEP_SCREEN_ON), ERROR_KEEP_SCREEN_ON_INVALID);

        if (screenTimeout == null && timeZone == null && autoTime == null
                && autoBrightness == null && brightness == null && keepScreenOn == null) {
            return null;
        }

        DesiredSystemSettings desired = new DesiredSystemSettings();
        desired.setScreenTimeout(screenTimeout);
        desired.setTimeZone(timeZone);
        desired.setAutoTime(autoTime);
        desired.setAutoBrightness(autoBrightness);
        desired.setBrightness(brightness);
        desired.setKeepScreenOn(keepScreenOn);
        return desired;
    }

    private static Integer parseIntInRange(JsonNode node, int min, int max, String errorKey) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new ValidationException(errorKey);
        }
        int v = node.intValue();
        if (v < min || v > max) {
            throw new ValidationException(errorKey);
        }
        return v;
    }

    private static Boolean parseBoolean(JsonNode node, String errorKey) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isBoolean()) {
            throw new ValidationException(errorKey);
        }
        return node.booleanValue();
    }

    private static String parseTimeZone(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new ValidationException(ERROR_TIME_ZONE_INVALID);
        }
        String zone = node.asText();
        if (zone.isEmpty() || !AVAILABLE_ZONE_IDS.contains(zone)) {
            throw new ValidationException(ERROR_TIME_ZONE_INVALID);
        }
        return zone;
    }

    private static ObjectNode toJson(DesiredSystemSettings desired) {
        ObjectNode out = MAPPER.createObjectNode();
        if (desired.getScreenTimeout() != null) {
            out.put(KEY_SCREEN_TIMEOUT, desired.getScreenTimeout());
        }
        if (desired.getTimeZone() != null) {
            out.put(KEY_TIME_ZONE, desired.getTimeZone());
        }
        if (desired.getAutoTime() != null) {
            out.put(KEY_AUTO_TIME, desired.getAutoTime());
        }
        if (desired.getAutoBrightness() != null) {
            out.put(KEY_AUTO_BRIGHTNESS, desired.getAutoBrightness());
        }
        if (desired.getBrightness() != null) {
            out.put(KEY_BRIGHTNESS, desired.getBrightness());
        }
        if (desired.getKeepScreenOn() != null) {
            out.put(KEY_KEEP_SCREEN_ON, desired.getKeepScreenOn());
        }
        return out;
    }
}
