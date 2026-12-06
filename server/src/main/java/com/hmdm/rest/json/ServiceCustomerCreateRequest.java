/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.rest.json;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Deliberately small public creation contract for a shared-service tenant. */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ServiceCustomerCreateRequest {
    private String name;
    private String description;
    private String email;
    private String administratorName;
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) private String oldPassword;
    public String getName() { return name; } public void setName(String value) { name = value; }
    public String getDescription() { return description; } public void setDescription(String value) { description = value; }
    public String getEmail() { return email; } public void setEmail(String value) { email = value; }
    public String getAdministratorName() { return administratorName; } public void setAdministratorName(String value) { administratorName = value; }
    public String getOldPassword() { return oldPassword; } public void setOldPassword(String value) { oldPassword = value; }
    @Override public String toString() { return "ServiceCustomerCreateRequest{name='" + name + "', email='" + email + "'}"; }
}
