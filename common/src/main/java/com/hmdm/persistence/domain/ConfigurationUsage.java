/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence.domain;

import lombok.Data;

/** What keeps a configuration from being deleted: what still uses it. */
@Data
public class ConfigurationUsage {
    /** Devices on it, wiped ones included. */
    private long devices;
    /** Of {@link #devices}, the wiped ones. */
    private long wiped;
    /** It is the configuration for new devices. */
    private boolean newDevices;
    /** Enrollment codes that name it and still work. */
    private long codes;
    /** When the last of {@link #codes} expires (epoch ms), or null. */
    private Long codesUntil;

    /** The error key of what keeps it from being deleted, the first in this order, or null when nothing does. */
    public String refusal() {
        if (devices > 0) return "error.configuration.device.use";
        if (newDevices) return "error.configuration.new.device.default";
        if (codes > 0) return "error.configuration.enrollment.codes";
        return null;
    }
}
