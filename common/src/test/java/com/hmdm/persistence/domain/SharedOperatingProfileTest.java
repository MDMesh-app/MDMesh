/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.persistence.domain;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SharedOperatingProfileTest {
    @Test
    public void persistedValuesRoundTrip() {
        assertEquals(SharedOperatingProfile.TRUSTED_FAMILY, SharedOperatingProfile.from("trusted-family"));
        assertEquals(SharedOperatingProfile.SERVICE_PROVIDER, SharedOperatingProfile.from("service-provider"));
    }

    @Test
    public void absentOrUnknownValuesFailClosed() {
        assertEquals(SharedOperatingProfile.SERVICE_PROVIDER, SharedOperatingProfile.from(null));
        assertEquals(SharedOperatingProfile.SERVICE_PROVIDER, SharedOperatingProfile.from("trusted-operator"));
    }

    @Test
    public void requestedValuesMustBeExplicitAndNeverFallBack() {
        assertEquals(SharedOperatingProfile.TRUSTED_FAMILY, SharedOperatingProfile.requested("trusted-family"));
        assertEquals(SharedOperatingProfile.SERVICE_PROVIDER, SharedOperatingProfile.requested("service-provider"));
        assertNull(SharedOperatingProfile.requested(null));
        assertNull(SharedOperatingProfile.requested("other"));
    }

    @Test
    public void onlyTrustedFamilyCanBePromotedToServiceProvider() {
        assertTrue(SharedOperatingProfile.TRUSTED_FAMILY.canPromoteTo(SharedOperatingProfile.SERVICE_PROVIDER));
        assertFalse(SharedOperatingProfile.TRUSTED_FAMILY.canPromoteTo(SharedOperatingProfile.TRUSTED_FAMILY));
        assertFalse(SharedOperatingProfile.SERVICE_PROVIDER.canPromoteTo(SharedOperatingProfile.TRUSTED_FAMILY));
        assertFalse(SharedOperatingProfile.SERVICE_PROVIDER.canPromoteTo(SharedOperatingProfile.SERVICE_PROVIDER));
    }
}
