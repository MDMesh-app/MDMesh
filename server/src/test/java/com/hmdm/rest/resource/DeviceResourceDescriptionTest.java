/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.google.inject.Guice;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.SecurityException;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Renaming a device the user can no longer reach (moved to a group out of reach since the page loaded) is refused. */
public class DeviceResourceDescriptionTest {

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void aDeviceOutOfReachIsPermissionDeniedNotAServerError() {
        SecurityContext.init(Fakes.user(9, 4, "edit_device_desc"));
        DeviceDAO devices = new DeviceDAO(null, null, Guice.createInjector(), null, 3) {
            @Override public void updateDeviceDescription(Integer deviceId, String description) {
                throw SecurityException.onCustomerDataAccessViolation(4, deviceId, "device");
            }
        };
        Response r = new DeviceResource(devices, null, null, null, null, null, null).saveDeviceDescription(5, "Lobby");
        assertEquals(Response.PERMISSION_DENIED().getMessage(), r.getMessage());
    }
}
