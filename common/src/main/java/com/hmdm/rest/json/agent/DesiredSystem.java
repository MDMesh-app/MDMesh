/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.Setter;

/**
 * System section of {@link DesiredConfig} (protocol 1.13): device settings a Device Owner sets once for a whole
 * configuration. Each member is optional; absent = not managed, the device keeps what it has.
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class DesiredSystem {
    /** Seconds before the screen turns off. */
    private Integer screenTimeout;
    /** An IANA time zone id, or {@code auto} for the network's time zone. */
    private String timeZone;
}
