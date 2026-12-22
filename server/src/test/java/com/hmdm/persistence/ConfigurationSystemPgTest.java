/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.extension.DesiredConfigContributor;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.rest.json.agent.DesiredConfig;
import com.hmdm.testsupport.PgDatabase;
import com.hmdm.util.DesiredConfigBuilder;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.SQLException;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The MDMesh screen timeout and time zone on real PostgreSQL, after the changelog: a row with the legacy launcher's
 * values gets NULL in the new columns, so it sends no system section, a save writes the new columns apart from the
 * legacy ones, and the screen timeout column holds 1 to 86400 seconds only.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class ConfigurationSystemPgTest {

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("system_it_");

    private static DesiredConfig build(Configuration c) {
        return DesiredConfigBuilder.build(c, Collections.emptyList(), Collections.<DesiredConfigContributor>emptyList());
    }

    @Test
    public void legacyValuesStayTheLegacyLaunchersAndTheNewColumnsAreWrittenApart() throws Exception {
        int id = DB.configuration(DB.customer(), "upgraded");
        DB.sql("UPDATE configurations SET timeZone = 'Europe/Oslo', manageTimeout = true, timeout = 600 WHERE id = " + id);
        ConfigurationMapper mapper = DB.get(ConfigurationMapper.class);

        Configuration upgraded = mapper.getConfigurationById(id);
        assertNull(upgraded.getSystemScreenTimeout());
        assertNull(upgraded.getSystemTimeZone());
        assertNull(build(upgraded).getSystem());

        upgraded.setSystemScreenTimeout(300);
        upgraded.setSystemTimeZone("auto");
        mapper.updateConfiguration(upgraded);
        Configuration saved = mapper.getConfigurationById(id);
        assertEquals(Integer.valueOf(300), saved.getSystemScreenTimeout());
        assertEquals("auto", saved.getSystemTimeZone());
        assertEquals("Europe/Oslo", saved.getTimeZone());
        assertEquals(Integer.valueOf(600), saved.getTimeout());
        assertEquals(Integer.valueOf(300), build(saved).getSystem().getScreenTimeout());
    }

    @Test
    public void theColumnTakesNoTimeoutTheServerWouldNotSend() throws Exception {
        int id = DB.configuration(DB.customer(), "direct");
        for (int seconds : new int[] {0, 86401}) {
            try {
                DB.sql("UPDATE configurations SET systemScreenTimeout = " + seconds + " WHERE id = " + id);
                fail("stored " + seconds);
            } catch (SQLException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("configurations_systemscreentimeout_range"));
            }
        }
    }
}
