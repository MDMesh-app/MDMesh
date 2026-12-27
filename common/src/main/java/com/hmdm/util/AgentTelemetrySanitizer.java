/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Pure, stateless sanitizer for untrusted device telemetry and state fields ingested by
 * {@code /rest/public/agent/v1/checkin}.
 *
 * <p>Per ADR-0009, invalid sensor readings or skewed clocks are sanitized or dropped rather than
 * failing the check-in with HTTP 400 so a device with a faulty sensor still receives management
 * commands.</p>
 */
public final class AgentTelemetrySanitizer {

    /** Maximum allowed forward clock skew on device-reported timestamps (5 minutes). */
    public static final long MAX_FUTURE_SKEW_MS = 5L * 60L * 1000L;

    /** Maximum plausible GPS horizontal accuracy in meters (1,000 km). */
    public static final double MAX_ACCURACY_M = 1_000_000.0;

    /** Maximum stored telemetry JSON payload size in characters (256 KiB). */
    public static final int MAX_TELEMETRY_CHARS = 256 * 1024;

    /** Location provider names as Android reports them ("gps", "network", "fused", ...). */
    public static final Pattern PROVIDER_NAME = Pattern.compile("[A-Za-z0-9_.-]{1,32}");

    private AgentTelemetrySanitizer() {
    }

    /** A validated, clamped GPS fix ready for {@code device_location} and stored telemetry. */
    public static final class SanitizedLocation {
        private final double lat;
        private final double lon;
        private final Float accuracyM;
        private final String provider;
        private final long capturedAt;
        private final boolean capturedAtClamped;

        public SanitizedLocation(double lat, double lon, Float accuracyM, String provider, long capturedAt) {
            this(lat, lon, accuracyM, provider, capturedAt, false);
        }

        public SanitizedLocation(double lat, double lon, Float accuracyM, String provider,
                                 long capturedAt, boolean capturedAtClamped) {
            this.lat = lat;
            this.lon = lon;
            this.accuracyM = accuracyM;
            this.provider = provider;
            this.capturedAt = capturedAt;
            this.capturedAtClamped = capturedAtClamped;
        }

        public double getLat() {
            return lat;
        }

        public double getLon() {
            return lon;
        }

        public Float getAccuracyM() {
            return accuracyM;
        }

        public String getProvider() {
            return provider;
        }

        public long getCapturedAt() {
            return capturedAt;
        }

        /** True when {@code capturedAt} was missing, non-positive, or beyond {@link #MAX_FUTURE_SKEW_MS} and fell back to {@code now}. */
        public boolean isCapturedAtClamped() {
            return capturedAtClamped;
        }
    }

    /** Result of sanitizing one check-in's telemetry JSON tree. */
    public static final class SanitizedTelemetry {
        private final String telemetryJson;
        private final boolean oversized;
        private final int rawLength;
        private final Optional<SanitizedLocation> location;

        public SanitizedTelemetry(String telemetryJson, boolean oversized, int rawLength,
                                  Optional<SanitizedLocation> location) {
            this.telemetryJson = telemetryJson;
            this.oversized = oversized;
            this.rawLength = rawLength;
            this.location = location;
        }

        public String getTelemetryJson() {
            return telemetryJson;
        }

        public boolean isOversized() {
            return oversized;
        }

        public int getRawLength() {
            return rawLength;
        }

        public Optional<SanitizedLocation> getLocation() {
            return location;
        }
    }

    /** Keeps battery percentage in {@code [0, 100]}, clamping any out-of-range value to {@code null}. */
    public static Integer sanitizeBattery(Integer battery) {
        if (battery == null || battery < 0 || battery > 100) {
            return null;
        }
        return battery;
    }

    /**
     * Validates a device-reported epoch-millisecond timestamp. Accepts any positive epoch up to
     * {@code now + MAX_FUTURE_SKEW_MS} (preserving offline/cold-boot positive epochs). Values that
     * are {@code null}, {@code <= 0}, or further than 5 minutes in the future return {@code now}
     * when {@code fallbackToNow} is true, else {@code null}.
     */
    public static Long sanitizeTimestamp(Long ts, long now, boolean fallbackToNow) {
        long maxAllowed = now > Long.MAX_VALUE - MAX_FUTURE_SKEW_MS
                ? Long.MAX_VALUE
                : now + MAX_FUTURE_SKEW_MS;
        if (ts != null && ts > 0L && ts <= maxAllowed) {
            return ts;
        }
        return fallbackToNow ? now : null;
    }

