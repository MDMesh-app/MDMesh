/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Single canonical desired-state configuration sync classifier shared by per-device status
 * ({@code GET /devices/{id}/configStatus}) and fleet summary ({@code GET /configurations/syncSummary}).
 * Pure and free of DAOs so every precedence rule is exhaustively unit-testable.
 */
public final class ConfigSyncState {

    /**
     * Applied revision an agent reports when its configuration is out of date on the device (64 ASCII zeros).
     * Matches {@code DEVICE_RESET_REVISION} in {@code web/src/api/configSync.ts} and {@code AgentResource.REVISION_PATTERN}.
     */
    public static final String DEVICE_RESET_REVISION =
            "0000000000000000000000000000000000000000000000000000000000000000";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ConfigSyncState() {}

    public enum State {
        NO_CONFIGURATION("no_configuration"),
        WIPED("wiped"),
        UNSUPPORTED("unsupported"),
        IN_SYNC("in_sync"),
        IN_SYNC_DEFERRED("in_sync_deferred"),
        APPLYING("applying"),
        APPLY_FAILED("apply_failed"),
        APP_PERMISSIONS_UNSUPPORTED("app_permissions_unsupported"),
        SECTIONS_UNSUPPORTED("sections_unsupported"),
        DEVICE_RESET("device_reset"),
        OUT_OF_SYNC("out_of_sync"),
        NEVER_SEEN("never_seen");

        public final String wire;

        State(String wire) {
            this.wire = wire;
        }

        /** True only when the device is cleanly in sync (or in sync with deferred settings). */
        public boolean isInSync() {
            return this == IN_SYNC || this == IN_SYNC_DEFERRED;
        }
    }

    /**
     * Classify a device's configuration sync state using strict top-to-bottom precedence.
     *
     * @param configurationId                   device's configuration ID (null if unassigned)
     * @param wiped                             true when {@code devices.wipedAt} is set
     * @param supported                         true when agent advertises {@code device.configApply}
     * @param appPermissionsUnsupported         true when device applied all but app permission rules its agent cannot apply
     * @param currentRevision                   desired revision for this device's configuration and capabilities
     * @param appliedRevision                   last applied revision reported by the agent (may be null or {@link #DEVICE_RESET_REVISION})
     * @param lastCommandStatus                 status of the latest {@code config.apply} command (may be null)
     * @param lastCommandDetail                 detail of the latest {@code config.apply} command (may be null)
     * @param lastCommandMatchesCurrentRevision whether the latest {@code config.apply} command targets {@code currentRevision}
     */
    public static State classify(
            Integer configurationId,
            boolean wiped,
            boolean supported,
            boolean appPermissionsUnsupported,
            String currentRevision,
            String appliedRevision,
            String lastCommandStatus,
            String lastCommandDetail,
            boolean lastCommandMatchesCurrentRevision) {
        return classify(
                configurationId,
                wiped,
                supported,
                appPermissionsUnsupported ? Collections.singletonList("appPermissions") : Collections.<String>emptyList(),
                currentRevision,
                appliedRevision,
                lastCommandStatus,
                lastCommandDetail,
                lastCommandMatchesCurrentRevision);
    }

    /**
     * Classify a device's configuration sync state using strict top-to-bottom precedence.
     *
     * @param unsupportedSections non-empty sections withheld because the agent lacks their capability
     */
    public static State classify(
            Integer configurationId,
            boolean wiped,
            boolean supported,
            List<String> unsupportedSections,
            String currentRevision,
            String appliedRevision,
            String lastCommandStatus,
            String lastCommandDetail,
            boolean lastCommandMatchesCurrentRevision) {
        if (configurationId == null) {
            return State.NO_CONFIGURATION;
        }
        if (wiped) {
            return State.WIPED;
        }
        if (!supported) {
            return State.UNSUPPORTED;
        }

        boolean revisionMatches = currentRevision != null && currentRevision.equals(appliedRevision);

        if (("pending".equals(lastCommandStatus) || "delivered".equals(lastCommandStatus)) && !revisionMatches) {
            return State.APPLYING;
        }

        if (lastCommandMatchesCurrentRevision
                && ("failed".equals(lastCommandStatus)
                        || "unsupported".equals(lastCommandStatus)
                        || ("done".equals(lastCommandStatus) && hasFailedOutcome(lastCommandDetail)))) {
            return State.APPLY_FAILED;
        }

        if (revisionMatches && lastCommandMatchesCurrentRevision && hasDeferredOutcome(lastCommandDetail)) {
            return State.IN_SYNC_DEFERRED;
        }

        if (revisionMatches) {
            return State.IN_SYNC;
        }

        if (unsupportedSections != null && !unsupportedSections.isEmpty()) {
            if (unsupportedSections.size() == 1 && "appPermissions".equals(unsupportedSections.get(0))) {
                return State.APP_PERMISSIONS_UNSUPPORTED;
            }
            return State.SECTIONS_UNSUPPORTED;
        }

        if (DEVICE_RESET_REVISION.equals(appliedRevision)) {
            return State.DEVICE_RESET;
        }

        if (appliedRevision != null || "expired".equals(lastCommandStatus)) {
            return State.OUT_OF_SYNC;
        }

        return State.NEVER_SEEN;
    }

    /**
     * Checks whether the latest {@code config.apply} command targets {@code currentRevision}, using the command's
     * payload {@code revision} field first, then the result detail's {@code revision} field. Returns {@code true}
     * when neither carries a revision field (for legacy or minimal fixtures), and {@code false} when
     * {@code currentRevision} is null.
     */
    public static boolean matchesCurrentRevision(
            String currentRevision,
            String lastCommandPayload,
            String lastCommandDetail) {
        if (currentRevision == null) {
            return false;
        }
        String payloadRev = extractRevision(lastCommandPayload);
        if (payloadRev != null) {
            return currentRevision.equals(payloadRev);
        }
        String detailRev = extractRevision(lastCommandDetail);
        if (detailRev != null) {
            return currentRevision.equals(detailRev);
        }
        return true;
    }

    /** True when {@code detail} is a {@code config.apply} result JSON with at least one {@code failed*} outcome. */
    public static boolean hasFailedOutcome(String detail) {
        return hasOutcomeWithPrefix(detail, "failed");
    }

    /** True when {@code detail} is a {@code config.apply} result JSON with at least one {@code deferred*} outcome. */
    public static boolean hasDeferredOutcome(String detail) {
        return hasOutcomeWithPrefix(detail, "deferred");
    }

    private static boolean hasOutcomeWithPrefix(String detail, String prefix) {
        if (detail == null || detail.isEmpty()) {
            return false;
        }
        try {
            JsonNode root = MAPPER.readTree(detail);
            if (root == null || !root.isObject()) {
                return false;
            }
            JsonNode outcomes = root.get("outcomes");
            if (outcomes == null || !outcomes.isObject()) {
                return false;
            }
            Iterator<Map.Entry<String, JsonNode>> it = outcomes.fields();
            while (it.hasNext()) {
                JsonNode val = it.next().getValue();
                if (val != null && val.isTextual() && val.asText().startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static String extractRevision(String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root == null || !root.isObject()) {
                return null;
            }
            JsonNode rev = root.get("revision");
            if (rev == null || !rev.isTextual()) {
                return null;
            }
            String text = rev.asText();
            return text.isEmpty() ? null : text;
        } catch (Exception e) {
            return null;
        }
    }
}
