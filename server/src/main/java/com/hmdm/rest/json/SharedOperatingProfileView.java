/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.rest.json;

import com.hmdm.persistence.domain.SharedOperatingProfile;

/** Deliberately small public representation of the active Shared-install operating profile. */
public class SharedOperatingProfileView {
    private final String profile;
    private final long platformDeviceCount;

    public SharedOperatingProfileView(SharedOperatingProfile profile, long platformDeviceCount) {
        this.profile = profile.value();
        this.platformDeviceCount = platformDeviceCount;
    }

    public String getProfile() {
        return profile;
    }

    public long getPlatformDeviceCount() {
        return platformDeviceCount;
    }
}
