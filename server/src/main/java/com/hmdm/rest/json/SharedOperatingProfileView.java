/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.rest.json;

import com.hmdm.persistence.domain.SharedOperatingProfile;

/** Deliberately small public representation of the active Shared-install operating profile. */
public class SharedOperatingProfileView {
    private final String profile;

    public SharedOperatingProfileView(SharedOperatingProfile profile) {
        this.profile = profile.value();
    }

    public String getProfile() {
        return profile;
    }
}
