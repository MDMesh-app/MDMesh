/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.json;

import com.hmdm.security.SecurityException;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Error responses must always carry a non-blank key, and SecurityException customer-data helpers accept nullable IDs
 * so create-time refusals (id == null) never crash with an unboxing NPE.
 */
public class ResponseErrorKeyTest {

    @Test
    public void errorRejectsNullAndBlankKeys() {
        for (String bad : new String[]{null, "", "   "}) {
            try {
                Response.ERROR(bad);
                fail("expected IllegalArgumentException for message: " + bad);
            } catch (IllegalArgumentException expected) {
                // ok
            }
            try {
                Response.ERROR(bad, "payload");
                fail("expected IllegalArgumentException for message with data: " + bad);
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
    }

    @Test
    public void errorPreservesNamedKeyAndData() {
        Response r = Response.ERROR("error.example.key", 42);
        assertEquals(Response.ResponseStatus.ERROR, r.getStatus());
        assertEquals("error.example.key", r.getMessage());
        assertEquals(42, r.getData());
    }

    @Test
    public void securityExceptionAcceptsNullIdsWithoutNpe() {
        SecurityException createDenied = SecurityException.onCustomerDataAccessViolation((Integer) null, "device");
        assertTrue(createDenied.getMessage(), createDenied.getMessage().contains("device record new"));

        SecurityException bothNull = SecurityException.onCustomerDataAccessViolation(null, null, "device");
        assertTrue(bothNull.getMessage(), bothNull.getMessage().contains("device record new"));
        assertTrue(bothNull.getMessage(), bothNull.getMessage().contains("customer unknown"));

        SecurityException withIds = SecurityException.onCustomerDataAccessViolation(7, 42, "device");
        assertTrue(withIds.getMessage(), withIds.getMessage().contains("device record #42"));
        assertTrue(withIds.getMessage(), withIds.getMessage().contains("customer #7"));
    }
}
