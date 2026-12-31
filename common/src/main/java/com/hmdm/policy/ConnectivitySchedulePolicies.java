/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.rest.json.agent.DesiredCheckInSchedule;

import java.util.Collections;
import java.util.Iterator;
import java.util.Set;

/**
 * Validator, canonicalizer, and desired-config projector for {@code configurations.policies["checkInSchedule"]}.
 *
 * <p>Enforces the wrapper-only connectivity schedule rules pinned by {@code proto/vectors/checkin-schedule.json}
 * without tightening the shared {@link DailyTimeWindow} primitive: {@code window.days} is required, non-empty,
 * unique ISO-8601 weekdays {@code 1..7} sorted ascending before storage/hashing, and open duration
 * {@code (endMinute - startMinute + 1440) % 1440} must be in {@code 60..1380} minutes.</p>
 */
public final class ConnectivitySchedulePolicies {

    public static final String KEY_WINDOW = "window";

    public static final int MIN_DURATION_MINUTES = 60;
    public static final int MAX_DURATION_MINUTES = 1380;
    public static final int MINUTES_PER_DAY = 1440;

    public static final String ERROR_INVALID = "error.policies.checkInSchedule.invalid";
    public static final String ERROR_WINDOW_REQUIRED = "error.policies.checkInSchedule.window.required";
    public static final String ERROR_WINDOW_INVALID = "error.policies.checkInSchedule.window.invalid";
    public static final String ERROR_DAYS_REQUIRED = "error.policies.checkInSchedule.days.required";
    public static final String ERROR_DURATION_INVALID = "error.policies.checkInSchedule.duration.invalid";

    private static final Set<String> ALLOWED_KEYS = Collections.singleton(KEY_WINDOW);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ConnectivitySchedulePolicies() {}

    /**
     * Validates and canonicalizes {@code policies.checkInSchedule}.
     *
     * <p>Days are sorted ascending so canonical JSON and desired-config revision hashing are deterministic.</p>
     */
    public static ObjectNode validateCheckInSchedule(JsonNode value, Configuration configuration) {
        DailyTimeWindow window = parseAndValidateWindow(value);
        ObjectNode out = MAPPER.createObjectNode();
        out.set(KEY_WINDOW, TimeWindows.toJson(window, MAPPER));
        return out;
    }

    /**
     * Public projection helper for {@link com.hmdm.util.DesiredConfigBuilder}: converts a stored
     * {@code policies.checkInSchedule} JSON node into a {@link DesiredCheckInSchedule}, or returns
     * {@code null} when absent or invalid.
     */
    public static DesiredCheckInSchedule toDesired(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            DailyTimeWindow window = parseAndValidateWindow(value);
            DesiredCheckInSchedule schedule = new DesiredCheckInSchedule();
            schedule.setWindow(new DesiredCheckInSchedule.WindowSpec(
                    window.days(),
                    window.startMinute(),
                    window.endMinute()));
            return schedule;
        } catch (ValidationException e) {
            return null;
        }
    }

    /** Computes nominal open duration in minutes ({@code 1..1439}) for a valid {@link DailyTimeWindow}. */
    public static int durationMinutes(int startMinute, int endMinute) {
        return (endMinute - startMinute + MINUTES_PER_DAY) % MINUTES_PER_DAY;
    }

    private static DailyTimeWindow parseAndValidateWindow(JsonNode value) {
        if (value == null || !value.isObject()) {
            throw new ValidationException(ERROR_INVALID);
        }
        Iterator<String> fieldNames = value.fieldNames();
        while (fieldNames.hasNext()) {
            if (!ALLOWED_KEYS.contains(fieldNames.next())) {
                throw new ValidationException(ERROR_INVALID);
            }
        }

        JsonNode windowNode = value.get(KEY_WINDOW);
        if (windowNode == null || windowNode.isNull()) {
            throw new ValidationException(ERROR_WINDOW_REQUIRED);
        }
        if (!windowNode.isObject()) {
            throw new ValidationException(ERROR_WINDOW_INVALID);
        }

        JsonNode daysNode = windowNode.get(TimeWindows.KEY_DAYS);
        if (daysNode == null || daysNode.isNull()) {
            throw new ValidationException(ERROR_DAYS_REQUIRED);
        }
        if (daysNode.isArray() && daysNode.size() == 0) {
            throw new ValidationException(ERROR_DAYS_REQUIRED);
        }

        final DailyTimeWindow window;
        try {
            window = TimeWindows.parse(windowNode);
        } catch (ValidationException e) {
            throw new ValidationException(ERROR_WINDOW_INVALID);
        }

        if (window.days() == null || window.days().isEmpty()) {
            throw new ValidationException(ERROR_DAYS_REQUIRED);
        }
        int duration = durationMinutes(window.startMinute(), window.endMinute());
        if (duration < MIN_DURATION_MINUTES || duration > MAX_DURATION_MINUTES) {
            throw new ValidationException(ERROR_DURATION_INVALID);
        }
        return window;
    }
}
