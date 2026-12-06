/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.rest.json;

/** Superadmin-confirmed change of the operating policy for an already Shared installation. */
public class SharedOperatingProfileRequest extends CurrentPassword {
    public static final String PROMOTION_CONFIRMATION = "PROMOTE";
    private String profile;
    private String confirmation;

    public String getProfile() {
        return profile;
    }

    public void setProfile(String profile) {
        this.profile = profile;
    }

    public String getConfirmation() { return confirmation; }

    public void setConfirmation(String confirmation) { this.confirmation = confirmation; }

    public boolean confirmsPromotion() { return PROMOTION_CONFIRMATION.equals(confirmation); }
}
