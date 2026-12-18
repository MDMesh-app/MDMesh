/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.Setter;

/**
 * Organization section of {@link DesiredConfig} (protocol 1.13): who manages the device, as Android shows it. Each
 * field the configuration doesn't set is left out, and the agent clears one it set before.
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class DesiredOrganization {
    /** Settings and the quick settings footer ("managed by ..."). */
    private String name;
    /** Shown when the user taps a setting the configuration blocks. */
    private String supportMessage;
    /** The lock screen text, the same one the lockscreenMessage command sets. */
    private String lockScreenInfo;
}
