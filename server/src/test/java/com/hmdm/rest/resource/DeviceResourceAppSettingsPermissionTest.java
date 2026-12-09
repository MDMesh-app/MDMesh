/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.google.inject.Guice;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.domain.ApplicationSetting;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.SecurityException;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;

/**
 * A device's own application settings need edit_device_app_settings to read or save, before the DAO is asked; a device
 * out of the user's reach is permission denied, not a server error.
 */
public class DeviceResourceAppSettingsPermissionTest {

    private final List<String> calls = new ArrayList<>();
    /** The device moved out of the user's reach: the DAO refuses it. */
    private boolean outOfReach;

    private DeviceResource resource() {
        DeviceDAO devices = new DeviceDAO(null, null, Guice.createInjector(), null, 3) {
            @Override public List<ApplicationSetting> getDeviceApplicationSettings(int deviceId) {
                calls.add("get " + deviceId);
                if (outOfReach) throw SecurityException.onCustomerDataAccessViolation(4, deviceId, "device");
                return Collections.emptyList();
            }
            @Override public void saveDeviceApplicationSettings(Integer deviceId, List<ApplicationSetting> s) {
                calls.add("save " + deviceId);
                if (outOfReach) throw SecurityException.onCustomerDataAccessViolation(4, deviceId, "device");
            }
        };
        return new DeviceResource(devices, null, null, null, null, null, null);
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void withoutThePermissionNeitherReadNorSaveReachesTheDao() {
        SecurityContext.init(Fakes.user(9, 4, "edit_devices", "devices"));
        Response get = resource().getDeviceApplicationSettings(5);
        Response save = resource().saveDeviceApplicationSettings(5, Collections.<ApplicationSetting>emptyList());
        assertEquals(Response.PERMISSION_DENIED().getMessage(), get.getMessage());
        assertEquals(Response.PERMISSION_DENIED().getMessage(), save.getMessage());
        assertEquals(Collections.emptyList(), calls);
    }

    @Test
    public void withThePermissionBothReachTheDao() {
        SecurityContext.init(Fakes.user(9, 4, "edit_device_app_settings"));
        assertEquals(Response.ResponseStatus.OK, resource().getDeviceApplicationSettings(5).getStatus());
        assertEquals(Response.ResponseStatus.OK,
                resource().saveDeviceApplicationSettings(5, Collections.<ApplicationSetting>emptyList()).getStatus());
        assertEquals(Arrays.asList("get 5", "save 5"), calls);
    }

    @Test
    public void aDeviceOutOfReachIsPermissionDeniedNotAServerError() {
        SecurityContext.init(Fakes.user(9, 4, "edit_device_app_settings"));
        outOfReach = true;
        assertEquals(Response.PERMISSION_DENIED().getMessage(), resource().getDeviceApplicationSettings(5).getMessage());
        assertEquals(Response.PERMISSION_DENIED().getMessage(),
                resource().saveDeviceApplicationSettings(5, Collections.<ApplicationSetting>emptyList()).getMessage());
    }
}
