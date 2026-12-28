/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.rest.json.agent.DesiredSystemUpdate;

import java.time.MonthDay;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validator, normalizer, and desired-config projector for {@code configurations.policies["systemUpdate"]}.
 *
 * <p>Enforces Android {@code SystemUpdatePolicy} and {@code FreezePeriod} constraints at the server write
 * boundary so invalid schedules or freeze windows are rejected before persisting.</p>
 */
public final class UpdatePolicies {

    public static final String POLICY_AUTOMATIC = "automatic";
    public static final String POLICY_WINDOWED = "windowed";
    public static final String POLICY_POSTPONE = "postpone";

    public static final String KEY_POLICY = "policy";
    public static final String KEY_WINDOW_START = "windowStart";
    public static final String KEY_WINDOW_END = "windowEnd";
    public static final String KEY_FREEZE_PERIODS = "freezePeriods";
    public static final String KEY_START = "start";
    public static final String KEY_END = "end";

    public static final int MAX_FREEZE_PERIODS = 10;
    public static final int MAX_FREEZE_DAYS = 90;
    public static final int MIN_FREEZE_SEPARATION_DAYS = 60;

    public static final String ERROR_INVALID = "error.policies.systemUpdate.invalid";
    public static final String ERROR_POLICY_INVALID = "error.policies.systemUpdate.policy.invalid";
    public static final String ERROR_WINDOW_REQUIRED = "error.policies.systemUpdate.window.required";
    public static final String ERROR_WINDOW_FORBIDDEN = "error.policies.systemUpdate.window.forbidden";
    public static final String ERROR_WINDOW_INVALID = "error.policies.systemUpdate.window.invalid";
    public static final String ERROR_FREEZE_TOO_MANY = "error.policies.systemUpdate.freezePeriods.tooMany";
    public static final String ERROR_FREEZE_INVALID = "error.policies.systemUpdate.freezePeriods.invalid";
    public static final String ERROR_FREEZE_TOO_LONG = "error.policies.systemUpdate.freezePeriods.tooLong";
    public static final String ERROR_FREEZE_TOO_CLOSE = "error.policies.systemUpdate.freezePeriods.tooClose";

    private static final int DUMMY_NON_LEAP_YEAR = 2001;
    private static final int DAYS_IN_YEAR = 365;
    private static final Pattern MONTH_DAY_PATTERN = Pattern.compile("^\\d{2}-\\d{2}$");

