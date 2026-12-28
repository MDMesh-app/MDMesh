/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.Setter;

/**
 * Screen-lock password policy section of {@link DesiredConfig} (protocol 1.14): controls
 * {@code DevicePolicyManager.setRequiredPasswordComplexity} (API 31+) and
 * {@code DevicePolicyManager.setMaximumTimeToLock} (API 24+). Absent (null) = not managed.
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class DesiredPasswordPolicy {

    /** Optional complexity tier: {@code none}, {@code low}, {@code medium}, or {@code high} (API 31+). */
    private String complexity;

    /** Optional maximum time to lock in seconds ({@code 15..86400}); omitted when unset/no limit. */
    private Integer maxTimeToLockSec;
}
