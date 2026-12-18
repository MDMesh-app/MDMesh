/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * A Wi-Fi network a configuration keeps on its devices. The password is a secret: no {@code toString}, so it can't
 * reach a log line through one.
 */
@Getter
@Setter
@JsonIgnoreProperties(ignoreUnknown = true)
public class WifiNetwork implements Serializable {
    public static final String SECURITY_OPEN = "open";
    /** WPA or WPA2 personal (a WPA2/WPA3 network joins with WPA3 where the phone can). */
    public static final String SECURITY_WPA2 = "wpa2";
    public static final String SECURITY_WPA3 = "wpa3";

    private String ssid;
    private String security;
    private String password;
    private boolean hidden;
}