    /**
     * Recursively copies a Jackson {@link JsonNode} tree, stripping {@code '\0'} (U+0000) from
     * every {@link TextNode} value and {@link ObjectNode} field name before serialization.
     * Preserves all valid JSON escaping (e.g. a literal 6-character {@code "\u0000"} text value
     * contains no U+0000 character and is kept intact).
     */
    public static JsonNode stripNul(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isTextual()) {
            String text = node.textValue();
            if (text != null && text.indexOf('\0') >= 0) {
                return TextNode.valueOf(text.replace("\0", ""));
            }
            return node;
        }
        if (node.isObject()) {
            ObjectNode out = JsonNodeFactory.instance.objectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String key = entry.getKey();
                String cleanKey = key.indexOf('\0') >= 0 ? key.replace("\0", "") : key;
                out.set(cleanKey, stripNul(entry.getValue()));
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = JsonNodeFactory.instance.arrayNode(node.size());
            for (JsonNode child : node) {
                out.add(stripNul(child));
            }
            return out;
        }
        return node;
    }

    /**
     * Validates a {@code dynamic.location} JSON object. Non-numeric, non-finite, or out-of-range
     * {@code lat}/{@code lon} drops the whole fix; invalid {@code accuracyM} or {@code provider}
     * is dropped to {@code null}; missing, non-integral, {@code <= 0}, or future ({@code > now + 5m})
     * {@code capturedAt} is clamped to {@code now}.
     */
    public static Optional<SanitizedLocation> sanitizeLocation(JsonNode loc, long now) {
        if (loc == null || !loc.isObject()) {
            return Optional.empty();
        }
        JsonNode latNode = loc.get("lat");
        JsonNode lonNode = loc.get("lon");
        if (latNode == null || !latNode.isNumber() || lonNode == null || !lonNode.isNumber()) {
            return Optional.empty();
        }
        double lat = latNode.doubleValue();
        double lon = lonNode.doubleValue();
        if (!Double.isFinite(lat) || lat < -90.0 || lat > 90.0
                || !Double.isFinite(lon) || lon < -180.0 || lon > 180.0) {
            return Optional.empty();
        }

        Float accuracyM = null;
        JsonNode accNode = loc.get("accuracyM");
        if (accNode != null && accNode.isNumber()) {
            double a = accNode.doubleValue();
            if (Double.isFinite(a) && a >= 0.0 && a <= MAX_ACCURACY_M) {
                accuracyM = (float) a;
            }
        }

        Long rawCapturedAt = null;
        JsonNode capNode = loc.get("capturedAt");
        if (capNode != null && capNode.isIntegralNumber() && capNode.canConvertToLong()) {
            rawCapturedAt = capNode.longValue();
        }
        Long validCapturedAt = sanitizeTimestamp(rawCapturedAt, now, false);
        boolean capturedAtClamped = validCapturedAt == null;
        long capturedAt = capturedAtClamped ? now : validCapturedAt;

        String provider = null;
        JsonNode provNode = loc.get("provider");
        if (provNode != null && provNode.isTextual()) {
            String p = provNode.textValue();
            if (p != null && PROVIDER_NAME.matcher(p).matches()) {
                provider = p;
            }
        }

        return Optional.of(new SanitizedLocation(lat, lon, accuracyM, provider, capturedAt, capturedAtClamped));
    }

    /**
     * Sanitizes the full telemetry tree once per check-in: strips U+0000 in the Jackson tree before
     * serialization, validates {@code dynamic.location} (removing it from the stored telemetry if
     * invalid, or writing back sanitized {@code accuracyM}/{@code provider}/{@code capturedAt}),
     * serializes to JSON, and enforces {@link #MAX_TELEMETRY_CHARS}.
     */
    public static SanitizedTelemetry sanitizeTelemetry(JsonNode telemetry, long now) {
        if (telemetry == null) {
            return new SanitizedTelemetry(null, false, 0, Optional.empty());
        }
        return sanitizeNormalizedTelemetry(stripNul(telemetry), now);
    }

    /**
     * Sanitizes a telemetry tree whose keys and text values have already been passed through
     * {@link #stripNul(JsonNode)} (for callers that must enforce policy or write server-owned
     * fields on the normalized key set before final validation and serialization).
     */
    public static SanitizedTelemetry sanitizeNormalizedTelemetry(JsonNode clean, long now) {
        if (clean == null) {
            return new SanitizedTelemetry(null, false, 0, Optional.empty());
        }

        Optional<SanitizedLocation> location = Optional.empty();

        if (clean.isObject()) {
            JsonNode dyn = clean.get("dynamic");
            if (dyn != null && dyn.isObject() && dyn.has("location")) {
                JsonNode locNode = dyn.get("location");
                location = sanitizeLocation(locNode, now);
                if (!location.isPresent()) {
                    ((ObjectNode) dyn).remove("location");
                } else {
                    ObjectNode locObj = (ObjectNode) locNode;
                    SanitizedLocation sl = location.get();
                    locObj.put("lat", sl.getLat());
                    locObj.put("lon", sl.getLon());
                    locObj.put("capturedAt", sl.getCapturedAt());
                    if (sl.getAccuracyM() != null) {
                        locObj.put("accuracyM", sl.getAccuracyM());
                    } else {
                        locObj.remove("accuracyM");
                    }
                    if (sl.getProvider() != null) {
                        locObj.put("provider", sl.getProvider());
                    } else {
                        locObj.remove("provider");
                    }
                }
            }
        }

        String json = clean.toString();
        if (json.length() > MAX_TELEMETRY_CHARS) {
            return new SanitizedTelemetry(null, true, json.length(), location);
        }
        return new SanitizedTelemetry(json, false, json.length(), location);
    }
}
