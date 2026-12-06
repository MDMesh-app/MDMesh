/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.persistence.domain;

/** The relationship a Shared Mode platform operator has with otherwise isolated customer tenants. */
public enum SharedOperatingProfile {
    TRUSTED_FAMILY("trusted-family"),
    SERVICE_PROVIDER("service-provider");

    private final String value;

    SharedOperatingProfile(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    /**
     * A running Shared install may only tighten its operator boundary.  In particular, service-provider mode must
     * never become a temporary way for a platform operator to read tenant data.
     */
    public boolean canPromoteTo(SharedOperatingProfile target) {
        return this == TRUSTED_FAMILY && target == SERVICE_PROVIDER;
    }

    /** Unknown or absent persisted values fail closed to the customer-isolating service-provider profile. */
    public static SharedOperatingProfile from(String value) {
        for (SharedOperatingProfile profile : values()) {
            if (profile.value.equals(value)) return profile;
        }
        return SERVICE_PROVIDER;
    }

    /** Returns null for an API value that is not one of the explicit supported choices. */
    public static SharedOperatingProfile requested(String value) {
        if (value == null) return null;
        for (SharedOperatingProfile profile : values()) {
            if (profile.value.equals(value)) return profile;
        }
        return null;
    }
}
