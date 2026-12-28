/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.rest.json.agent.DesiredPrivateDns;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;

/**
 * Validator, normalizer, and desired-config projector for {@code configurations.policies["privateDns"]}.
 *
 * <p>Shares its canonical contract and hostname validation rules with {@code proto/vectors/private-dns.json},
 * the Android agent ({@code PrivateDnsValidator}), and the Web Console ({@code privateDnsPolicy.ts}).</p>
 */
public final class PrivateDnsPolicies {

    public static final String MODE_OPPORTUNISTIC = "opportunistic";
    public static final String MODE_HOSTNAME = "hostname";

    public static final String KEY_MODE = "mode";
    public static final String KEY_HOST = "host";
    public static final String KEY_LOCK = "lock";

    public static final int MAX_HOST_LENGTH = 253;
    public static final int MAX_LABEL_LENGTH = 63;

    public static final String ERROR_INVALID = "error.policies.privateDns.invalid";
    public static final String ERROR_MODE_INVALID = "error.policies.privateDns.mode.invalid";
    public static final String ERROR_HOST_REQUIRED = "error.policies.privateDns.host.required";
    public static final String ERROR_HOST_FORBIDDEN = "error.policies.privateDns.host.forbidden";
    public static final String ERROR_HOST_INVALID = "error.policies.privateDns.host.invalid";
    public static final String ERROR_LOCK_INVALID = "error.policies.privateDns.lock.invalid";

    private static final Set<String> VALID_MODES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(MODE_OPPORTUNISTIC, MODE_HOSTNAME)));

    private static final Set<String> ALLOWED_KEYS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(KEY_MODE, KEY_HOST, KEY_LOCK)));

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PrivateDnsPolicies() {}

    /**
     * Validates and canonicalizes {@code policies.privateDns}.
     *
     * <p>An empty object {@code {}} normalizes to {@code null} so {@link CorePolicies} omits the section cleanly
     * with zero revision drift.</p>
     */
    public static ObjectNode validatePrivateDns(JsonNode value, Configuration configuration) {
        if (value != null && value.isObject() && value.size() == 0) {
            return null;
        }
        DesiredPrivateDns desired = parseAndValidate(value);
        return toJson(desired);
    }

    /**
     * Converts a stored {@code policies.privateDns} JSON node into a {@link DesiredPrivateDns},
     * or returns {@code null} when absent, empty, or invalid.
     */
    public static DesiredPrivateDns toDesired(JsonNode value) {
        if (value == null || value.isNull() || (value.isObject() && value.size() == 0)) {
            return null;
        }
        try {
            return parseAndValidate(value);
        } catch (ValidationException e) {
            return null;
        }
    }

    /**
     * Validates and canonicalizes a Private DNS hostname (ASCII FQDN, lowercased with {@link Locale#ROOT},
     * 1..253 chars, at least 2 labels, each 1..63 chars {@code [a-z0-9-]} without leading/trailing hyphens,
     * TLD containing at least one ASCII letter to reject IPv4 and numeric TLDs).
     *
     * @return canonical lowercase FQDN, or {@code null} when invalid.
     */
    public static String normalizeHostname(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_HOST_LENGTH) {
            return null;
        }
        // Validate strict ASCII before case folding so Unicode code points such as U+212A (Kelvin sign)
        // never fold into ASCII letters.
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean asciiOk = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '.';
            if (!asciiOk) {
                return null;
            }
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.charAt(0) == '.' || lower.charAt(lower.length() - 1) == '.') {
            return null;
        }
        String[] labels = lower.split("\\.", -1);
        if (labels.length < 2) {
            return null;
        }
        for (String label : labels) {
            if (label.isEmpty() || label.length() > MAX_LABEL_LENGTH) {
                return null;
            }
            if (label.charAt(0) == '-' || label.charAt(label.length() - 1) == '-') {
                return null;
            }
            for (int i = 0; i < label.length(); i++) {
                char c = label.charAt(i);
                boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-';
                if (!ok) {
                    return null;
                }
            }
        }
        // Reject IPv4 literals and all-numeric TLDs: TLD must contain at least one ASCII letter.
        String tld = labels[labels.length - 1];
        boolean hasLetter = false;
        for (int i = 0; i < tld.length(); i++) {
            char c = tld.charAt(i);
            if (c >= 'a' && c <= 'z') {
                hasLetter = true;
                break;
            }
        }
        if (!hasLetter) {
            return null;
        }
        return lower;
    }

    static DesiredPrivateDns parseAndValidate(JsonNode value) {
        if (value == null || !value.isObject()) {
            throw new ValidationException(ERROR_INVALID);
        }
        Iterator<String> fieldNames = value.fieldNames();
        while (fieldNames.hasNext()) {
            if (!ALLOWED_KEYS.contains(fieldNames.next())) {
                throw new ValidationException(ERROR_INVALID);
            }
        }

        JsonNode modeNode = value.get(KEY_MODE);
        if (modeNode == null || !modeNode.isTextual() || !VALID_MODES.contains(modeNode.asText())) {
            throw new ValidationException(ERROR_MODE_INVALID);
        }
        String mode = modeNode.asText();

        JsonNode hostNode = value.get(KEY_HOST);
        boolean hasHost = hostNode != null && !hostNode.isNull();
        String canonicalHost = null;
        if (MODE_HOSTNAME.equals(mode)) {
            if (!hasHost) {
                throw new ValidationException(ERROR_HOST_REQUIRED);
            }
            if (!hostNode.isTextual()) {
                throw new ValidationException(ERROR_HOST_INVALID);
            }
            canonicalHost = normalizeHostname(hostNode.asText());
            if (canonicalHost == null) {
                throw new ValidationException(ERROR_HOST_INVALID);
            }
        } else if (hasHost) {
            throw new ValidationException(ERROR_HOST_FORBIDDEN);
        }

        Boolean lock = null;
        JsonNode lockNode = value.get(KEY_LOCK);
        if (lockNode != null && !lockNode.isNull()) {
            if (!lockNode.isBoolean()) {
                throw new ValidationException(ERROR_LOCK_INVALID);
            }
            if (lockNode.booleanValue()) {
                lock = Boolean.TRUE;
            }
        }

        DesiredPrivateDns desired = new DesiredPrivateDns();
        desired.setMode(mode);
        desired.setHost(canonicalHost);
        desired.setLock(lock);
        return desired;
    }

    private static ObjectNode toJson(DesiredPrivateDns desired) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put(KEY_MODE, desired.getMode());
        if (desired.getHost() != null) {
            out.put(KEY_HOST, desired.getHost());
        }
        if (Boolean.TRUE.equals(desired.getLock())) {
            out.put(KEY_LOCK, true);
        }
        return out;
    }
}
