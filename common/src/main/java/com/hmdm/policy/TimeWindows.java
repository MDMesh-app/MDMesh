/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Strict parser and canonicalizer for {@link DailyTimeWindow} policy values.
 *
 * <p>Pinned by {@code proto/vectors/daily-time-window.json}.</p>
 */
public final class TimeWindows {

    public static final String KEY_START_MINUTE = "startMinute";
    public static final String KEY_END_MINUTE = "endMinute";
    public static final String KEY_DAYS = "days";

    private static final Set<String> ALLOWED_KEYS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(KEY_START_MINUTE, KEY_END_MINUTE, KEY_DAYS)));

    private TimeWindows() {}

    /**
     * Parses and validates a JSON object representing a {@link DailyTimeWindow}.
     *
     * @throws ValidationException with {@link CorePolicies#ERROR_INVALID_VALUE} on any invalid shape,
     *                             unknown key, non-integer number, out-of-range value, or duplicate/empty days.
     */
    public static DailyTimeWindow parse(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new ValidationException(CorePolicies.ERROR_INVALID_VALUE);
        }
        Iterator<String> fieldNames = node.fieldNames();
        while (fieldNames.hasNext()) {
            if (!ALLOWED_KEYS.contains(fieldNames.next())) {
                throw new ValidationException(CorePolicies.ERROR_INVALID_VALUE);
            }
        }
        int startMinute = requireStrictInt(node.get(KEY_START_MINUTE));
        int endMinute = requireStrictInt(node.get(KEY_END_MINUTE));

        List<Integer> days = null;
        JsonNode daysNode = node.get(KEY_DAYS);
        if (daysNode != null && !daysNode.isNull()) {
            if (!daysNode.isArray() || daysNode.size() == 0) {
                throw new ValidationException(CorePolicies.ERROR_INVALID_VALUE);
            }
            days = new ArrayList<Integer>(daysNode.size());
            for (JsonNode item : daysNode) {
                days.add(requireStrictInt(item));
            }
        }
        return new DailyTimeWindow(startMinute, endMinute, days);
    }

    /** Serializes a validated {@link DailyTimeWindow} to its canonical JSON representation. */
    public static ObjectNode toJson(DailyTimeWindow window, ObjectMapper mapper) {
        ObjectNode out = mapper.createObjectNode();
        out.put(KEY_START_MINUTE, window.startMinute());
        out.put(KEY_END_MINUTE, window.endMinute());
        if (window.days() != null) {
            ArrayNode arr = out.putArray(KEY_DAYS);
            List<Integer> sorted = new ArrayList<Integer>(window.days());
            Collections.sort(sorted);
            for (Integer day : sorted) {
                arr.add(day);
            }
        }
        return out;
    }

    private static int requireStrictInt(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new ValidationException(CorePolicies.ERROR_INVALID_VALUE);
        }
        return node.intValue();
    }
}
