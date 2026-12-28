/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.notification.PushService;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.policy.CorePolicies;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.resource.ConfigurationResource;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.SQLException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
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
    public void explicitEmptyObjectClearsStoredPoliciesOnUpdate() throws Exception {
        DB.sql("UPDATE configurations SET policies = '{\"k\":true}'::jsonb WHERE id = " + configId);
        ConfigurationMapper mapper = DB.get(ConfigurationMapper.class);

        Configuration update = mapper.getConfigurationById(configId);
        update.setPolicies(MAPPER.createObjectNode());
        DB.get(ConfigurationDAO.class).updateConfiguration(update);

        Configuration reloaded = mapper.getConfigurationById(configId);
        assertNotNull(reloaded.getPolicies());
        assertEquals(0, reloaded.getPolicies().size());
    }

    @Test
    public void copySemanticsPreserveAndDeepCopyPolicies() throws Exception {
        // 1. Configuration.newCopy() deep-copies policies without shared-reference mutation.
        Configuration source = new Configuration();
        ObjectNode orig = MAPPER.createObjectNode();
        orig.putObject("nested").put("mode", "strict");
        source.setPolicies(orig);
        Configuration copy = source.newCopy();
        assertNotSame(orig, copy.getPolicies());
        assertEquals(orig, copy.getPolicies());
        ((ObjectNode) copy.getPolicies().get("nested")).put("mode", "relaxed");
        assertEquals("strict", source.getPolicies().get("nested").get("mode").asText());

        // 2. ConfigurationResource.copyConfiguration copies policies cleanly (empty valid object in W1-A).
        SecurityContext.init(Fakes.user(1, customer, "configurations", "add_config", "copy_config"));
        ConfigurationResource resource = new ConfigurationResource(
                DB.get(ConfigurationDAO.class), null, new PushService(null, null, null, null, false),
                null, null, "https://mdm.example.com", Fakes.noExtensionPoints());
        Configuration copyReq = new Configuration();
        copyReq.setId(configId);
        copyReq.setName("copied-via-resource");
        Response res = resource.copyConfiguration(copyReq);
        assertEquals(Response.ResponseStatus.OK, res.getStatus());
        Configuration copied = DB.get(ConfigurationMapper.class).getConfigurationByName(customer, "copied-via-resource");
        assertNotNull(copied);
        assertNotNull(copied.getPolicies());
        assertEquals(0, copied.getPolicies().size());

        // 3. CustomerDAO.copyConfigurationForCustomer copies policies and enforces CorePolicies validation.
        int targetCustomerId = DB.customer();
        Customer targetCustomer = new Customer();
        targetCustomer.setId(targetCustomerId);
        Integer clonedId = DB.get(CustomerDAO.class).copyConfigurationForCustomer(targetCustomer, customer, configId);
        Configuration cloned = DB.get(ConfigurationMapper.class).getConfigurationById(clonedId);
        assertNotNull(cloned.getPolicies());
        assertEquals(0, cloned.getPolicies().size());

        // Refuses invalid policies on template via CorePolicies.validateAndNormalize.
        DB.sql("UPDATE configurations SET policies = '{\"wifi\":true}'::jsonb WHERE id = " + configId);
        try {
            DB.get(CustomerDAO.class).copyConfigurationForCustomer(targetCustomer, customer, configId);
            fail("Expected CustomerDAO.copyConfigurationForCustomer to validate policies");
        } catch (ValidationException e) {
            assertEquals(CorePolicies.ERROR_LEGACY_KEY, e.getErrorKey());
        }
        assertFalse(DB.get(ConfigurationMapper.class).getConfigurationById(clonedId).getPolicies().has("wifi"));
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
