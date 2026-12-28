/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.rest.json.agent.DesiredPasswordPolicy;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/**
 * Validator, normalizer, and desired-config projector for {@code configurations.policies["passwordPolicy"]}.
 *
 * <p>Enforces screen-lock password complexity tiers (API 31+) and maximum time-to-lock bounds (API 24+) at the
 * DAO write boundary. Empty objects (or {@code maxTimeToLockSec == 0} with no complexity) normalize to {@code null}
 * so unmanaged configurations keep zero revision drift.</p>
 */
public final class PasswordPolicies {

    public static final String COMPLEXITY_NONE = "none";
    public static final String COMPLEXITY_LOW = "low";
    public static final String COMPLEXITY_MEDIUM = "medium";
    public static final String COMPLEXITY_HIGH = "high";

    public static final String KEY_COMPLEXITY = "complexity";
    public static final String KEY_MAX_TIME_TO_LOCK_SEC = "maxTimeToLockSec";

    public static final int MIN_MAX_TIME_TO_LOCK_SEC = 15;
    public static final int MAX_MAX_TIME_TO_LOCK_SEC = 86400;

    public static final String ERROR_INVALID = "error.policies.passwordPolicy.invalid";
    public static final String ERROR_COMPLEXITY_INVALID = "error.policies.passwordPolicy.complexity.invalid";
    public static final String ERROR_MAX_TIME_TO_LOCK_INVALID = "error.policies.passwordPolicy.maxTimeToLockSec.invalid";
    public static final String ERROR_CONFLICT_WITH_KEYGUARD = "error.policies.passwordPolicy.conflictWithKeyguard";

    private static final Set<String> VALID_COMPLEXITIES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(COMPLEXITY_NONE, COMPLEXITY_LOW, COMPLEXITY_MEDIUM, COMPLEXITY_HIGH)));

    private static final Set<String> NON_EMPTY_COMPLEXITIES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(COMPLEXITY_LOW, COMPLEXITY_MEDIUM, COMPLEXITY_HIGH)));

    private static final Set<String> ALLOWED_KEYS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(KEY_COMPLEXITY, KEY_MAX_TIME_TO_LOCK_SEC)));

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PasswordPolicies() {}

    /**
     * Validates and canonicalizes {@code policies.passwordPolicy}.
     *
     * <p>Returns {@code null} when neither {@code complexity} nor a non-zero {@code maxTimeToLockSec} is set so
     * {@link CorePolicies} omits the section cleanly.</p>
     */
    public static ObjectNode validatePasswordPolicy(JsonNode value, Configuration configuration) {
        DesiredPasswordPolicy desired = parseAndValidate(value);
        if (desired == null) {
            return null;
        }
        return toJson(desired);
    }

    /**
     * Converts a stored {@code policies.passwordPolicy} JSON node into a {@link DesiredPasswordPolicy},
     * or returns {@code null} when absent, empty, or invalid.
     */
    public static DesiredPasswordPolicy toDesired(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return parseAndValidate(value);
        } catch (ValidationException e) {
            return null;
        }
    }

    /**
     * True when the normalized {@code passwordPolicy} node requires a screen lock ({@code complexity} in
     * {@code low}, {@code medium}, or {@code high}), which conflicts with {@code policies.keyguard == false}.
     */
    public static boolean requiresLockScreen(JsonNode normalizedPasswordPolicy) {
        if (normalizedPasswordPolicy == null || !normalizedPasswordPolicy.isObject()) {
            return false;
        }
        JsonNode complexity = normalizedPasswordPolicy.get(KEY_COMPLEXITY);
        return complexity != null && complexity.isTextual() && NON_EMPTY_COMPLEXITIES.contains(complexity.asText());
    }

    private static DesiredPasswordPolicy parseAndValidate(JsonNode value) {
        if (value == null || !value.isObject()) {
            throw new ValidationException(ERROR_INVALID);
        }
        Iterator<String> fieldNames = value.fieldNames();
        while (fieldNames.hasNext()) {
            if (!ALLOWED_KEYS.contains(fieldNames.next())) {
                throw new ValidationException(ERROR_INVALID);
            }
        }

        String complexity = null;
        JsonNode complexityNode = value.get(KEY_COMPLEXITY);
        if (complexityNode != null && !complexityNode.isNull()) {
            if (!complexityNode.isTextual() || !VALID_COMPLEXITIES.contains(complexityNode.asText())) {
                throw new ValidationException(ERROR_COMPLEXITY_INVALID);
            }
            complexity = complexityNode.asText();
        }

        Integer maxTimeToLockSec = null;
        JsonNode timeoutNode = value.get(KEY_MAX_TIME_TO_LOCK_SEC);
        if (timeoutNode != null && !timeoutNode.isNull()) {
            if (!timeoutNode.isIntegralNumber() || !timeoutNode.canConvertToInt()) {
                throw new ValidationException(ERROR_MAX_TIME_TO_LOCK_INVALID);
            }
            int seconds = timeoutNode.intValue();
            if (seconds == 0) {
                maxTimeToLockSec = null;
            } else if (seconds < MIN_MAX_TIME_TO_LOCK_SEC || seconds > MAX_MAX_TIME_TO_LOCK_SEC) {
                throw new ValidationException(ERROR_MAX_TIME_TO_LOCK_INVALID);
            } else {
                maxTimeToLockSec = seconds;
            }
        }

        if (complexity == null && maxTimeToLockSec == null) {
            return null;
        }

        DesiredPasswordPolicy desired = new DesiredPasswordPolicy();
        desired.setComplexity(complexity);
        desired.setMaxTimeToLockSec(maxTimeToLockSec);
        return desired;
    }

    private static ObjectNode toJson(DesiredPasswordPolicy desired) {
        ObjectNode out = MAPPER.createObjectNode();
        if (desired.getComplexity() != null) {
            out.put(KEY_COMPLEXITY, desired.getComplexity());
        }
        if (desired.getMaxTimeToLockSec() != null) {
            out.put(KEY_MAX_TIME_TO_LOCK_SEC, desired.getMaxTimeToLockSec());
        }
        return out;
    }
}
