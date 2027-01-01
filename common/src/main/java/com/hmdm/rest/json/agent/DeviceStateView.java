/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.hmdm.persistence.domain.DeviceState;
import lombok.Getter;
import lombok.Setter;

/**
 * Latest agent-reported device state as the console reads it: every persisted {@link DeviceState} field
 * exposed as explicit flat properties (never {@code @JsonUnwrapped}), plus live per-request reachability
 * ({@link #wsConnected}, computed from {@code AgentWakeHub} and never persisted).
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DeviceStateView {
    private String deviceNumber;
    private Integer battery;
    private Boolean charging;
    private Boolean locked;
    private Boolean kioskActive;
    private String androidRelease;
    private Long lastBootAt;
    private Long updatedAt;
    private String agentVersion;
    private String powerMode;
    private String telemetry;
    private Long telemetryAt;
    private String[] reportedImeis;
    private String appliedConfigRevision;
    private Long appliedConfigAt;
    private Long kioskGeneration;
    private Long kioskReturnGeneration;
    private String configAgentVersion;
    private String appsRevision;
    /** Server-clock epoch ms when the current or next scheduled quiet window starts. */
    private Long quietFrom;
    /** Server-clock epoch ms when the current or next scheduled quiet window ends. */
    private Long quietUntil;
    /** Whether the device holds an open wake WebSocket right now. */
    private boolean wsConnected;

    /**
     * Build a view from a persisted {@link DeviceState} snapshot and live wake-channel status.
     * Returns {@code null} when {@code state} is {@code null} to preserve the never-checked-in contract.
     */
    public static DeviceStateView from(DeviceState state, boolean wsConnected) {
        if (state == null) {
            return null;
        }
        DeviceStateView v = new DeviceStateView();
        v.setDeviceNumber(state.getDeviceNumber());
        v.setBattery(state.getBattery());
        v.setCharging(state.getCharging());
        v.setLocked(state.getLocked());
        v.setKioskActive(state.getKioskActive());
        v.setAndroidRelease(state.getAndroidRelease());
        v.setLastBootAt(state.getLastBootAt());
        v.setUpdatedAt(state.getUpdatedAt());
        v.setAgentVersion(state.getAgentVersion());
        v.setPowerMode(state.getPowerMode());
        v.setTelemetry(state.getTelemetry());
        v.setTelemetryAt(state.getTelemetryAt());
        v.setReportedImeis(state.getReportedImeis());
        v.setAppliedConfigRevision(state.getAppliedConfigRevision());
        v.setAppliedConfigAt(state.getAppliedConfigAt());
        v.setKioskGeneration(state.getKioskGeneration());
        v.setKioskReturnGeneration(state.getKioskReturnGeneration());
        v.setConfigAgentVersion(state.getConfigAgentVersion());
        v.setAppsRevision(state.getAppsRevision());
        v.setQuietFrom(state.getQuietFrom());
        v.setQuietUntil(state.getQuietUntil());
        v.setWsConnected(wsConnected);
        return v;
    }
}