    private static final Set<String> VALID_POLICIES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(POLICY_AUTOMATIC, POLICY_WINDOWED, POLICY_POSTPONE)));

    private static final Set<String> ALLOWED_KEYS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(KEY_POLICY, KEY_WINDOW_START, KEY_WINDOW_END, KEY_FREEZE_PERIODS)));

    private static final Set<String> ALLOWED_FREEZE_KEYS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(KEY_START, KEY_END)));

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private UpdatePolicies() {}

    /**
     * Validates and canonicalizes {@code policies.systemUpdate}.
     *
     * <p>Omits {@code windowStart}/{@code windowEnd} when {@code policy != "windowed"} and omits
     * {@code freezePeriods} when empty.</p>
     */
    public static ObjectNode validateSystemUpdate(JsonNode value, Configuration configuration) {
        DesiredSystemUpdate desired = parseAndValidate(value);
        return toJson(desired);
    }

    /**
     * Converts a stored {@code policies.systemUpdate} JSON node into a {@link DesiredSystemUpdate},
     * or returns {@code null} when absent or invalid.
     */
    public static DesiredSystemUpdate toDesired(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return parseAndValidate(value);
        } catch (ValidationException e) {
            return null;
        }
    }

    private static DesiredSystemUpdate parseAndValidate(JsonNode value) {
        if (value == null || !value.isObject()) {
            throw new ValidationException(ERROR_INVALID);
        }
        Iterator<String> fieldNames = value.fieldNames();
        while (fieldNames.hasNext()) {
            if (!ALLOWED_KEYS.contains(fieldNames.next())) {
                throw new ValidationException(ERROR_INVALID);
            }
        }

        JsonNode policyNode = value.get(KEY_POLICY);
        if (policyNode == null || !policyNode.isTextual() || !VALID_POLICIES.contains(policyNode.asText())) {
            throw new ValidationException(ERROR_POLICY_INVALID);
        }
        String policy = policyNode.asText();

        JsonNode startNode = value.get(KEY_WINDOW_START);
        JsonNode endNode = value.get(KEY_WINDOW_END);
        boolean hasStart = startNode != null && !startNode.isNull();
        boolean hasEnd = endNode != null && !endNode.isNull();

        Integer windowStart = null;
        Integer windowEnd = null;
        if (POLICY_WINDOWED.equals(policy)) {
            if (!hasStart || !hasEnd) {
                throw new ValidationException(ERROR_WINDOW_REQUIRED);
            }
            int start = requireStrictInt(startNode, ERROR_WINDOW_INVALID);
            int end = requireStrictInt(endNode, ERROR_WINDOW_INVALID);
            try {
                // Share the canonical daily time-window invariants (0..1439, start != end, overnight wrap allowed).
                DailyTimeWindow validated = new DailyTimeWindow(start, end, null);
                windowStart = validated.startMinute();
                windowEnd = validated.endMinute();
            } catch (ValidationException e) {
                throw new ValidationException(ERROR_WINDOW_INVALID);
            }
        } else if (hasStart || hasEnd) {
            throw new ValidationException(ERROR_WINDOW_FORBIDDEN);
        }

        List<DesiredSystemUpdate.FreezePeriodSpec> freezePeriods = parseFreezePeriods(value.get(KEY_FREEZE_PERIODS));

        DesiredSystemUpdate desired = new DesiredSystemUpdate();
        desired.setPolicy(policy);
        desired.setWindowStart(windowStart);
        desired.setWindowEnd(windowEnd);
        desired.setFreezePeriods(freezePeriods);
        return desired;
    }

    private static List<DesiredSystemUpdate.FreezePeriodSpec> parseFreezePeriods(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isArray()) {
            throw new ValidationException(ERROR_FREEZE_INVALID);
        }
        if (node.size() == 0) {
            return null;
        }
        if (node.size() > MAX_FREEZE_PERIODS) {
            throw new ValidationException(ERROR_FREEZE_TOO_MANY);
        }

        List<ParsedFreeze> parsed = new ArrayList<ParsedFreeze>(node.size());
        List<DesiredSystemUpdate.FreezePeriodSpec> specs = new ArrayList<DesiredSystemUpdate.FreezePeriodSpec>(node.size());
        for (JsonNode item : node) {
            if (item == null || !item.isObject()) {
                throw new ValidationException(ERROR_FREEZE_INVALID);
            }
            Iterator<String> keys = item.fieldNames();
            while (keys.hasNext()) {
                if (!ALLOWED_FREEZE_KEYS.contains(keys.next())) {
                    throw new ValidationException(ERROR_FREEZE_INVALID);
                }
            }
            MonthDay startMd = parseMonthDay(item.get(KEY_START));
            MonthDay endMd = parseMonthDay(item.get(KEY_END));
            int startDay = dayOfNonLeapYear(startMd);
            int endDay = dayOfNonLeapYear(endMd);
            boolean wraps = startMd.isAfter(endMd);
            int length = wraps ? (DAYS_IN_YEAR - startDay + 1) + endDay : (endDay - startDay + 1);
            if (length > MAX_FREEZE_DAYS) {
                throw new ValidationException(ERROR_FREEZE_TOO_LONG);
            }
            String startStr = formatMonthDay(startMd);
            String endStr = formatMonthDay(endMd);
            parsed.add(new ParsedFreeze(startDay, endDay, wraps));
            specs.add(new DesiredSystemUpdate.FreezePeriodSpec(startStr, endStr));
        }

        validateFreezeSeparation(parsed);
        return specs;
    }

    private static void validateFreezeSeparation(List<ParsedFreeze> periods) {
        if (periods.size() <= 1) {
            return;
        }
        ParsedFreeze wrapping = null;
        List<ParsedFreeze> normal = new ArrayList<ParsedFreeze>(periods.size());
        for (ParsedFreeze p : periods) {
            if (p.wraps) {
                if (wrapping != null) {
                    // Two year-wrapping periods always overlap over Dec 31 / Jan 1.
                    throw new ValidationException(ERROR_FREEZE_TOO_CLOSE);
                }
                wrapping = p;
            } else {
                normal.add(p);
            }
        }
        Collections.sort(normal, Comparator.comparingInt((ParsedFreeze p) -> p.startDay)
                .thenComparingInt(p -> p.endDay));

        for (int i = 0; i < normal.size() - 1; i++) {
            int gap = normal.get(i + 1).startDay - normal.get(i).endDay - 1;
            if (gap < MIN_FREEZE_SEPARATION_DAYS) {
                throw new ValidationException(ERROR_FREEZE_TOO_CLOSE);
            }
        }

        if (wrapping != null) {
            // normal is guaranteed non-empty here because periods.size() > 1 and only one wraps.
            ParsedFreeze first = normal.get(0);
            ParsedFreeze last = normal.get(normal.size() - 1);
            int afterWrapGap = first.startDay - wrapping.endDay - 1;
            int beforeWrapGap = wrapping.startDay - last.endDay - 1;
            if (afterWrapGap < MIN_FREEZE_SEPARATION_DAYS || beforeWrapGap < MIN_FREEZE_SEPARATION_DAYS) {
                throw new ValidationException(ERROR_FREEZE_TOO_CLOSE);
            }
        } else {
            ParsedFreeze first = normal.get(0);
            ParsedFreeze last = normal.get(normal.size() - 1);
            int wrapGap = (DAYS_IN_YEAR - last.endDay) + (first.startDay - 1);
            if (wrapGap < MIN_FREEZE_SEPARATION_DAYS) {
                throw new ValidationException(ERROR_FREEZE_TOO_CLOSE);
            }
        }
    }

    private static MonthDay parseMonthDay(JsonNode node) {
        if (node == null || !node.isTextual()) {
            throw new ValidationException(ERROR_FREEZE_INVALID);
        }
        String raw = node.asText();
        if (!MONTH_DAY_PATTERN.matcher(raw).matches()) {
            throw new ValidationException(ERROR_FREEZE_INVALID);
        }
        try {
            return MonthDay.parse("--" + raw);
        } catch (DateTimeParseException e) {
            throw new ValidationException(ERROR_FREEZE_INVALID);
        }
    }

    private static int dayOfNonLeapYear(MonthDay md) {
        // Matches AOSP FreezePeriod: MonthDay.atYear(2001) maps 02-29 onto day 59 (02-28).
        return md.atYear(DUMMY_NON_LEAP_YEAR).getDayOfYear();
    }

    private static String formatMonthDay(MonthDay md) {
        return String.format(Locale.ROOT, "%02d-%02d", md.getMonthValue(), md.getDayOfMonth());
    }

    private static int requireStrictInt(JsonNode node, String errorKey) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new ValidationException(errorKey);
        }
        return node.intValue();
    }

    private static ObjectNode toJson(DesiredSystemUpdate desired) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put(KEY_POLICY, desired.getPolicy());
        if (desired.getWindowStart() != null && desired.getWindowEnd() != null) {
            out.put(KEY_WINDOW_START, desired.getWindowStart());
            out.put(KEY_WINDOW_END, desired.getWindowEnd());
        }
        if (desired.getFreezePeriods() != null && !desired.getFreezePeriods().isEmpty()) {
            ArrayNode arr = out.putArray(KEY_FREEZE_PERIODS);
            for (DesiredSystemUpdate.FreezePeriodSpec fp : desired.getFreezePeriods()) {
                ObjectNode item = arr.addObject();
                item.put(KEY_START, fp.getStart());
                item.put(KEY_END, fp.getEnd());
            }
        }
        return out;
    }

    private static final class ParsedFreeze {
        final int startDay;
        final int endDay;
        final boolean wraps;

        ParsedFreeze(int startDay, int endDay, boolean wraps) {
            this.startDay = startDay;
            this.endDay = endDay;
            this.wraps = wraps;
        }
    }
}
