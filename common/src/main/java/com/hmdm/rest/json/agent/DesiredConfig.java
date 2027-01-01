/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.Setter;
import java.util.Map;
import java.util.List;

/**
 * Desired-state document carried by the {@code config.apply} command (proto/payloads/config-apply.schema.json).
 * Built by {@link com.hmdm.util.DesiredConfigBuilder}; never hand-assembled elsewhere.
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class DesiredConfig {
    private String revision;
    private Integer configurationId;
    /** Only keys the configuration manages; true = allowed/enabled. */
    private Map<String, Boolean> policies;
    /**
     * Present = ensure kiosk with this payload. Absent (null) = the configuration does not assert kiosk; the agent
     * exits only if the previously applied configuration document had kiosk.
     */
    private DesiredKiosk kiosk;
    private DesiredLocation location;
    /**
     * Present (1.5) = the configuration sets the agent's connectivity mode. Absent (null) = not managed: each device
     * keeps the mode it has, and documents without it keep their revision.
     */
    private DesiredConnectivity connectivity;
    /** Null for a legacy configuration row; empty means release all managed app permission overrides. */
    private List<DesiredAppPermissions> appPermissions;
    /**
     * Present (1.14) = Android OS system update policy and optional freeze periods. Absent (null) = not managed.
     */
    private DesiredSystemUpdate systemUpdate;
    /**
     * Present (1.14) = Organization identity, lock-screen text, and support messages (Device Owner, API 24+).
     * Absent (null) = not managed.
     */
    private DesiredOrganization organization;
    /**
     * Present (1.14) = device system and display settings. Absent (null) = not managed.
     */
    private DesiredSystemSettings system;
    /**
     * Present (1.14) = Screen-lock password complexity (API 31+) and maximum time to lock (API 24+). Absent (null) = not managed.
     */
    private DesiredPasswordPolicy passwordPolicy;
    /**
     * Present (1.14) = Global Private DNS (DNS-over-TLS) mode and optional user lock (API 29+). Absent (null) = not managed.
     */
    private DesiredPrivateDns privateDns;
    /**
     * Present (1.15) = Local-time connectivity schedule window (gated on {@code device.connectivitySchedule}).
     * Absent (null) = unscheduled (always open) with zero revision drift.
     */
    private DesiredCheckInSchedule checkInSchedule;
}
