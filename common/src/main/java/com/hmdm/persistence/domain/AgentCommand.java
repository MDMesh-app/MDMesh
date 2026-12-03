/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.hmdm.security.Actor;
import lombok.Getter;

import java.io.Serializable;

/**
 * <p>A single queued command for the from-scratch Android agent v1 protocol. {@code type} and
 * {@code payload} are stored verbatim and never interpreted by the server; delivery is gated only
 * by {@code requiresCapability} set-membership against the device's flattened capability tokens.</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgentCommand implements Serializable {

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

    // Who created the row (Actor), set only by recordActor where the DAO inserts it. No setters: MyBatis maps SELECT *
    // onto these fields by reflection, and a setter would let a request body or caller claim who created it.
    @Getter @JsonIgnore private String origin;
    @Getter @JsonIgnore private Integer createdBy;
    @Getter @JsonIgnore private String createdByLogin;
    @Getter @JsonIgnore private String createdAs;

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

    /** Overwrites who created this row with {@code a}. */
    public void recordActor(Actor a) {
        this.origin = a.getOrigin();
        this.createdBy = a.getUserId();
        this.createdByLogin = a.getLogin();
        this.createdAs = a.getAs();
    }
}
