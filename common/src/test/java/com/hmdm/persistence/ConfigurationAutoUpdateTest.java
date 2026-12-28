/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.persistence.domain.Configuration;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** "Follow latest versions" (autoUpdate) is off unless a save says so, tracks omission for updates, is read back, and a copy keeps it. */
public class ConfigurationAutoUpdateTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    public void aSaveWithoutItLeavesItOffAndUnspecified() throws Exception {
        Configuration c = JSON.readValue("{\"name\":\"w\"}", Configuration.class);
        assertFalse(c.isAutoUpdate());
        assertFalse(c.isAutoUpdateSpecified());
    }

    @Test
    public void aNullValueLeavesItUnspecified() throws Exception {
        Configuration c = JSON.readValue("{\"name\":\"w\",\"autoUpdate\":null}", Configuration.class);
        assertFalse(c.isAutoUpdate());
        assertFalse(c.isAutoUpdateSpecified());
    }

    @Test
    public void anExplicitFalseIsSpecified() throws Exception {
        Configuration c = JSON.readValue("{\"name\":\"w\",\"autoUpdate\":false}", Configuration.class);
        assertFalse(c.isAutoUpdate());
        assertTrue(c.isAutoUpdateSpecified());
    }

    @Test
    public void aSaveCarriesItAndTheAnswerShowsIt() throws Exception {
        Configuration c = JSON.readValue("{\"name\":\"w\",\"autoUpdate\":true}", Configuration.class);
        assertTrue(c.isAutoUpdate());
        assertTrue(c.isAutoUpdateSpecified());
        String serialized = JSON.writeValueAsString(c);
        assertTrue(serialized.contains("\"autoUpdate\":true"));
        assertFalse(serialized.contains("autoUpdateSpecified"));
    }

    @Test
    public void aCopyKeepsIt() {
        Configuration c = new Configuration();
        c.setAutoUpdate(true);
        assertEquals(true, c.newCopy().isAutoUpdate());
    }
}
