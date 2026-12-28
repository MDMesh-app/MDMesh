/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.policy.CorePolicies;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.PgDatabase;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.SQLException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies the {@code 26.12.28-configurations-policies} migration, CHECK constraint, MyBatis COALESCE update
 * preservation, and {@link ConfigurationDAO} write-boundary policy validation against real PostgreSQL.
 */
public class ConfigurationPoliciesPgTest {

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("policies_it_");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private int customer;
    private int configId;

    @Before
    public void setUp() throws Exception {
        customer = DB.customer();
        configId = DB.configuration(customer, "base");
        UserRole role = new UserRole();
        role.setSuperAdmin(false);
        User user = new User();
        user.setId(1);
        user.setCustomerId(customer);
        user.setUserRole(role);
        user.setAllConfigAvailable(true);
        SecurityContext.init(user);
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void defaultsToEmptyObjectAndEnforcesObjectCheckConstraint() throws Exception {
        Configuration loaded = DB.get(ConfigurationMapper.class).getConfigurationById(configId);
        assertNotNull(loaded.getPolicies());
        assertEquals(0, loaded.getPolicies().size());

        try {
            DB.sql("UPDATE configurations SET policies = '[]'::jsonb WHERE id = " + configId);
            fail("CHECK constraint configurations_policies_object must reject JSON arrays");
        } catch (SQLException e) {
            assertEquals("23514", e.getSQLState());
            assertTrue(e.getMessage(), e.getMessage().contains("configurations_policies_object"));
        }
    }

    @Test
    public void omittedPoliciesOnUpdatePreservesStoredJsonb() throws Exception {
        DB.sql("UPDATE configurations SET policies = '{\"k\":true}'::jsonb WHERE id = " + configId);
        ConfigurationMapper mapper = DB.get(ConfigurationMapper.class);

        Configuration update = mapper.getConfigurationById(configId);
        update.setPolicies(null);
        mapper.updateConfiguration(update);

        Configuration reloaded = mapper.getConfigurationById(configId);
        assertNotNull(reloaded.getPolicies());
        assertTrue(reloaded.getPolicies().get("k").booleanValue());
    }

    @Test
    public void daoRejectsLegacyAndUnknownPolicyKeysOnInsertAndUpdate() {
        ConfigurationDAO dao = DB.get(ConfigurationDAO.class);

        Configuration badInsert = new Configuration();
        badInsert.setName("bad-insert");
        badInsert.setCustomerId(customer);
        badInsert.setPolicies(MAPPER.createObjectNode().put("wifi", true));
        try {
            dao.insertConfiguration(badInsert);
            fail("Expected legacyKey refusal on insert");
        } catch (ValidationException e) {
            assertEquals(CorePolicies.ERROR_LEGACY_KEY, e.getErrorKey());
        }

        Configuration existing = DB.get(ConfigurationMapper.class).getConfigurationById(configId);
        existing.setPolicies(MAPPER.createObjectNode().put("unknownPolicy", true));
        try {
            dao.updateConfiguration(existing);
            fail("Expected unknownKey refusal on update");
        } catch (ValidationException e) {
            assertEquals(CorePolicies.ERROR_UNKNOWN_KEY, e.getErrorKey());
        }
    }
}
