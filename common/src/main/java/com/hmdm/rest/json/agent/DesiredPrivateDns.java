/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.Setter;

/**
 * Global Private DNS (DNS-over-TLS) section of {@link DesiredConfig} (protocol 1.14): controls
 * {@code DevicePolicyManager.setGlobalPrivateDnsModeOpportunistic} / {@code setGlobalPrivateDnsModeSpecifiedHost}
 * and optional {@code DISALLOW_CONFIG_PRIVATE_DNS} (API 29+). Absent (null) = not managed.
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class DesiredPrivateDns {

    /** {@code opportunistic} or {@code hostname}. */
    private String mode;

    /** Canonical lowercase ASCII FQDN; present only when {@code mode == "hostname"}. */
    private String host;

    /** {@code true} when {@code DISALLOW_CONFIG_PRIVATE_DNS} should be held; omitted when false. */
    private Boolean lock;
}
