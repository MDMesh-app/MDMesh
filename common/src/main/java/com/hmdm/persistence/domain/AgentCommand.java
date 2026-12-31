/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * <p>A single queued command for the from-scratch Android agent v1 protocol. {@code type} and
 * {@code payload} are stored verbatim and never interpreted by the server; delivery is gated only
 * by {@code requiresCapability} set-membership against the device's flattened capability tokens.</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgentCommand extends CreatedByRow implements Serializable {

    private static final long serialVersionUID = 1L;

    private Integer id;
    private String deviceNumber;
    private String type;
    private String payload;
    private String requiresCapability;
    private String status;
    private Long createdAt;
    private Long deliveredAt;
    private Long completedAt;
    /** Device-reported result detail (e.g. a command's JSON output). Mapped from SELECT * so the
     *  command-history endpoint exposes it; without this field MyBatis silently drops the column. */
    private String detail;
    /** config.apply: the agent version it was queued for (server-side only, never sent or accepted). */
    @JsonIgnore
    private String agentVersion;
    /** kiosk.enter built from the device's configuration (server-side only; primitive for the NOT NULL column). */
    @Getter @Setter @JsonIgnore private boolean configured;
    /** The device's kiosk generation this command's delivery started (server-side only). */
    @Getter @Setter @JsonIgnore private Long deliveredKioskGeneration;
    /** The rollout that queued this command (server-side only, never sent or accepted). */
    @Getter @Setter @JsonIgnore private Integer rolloutId;
    /** Server-owned pending expiry deadline (epoch ms, fixed at enqueue; server-side only). */
    @Getter @Setter @JsonIgnore private Long pendingExpiresAt;
    /** Explicit provenance for configuration-reconciler installs (server-side only, read-only from SQL; FALSE for
     *  legacy/manual/rollout rows, set ONLY via dedicated config-managed INSERT statements). */
    @Getter @JsonIgnore private boolean configManaged;

    public AgentCommand() {
    }

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public String getDeviceNumber() {
        return deviceNumber;
    }

    public void setDeviceNumber(String deviceNumber) {
        this.deviceNumber = deviceNumber;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getPayload() {
        return payload;
    }

    public void setPayload(String payload) {
        this.payload = payload;
    }

    public String getRequiresCapability() {
        return requiresCapability;
    }

    public void setRequiresCapability(String requiresCapability) {
        this.requiresCapability = requiresCapability;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Long createdAt) {
        this.createdAt = createdAt;
    }

    public Long getDeliveredAt() {
        return deliveredAt;
    }

    public void setDeliveredAt(Long deliveredAt) {
        this.deliveredAt = deliveredAt;
    }

    public Long getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Long completedAt) {
        this.completedAt = completedAt;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    @JsonIgnore
    public String getAgentVersion() {
        return agentVersion;
    }

    @JsonIgnore
    public void setAgentVersion(String agentVersion) {
        this.agentVersion = agentVersion;
    }
}
