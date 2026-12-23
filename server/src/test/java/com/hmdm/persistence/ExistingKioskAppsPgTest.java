/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.persistence;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.testsupport.PgDatabase;
import org.junit.ClassRule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ExistingKioskAppsPgTest {
    @ClassRule public static final PgDatabase database = new PgDatabase("existing_kiosk_apps_");

    @Test
    public void insertCopyKeepAndClearExistingKioskApps() throws Exception {
        ConfigurationMapper configurations = database.get(ConfigurationMapper.class);
        int customerId = database.customer();
        Configuration config = configurations.getConfigurationById(database.configuration(customerId, "Existing apps"));
        String meet = "com.google.android.apps.tachyon";
        config.setExistingKioskApps(JsonNodeFactory.instance.objectNode().put(meet, "Meet"));
        configurations.updateConfiguration(config);
        assertEquals("Meet", configurations.getConfigurationById(config.getId()).getExistingKioskApps().path(meet).asText());

        Configuration copy = configurations.getConfigurationById(config.getId()).newCopy();
        copy.setName("Existing apps copy");
        copy.setExtensions(null);
        configurations.insertConfiguration(copy);
        Configuration savedCopy = configurations.getConfigurationById(copy.getId());
        assertEquals("Meet", savedCopy.getExistingKioskApps().path(meet).asText());
        assertEquals(JsonNodeFactory.instance.objectNode(), savedCopy.getExtensions());

        config.setExistingKioskApps(null);
        configurations.updateConfiguration(config);
        assertEquals("Meet", configurations.getConfigurationById(config.getId()).getExistingKioskApps().path(meet).asText());

        config.setExistingKioskApps(JsonNodeFactory.instance.objectNode());
        configurations.updateConfiguration(config);
        assertTrue(configurations.getConfigurationById(config.getId()).getExistingKioskApps().isEmpty());
    }
}
