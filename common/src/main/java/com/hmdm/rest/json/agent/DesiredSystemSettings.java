/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.Setter;

/**
 * System and display settings section of {@link DesiredConfig} (protocol 1.14): controls screen
 * timeout, timezone, automatic time, adaptive/manual brightness, and keep-screen-on-while-plugged-in.
 * Each field is optional (null = not managed); absent section = none managed.
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class DesiredSystemSettings {

    private Integer screenTimeout;
    private String timeZone;
    private Boolean autoTime;
    private Boolean autoBrightness;
    private Integer brightness;
    private Boolean keepScreenOn;
}
