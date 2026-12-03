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
 * <p>An enrollment token for the from-scratch Android agent v1 protocol. Minted by an authenticated
 * admin and carried into the device through the QR provisioning bundle. It enrolls up to
 * {@link #getMaxUses()} devices (one by default) before it expires; {@link #isUsed()} turns true once
 * the last of them has enrolled, and it stops early when an admin stops all codes ({@link #getRevokedAt()}).</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgentEnrollmentToken implements Serializable {

    private static final long serialVersionUID = 1L;

    private Integer id;
    /** The token's value in a mint response; stored as its SHA-256 hash (AgentEnrollmentTokenDAO). */
    private String token;
    private int customerId;
    private boolean used;
    private Long createdAt;
    private Long expiresAt;
    /** Configuration the enrolled device is bound to; NULL = the customer's settings default. */
    private Integer configurationId;
    /** How many devices the token may enroll; NULL in a mint request means 1 (single use). */
    private Integer maxUses;
    /** How many devices have enrolled with it so far. */
    private int useCount;
    /** When the token was stopped (revoke-all), or NULL. A stopped token enrolls nothing more. */
    private Long revokedAt;
    /** Mint request only: how long the token is valid, in hours (EnrollmentTokenLimits). Not stored. */
    private Integer validHours;

    // Who created the row (Actor), set only by recordActor where the DAO inserts it. No setters: MyBatis maps SELECT *
    // onto these fields by reflection, and a setter would let a request body or caller claim who created it.
    @Getter @JsonIgnore private String origin;
    @Getter @JsonIgnore private Integer createdBy;
    @Getter @JsonIgnore private String createdByLogin;
    @Getter @JsonIgnore private String createdAs;

    public AgentEnrollmentToken() {
    }

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public int getCustomerId() {
        return customerId;
    }

    public void setCustomerId(int customerId) {
        this.customerId = customerId;
    }

    public boolean isUsed() {
        return used;
    }

    public void setUsed(boolean used) {
        this.used = used;
    }

    public Long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Long createdAt) {
        this.createdAt = createdAt;
    }

    public Integer getConfigurationId() {
        return configurationId;
    }

    public void setConfigurationId(Integer configurationId) {
        this.configurationId = configurationId;
    }

    public Long getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Long expiresAt) {
        this.expiresAt = expiresAt;
    }

    public Integer getMaxUses() {
        return maxUses;
    }

    public void setMaxUses(Integer maxUses) {
        this.maxUses = maxUses;
    }

    public int getUseCount() {
        return useCount;
    }

    public void setUseCount(int useCount) {
        this.useCount = useCount;
    }

    public Long getRevokedAt() {
        return revokedAt;
    }

    public void setRevokedAt(Long revokedAt) {
        this.revokedAt = revokedAt;
    }

    public Integer getValidHours() {
        return validHours;
    }

    public void setValidHours(Integer validHours) {
        this.validHours = validHours;
    }

    /** Overwrites who created this row with {@code a}. */
    public void recordActor(Actor a) {
        this.origin = a.getOrigin();
        this.createdBy = a.getUserId();
        this.createdByLogin = a.getLogin();
        this.createdAs = a.getAs();
    }
}
