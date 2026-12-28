/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.Setter;

/**
 * Organization identity, lock-screen text, and support message section of {@link DesiredConfig}
 * (protocol 1.14, Device Owner API 24+). Absent (null) = not managed.
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class DesiredOrganization {

    private String name;
    private String lockScreenInfo;
    private String shortSupportMessage;
    private String longSupportMessage;
}
