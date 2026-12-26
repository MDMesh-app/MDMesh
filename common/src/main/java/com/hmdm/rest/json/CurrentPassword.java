/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.json;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

/**
 * The body of a request that only needs the caller's current password, such as deleting an account:
 * {@code {"oldPassword": "<raw password>", "authVersion": 2}} (or legacy {@code {"oldPassword": "<MD5 in hex>"}}).
 */
@ApiModel(description = "The caller's current password")
@JsonIgnoreProperties(ignoreUnknown = true)
public class CurrentPassword {

    @ApiModelProperty("The caller's current password (raw when authVersion is 2; MD5 hex for legacy v1)")
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String oldPassword;

    @ApiModelProperty("Wire auth version: 2 for raw TLS-protected password; omitted or 1 for legacy MD5 hex")
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private Integer authVersion;

    public String getOldPassword() {
        return oldPassword;
    }

    public void setOldPassword(String oldPassword) {
        this.oldPassword = oldPassword;
    }

    public Integer getAuthVersion() {
        return authVersion;
    }

    public void setAuthVersion(Integer authVersion) {
        this.authVersion = authVersion;
    }

    /** Never the password. */
    @Override
    public String toString() {
        return "CurrentPassword{}";
    }
}
