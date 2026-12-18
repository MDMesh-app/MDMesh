/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.Setter;

/** One network of {@link DesiredConfig#getWifiNetworks()}. A secret: no {@code toString}, never logged. */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DesiredWifiNetwork {
    private String ssid;
    /** {@code open}, {@code wpa2} (WPA or WPA2 personal) or {@code wpa3}. */
    private String security;
    /** Absent for an open network. */
    private String password;
    private Boolean hidden;
}
