/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.rest.json;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Explicitly distinguishes an empty-tenant deletion from platform-authorized tenant termination. */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ServiceCustomerDeleteRequest {
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) private String oldPassword;
    private boolean terminateDevices;
    public String getOldPassword() { return oldPassword; }
    public void setOldPassword(String value) { oldPassword = value; }
    public boolean isTerminateDevices() { return terminateDevices; }
    public void setTerminateDevices(boolean value) { terminateDevices = value; }
    @Override public String toString() { return "ServiceCustomerDeleteRequest{terminateDevices=" + terminateDevices + "}"; }
}
