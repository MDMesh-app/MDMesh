/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;

import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Single write-boundary validator and normalizer for {@code configurations.policies}.
 *
 * <p>Stateless and pure so every policy key is validated in one place before persistence and future
 * structured policy sections attach package-private validators without bloating this dispatcher.</p>
 */
public final class CorePolicies {

    /** Maximum serialized UTF-8 size of {@code configurations.policies} (32 KiB). */
    public static final int MAX_BYTES = 32 * 1024;

    public static final String ERROR_TOO_LARGE = "error.policies.tooLarge";
    public static final String ERROR_LEGACY_KEY = "error.policies.legacyKey";
    public static final String ERROR_UNKNOWN_KEY = "error.policies.unknownKey";
    public static final String ERROR_INVALID_VALUE = "error.policies.invalidValue";

    /**
     * Policy keys owned by dedicated legacy columns on {@code configurations}. Sending them inside
     * {@code policies} is always refused so there is never a second source of truth.
     */
    public static final Set<String> LEGACY_COLUMN_KEYS = Collections.unmodifiableSet(new LinkedHashSet<String>(
            Arrays.asList(
                    "wifi", "wifiRadio", "locationServices", "bluetooth", "camera",
                    "modifyAccounts", "usbStorage", "screenshots", "factoryReset", "safeBoot")));

    /**
     * Registered core boolean policy keys stored inside {@code configurations.policies}. Keys are added here
     * only when their end-to-end enforcement ships so operators cannot persist unimplemented keys.
     */
    public static final Set<String> BOOLEAN_KEYS = Collections.unmodifiableSet(new LinkedHashSet<String>(
            Arrays.asList(
                    "mobileNetworks", "dataRoaming", "airplaneMode", "tethering",
                    "outgoingCalls", "sms", "networkReset", "bluetoothSharing",
                    "usbDebugging",
                    "installUnknownSources", "uninstallApps", "usbDataSignaling", "keyguard",
                    "dateTime")));

    /** Structured policy key for Android OS system updates ({@link UpdatePolicies}). */
    public static final String KEY_SYSTEM_UPDATE = "systemUpdate";
    /** Structured policy key for organization identity, lock-screen text, and support messages ({@link OrganizationPolicies}). */
    public static final String KEY_ORGANIZATION = "organization";
    /** Structured policy key for custom kiosk launcher header title ({@link OrganizationPolicies}). */
    public static final String KEY_KIOSK_TITLE = "kioskTitle";
    /** Structured policy key for screen-lock password complexity and lock timeout ({@link PasswordPolicies}). */
    public static final String KEY_PASSWORD_POLICY = "passwordPolicy";
    /** Structured policy key for global Private DNS ({@link PrivateDnsPolicies}). */
    public static final String KEY_PRIVATE_DNS = "privateDns";
    /**
     * Structured policy key for connectivity schedule ({@link ConnectivitySchedulePolicies}).
     *
     * <p>PR 1 contract scaffold: intentionally NOT registered in {@link #STRUCTURED_VALIDATORS} yet so
     * console/API writes remain refused ({@link #ERROR_UNKNOWN_KEY}) until PR 3/4 ships write &amp; UI support.</p>
     */
    public static final String KEY_CHECK_IN_SCHEDULE = "checkInSchedule";

    /** Structured policy key for device system and display settings ({@link SystemPolicies}). */
    public static final String KEY_SYSTEM = "system";

    @FunctionalInterface
    interface StructuredValidator {
        JsonNode validate(JsonNode value, Configuration configuration);
    }

    static final Map<String, StructuredValidator> STRUCTURED_VALIDATORS;
    static {
        Map<String, StructuredValidator> validators = new LinkedHashMap<String, StructuredValidator>();
        validators.put(KEY_SYSTEM_UPDATE, UpdatePolicies::validateSystemUpdate);
        validators.put(KEY_ORGANIZATION, OrganizationPolicies::validateOrganization);
        validators.put(KEY_KIOSK_TITLE, OrganizationPolicies::validateKioskTitle);
        validators.put(KEY_SYSTEM, SystemPolicies::validateSystem);
        validators.put(KEY_PASSWORD_POLICY, PasswordPolicies::validatePasswordPolicy);
        validators.put(KEY_PRIVATE_DNS, PrivateDnsPolicies::validatePrivateDns);
        // PR 1 scaffold: KEY_CHECK_IN_SCHEDULE stays unregistered here until PR 3/4 enables schedule writes.
        STRUCTURED_VALIDATORS = Collections.unmodifiableMap(validators);
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private CorePolicies() {}

    /**
     * Validates and normalizes {@code raw} for {@code configuration}.
     *
     * <p>{@code null} returns {@code null} so an update omitting {@code policies} keeps the stored value
     * ({@code COALESCE}) and an insert stores {@code '{}'::jsonb}.</p>
     */
    public static ObjectNode validateAndNormalize(ObjectNode raw, Configuration configuration) {
        return validateAndNormalize(raw, configuration, BOOLEAN_KEYS, STRUCTURED_VALIDATORS);
    }

    static ObjectNode validateAndNormalize(ObjectNode raw,
                                           Configuration configuration,
                                           Set<String> booleanKeys,
                                           Map<String, StructuredValidator> structuredValidators) {
        if (raw == null) {
            return null;
        }
        checkSize(raw);
        if (containsNul(raw)) {
            throw new ValidationException(ERROR_INVALID_VALUE);
        }
        ObjectNode normalized = MAPPER.createObjectNode();
        Iterator<Map.Entry<String, JsonNode>> fields = raw.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            if (LEGACY_COLUMN_KEYS.contains(key)) {
                throw new ValidationException(ERROR_LEGACY_KEY);
            }
            if (booleanKeys.contains(key)) {
                if (value == null || value.isNull()) {
                    continue;
                }
                if (!value.isBoolean()) {
                    throw new ValidationException(ERROR_INVALID_VALUE);
                }
                normalized.put(key, value.booleanValue());
            } else if (structuredValidators.containsKey(key)) {
                if (value == null || value.isNull()) {
                    continue;
                }
                JsonNode clean = structuredValidators.get(key).validate(value, configuration);
                if (clean != null && !clean.isNull()) {
                    normalized.set(key, clean);
                }
            } else {
                throw new ValidationException(ERROR_UNKNOWN_KEY);
            }
        }
        JsonNode keyguard = normalized.get("keyguard");
        JsonNode passwordPolicy = normalized.get(KEY_PASSWORD_POLICY);
        if (keyguard != null && keyguard.isBoolean() && !keyguard.booleanValue()
                && PasswordPolicies.requiresLockScreen(passwordPolicy)) {
            throw new ValidationException(PasswordPolicies.ERROR_CONFLICT_WITH_KEYGUARD);
        }
        checkSize(normalized);
        return normalized;
    }

    private static void checkSize(ObjectNode node) {
        try {
            if (MAPPER.writeValueAsBytes(node).length > MAX_BYTES) {
                throw new ValidationException(ERROR_TOO_LARGE);
            }
        } catch (JsonProcessingException e) {
            throw new ValidationException(ERROR_INVALID_VALUE);
        }
    }

    private static boolean containsNul(JsonNode node) {
        if (node == null) {
            return false;
        }
        if (node.isTextual()) {
            return node.asText().indexOf('\0') >= 0;
        }
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                if (entry.getKey().indexOf('\0') >= 0 || containsNul(entry.getValue())) {
                    return true;
                }
            }
            return false;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                if (containsNul(item)) {
                    return true;
                }
            }
        }
        return false;
    }
}
