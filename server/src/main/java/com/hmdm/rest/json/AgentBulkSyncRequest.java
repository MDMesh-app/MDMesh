/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.json;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.io.Serializable;
import java.util.List;

/** Request body for POST /private/agent/v1/bulk/sync: wake a list of devices or a configuration's devices. */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgentBulkSyncRequest implements Serializable {
    private static final long serialVersionUID = 1L;

    private List<Integer> deviceIds;
    private Integer configurationId;
    private String mode;

    public List<Integer> getDeviceIds() {
        return deviceIds;
    }

    public void setDeviceIds(List<Integer> deviceIds) {
        this.deviceIds = deviceIds;
    }

    public Integer getConfigurationId() {
        return configurationId;
    }

    public void setConfigurationId(Integer configurationId) {
        this.configurationId = configurationId;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }
}
