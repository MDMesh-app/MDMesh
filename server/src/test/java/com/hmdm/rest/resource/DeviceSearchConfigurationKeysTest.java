/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Guice;
import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.ConfigurationFileDAO;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.ConfigurationFile;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceSearchRequest;
import com.hmdm.rest.json.PaginatedData;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.TreeSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

/** The device list describes each device's configuration with the fields the console shows, and no others. */
public class DeviceSearchConfigurationKeysTest {

    private static final String KEY = "key-1";
    private static final String BASE_URL = "https://mdm.example.com";

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void theDeviceListHasOnlyTheFieldsTheConsoleShows() throws Exception {
        SecurityContext.init(Fakes.user(9, 1)); // no permissions
        Response r = resource().getAllDevices(new DeviceSearchRequest());
        String json = new ObjectMapper().writeValueAsString(r);
        JsonNode config = new ObjectMapper().readTree(json).path("data").path("configurations").path("7");

        TreeSet<String> keys = new TreeSet<>();
        for (Iterator<String> it = config.fieldNames(); it.hasNext(); ) keys.add(it.next());
        assertEquals("[applications, files, id, name, permissiveMode]", keys.toString());
        assertFalse(json, json.contains(KEY));
        assertFalse(json, json.contains(BASE_URL));
    }

    /** One device on configuration 7, shaped for the legacy launcher: a main app and an event receiver. */
    private static DeviceResource resource() {
        Device device = new Device();
        device.setId(3);
        device.setNumber("lobby-1");
        device.setConfigurationId(7);
        device.setConfigName("Legacy");
        DeviceDAO devices = new DeviceDAO(null, null, Guice.createInjector(), null, 3) {
            @Override public PaginatedData<Device> getAllDevices(DeviceSearchRequest request) {
                return new PaginatedData<>(new ArrayList<>(Collections.singletonList(device)), 1);
            }
        };
        ConfigurationDAO configurations = new ConfigurationDAO(null, null, null, null, BASE_URL, null, null) {
            @Override public Configuration getConfigurationById(Integer id) {
                Configuration c = new Configuration();
                c.setId(id);
                c.setName("Legacy");
                c.setPermissive(false);
                c.setMainAppId(12);
                c.setEventReceivingComponent("com.example.launcher.AdminReceiver");
                c.setQrCodeKey(KEY);
                return c;
            }

            @Override public List<Application> getConfigurationApplications(Integer id) {
                return new ArrayList<>();
            }
        };
        ConfigurationFileDAO files = new ConfigurationFileDAO(null, null, null) {
            @Override public List<ConfigurationFile> getConfigurationFiles(Integer configurationId) {
                return new ArrayList<>();
            }
        };
        return new DeviceResource(devices, configurations, null, files, null, null, null);
    }
}
