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
import java.util.Arrays;
import java.util.stream.Collectors;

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
        ConfigurationMapper mapper = DB.get(ConfigurationMapper.class);
        Configuration loaded = mapper.getConfigurationById(configId);
        assertEquals(MAPPER.createObjectNode(), loaded.getPolicies());

        int foreignCustomer = DB.customer();
        int foreignId = DB.configuration(foreignCustomer, "foreign-insert-check");
        String existingBefore = configRowsSnapshot(configId, foreignId);

        // Inserting via MyBatis with null policies stores '{}'::jsonb via COALESCE.
        Configuration inserted = newConfig("null-policies-insert");
        inserted.setExtensions(MAPPER.createObjectNode());
        inserted.setPolicies(null);
        DB.get(ConfigurationDAO.class).insertConfiguration(inserted);
        assertNotNull(inserted.getId());
        Configuration reloadedInserted = mapper.getConfigurationById(inserted.getId());
        assertEquals(MAPPER.createObjectNode(), reloadedInserted.getPolicies());
        assertEquals(MAPPER.createObjectNode(),
                MAPPER.readTree(DB.text("SELECT policies::text FROM configurations WHERE id = " + inserted.getId())));
        assertEquals(existingBefore, configRowsSnapshot(configId, foreignId));

        // Inserting via MyBatis with non-null supplied policies persists the exact JSONB object (not '{}').
        ObjectNode supplied = MAPPER.createObjectNode().put("airplaneMode", true).put("sms", false);
        Configuration insertedSupplied = newConfig("supplied-policies-insert");
        insertedSupplied.setExtensions(MAPPER.createObjectNode());
        insertedSupplied.setPolicies(supplied);
        DB.get(ConfigurationDAO.class).insertConfiguration(insertedSupplied);
        assertNotNull(insertedSupplied.getId());
        Configuration reloadedSupplied = mapper.getConfigurationById(insertedSupplied.getId());
        assertEquals(supplied, reloadedSupplied.getPolicies());
        assertEquals(supplied,
                MAPPER.readTree(DB.text("SELECT policies::text FROM configurations WHERE id = " + insertedSupplied.getId())));
        assertEquals(existingBefore, configRowsSnapshot(configId, foreignId));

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
        int siblingId = DB.configuration(customer, "sibling");
        int foreignCustomer = DB.customer();
        int foreignId = DB.configuration(foreignCustomer, "foreign");

        ObjectNode expectedPolicies = MAPPER.createObjectNode().put("airplaneMode", true);
        DB.sql("UPDATE configurations SET policies = '{\"airplaneMode\":true}'::jsonb WHERE id = " + configId,
                "UPDATE configurations SET policies = '{\"sms\":false}'::jsonb WHERE id = " + siblingId,
                "UPDATE configurations SET policies = '{\"tethering\":true}'::jsonb WHERE id = " + foreignId);
        String untouchedBefore = configRowsSnapshot(siblingId, foreignId);
        ConfigurationMapper mapper = DB.get(ConfigurationMapper.class);

        Configuration update = mapper.getConfigurationById(configId);
        update.setPolicies(null);
        mapper.updateConfiguration(update);

        Configuration reloaded = mapper.getConfigurationById(configId);
        assertEquals(expectedPolicies, reloaded.getPolicies());
        assertEquals(expectedPolicies,
                MAPPER.readTree(DB.text("SELECT policies::text FROM configurations WHERE id = " + configId)));
        assertEquals(untouchedBefore, configRowsSnapshot(siblingId, foreignId));

        // DAO update with omitted policies also preserves exact stored JSONB and leaves other configs untouched.
        reloaded.setPolicies(null);
        reloaded.setDescription("dao-omitted-policies");
        DB.get(ConfigurationDAO.class).updateConfiguration(reloaded);

        Configuration afterDao = mapper.getConfigurationById(configId);
        assertEquals("dao-omitted-policies", afterDao.getDescription());
        assertEquals(expectedPolicies, afterDao.getPolicies());
        assertEquals(expectedPolicies,
                MAPPER.readTree(DB.text("SELECT policies::text FROM configurations WHERE id = " + configId)));
        assertEquals(untouchedBefore, configRowsSnapshot(siblingId, foreignId));
    }

    @Test
    public void explicitEmptyObjectClearsStoredPoliciesOnUpdate() throws Exception {
        int siblingId = DB.configuration(customer, "sibling-clear");
        int foreignCustomer = DB.customer();
        int foreignId = DB.configuration(foreignCustomer, "foreign-clear");

        DB.sql("UPDATE configurations SET policies = '{\"k\":true}'::jsonb WHERE id = " + configId,
                "UPDATE configurations SET policies = '{\"sms\":false}'::jsonb WHERE id = " + siblingId,
                "UPDATE configurations SET policies = '{\"tethering\":true}'::jsonb WHERE id = " + foreignId);
        String untouchedBefore = configRowsSnapshot(siblingId, foreignId);
        ConfigurationMapper mapper = DB.get(ConfigurationMapper.class);

        Configuration update = mapper.getConfigurationById(configId);
        ObjectNode replaced = MAPPER.createObjectNode().put("airplaneMode", true).put("sms", false);
        update.setPolicies(replaced);
        DB.get(ConfigurationDAO.class).updateConfiguration(update);
        assertEquals(replaced, mapper.getConfigurationById(configId).getPolicies());
        assertEquals(replaced,
                MAPPER.readTree(DB.text("SELECT policies::text FROM configurations WHERE id = " + configId)));
        assertEquals(untouchedBefore, configRowsSnapshot(siblingId, foreignId));

        Configuration clear = mapper.getConfigurationById(configId);
        clear.setPolicies(MAPPER.createObjectNode());
        DB.get(ConfigurationDAO.class).updateConfiguration(clear);

        Configuration reloaded = mapper.getConfigurationById(configId);
        assertEquals(MAPPER.createObjectNode(), reloaded.getPolicies());
        assertEquals(MAPPER.createObjectNode(),
                MAPPER.readTree(DB.text("SELECT policies::text FROM configurations WHERE id = " + configId)));
        assertEquals(untouchedBefore, configRowsSnapshot(siblingId, foreignId));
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

    private static Configuration newConfig(String name) {
        Configuration c = new Configuration();
        c.setName(name);
        c.setPushOptions("mqttWorker");
        c.setDefaultFilePath("/");
        c.setDisableLocation(false);
        return c;
    }

    private static String configRowsSnapshot(int... ids) throws Exception {
        String idList = Arrays.stream(ids).mapToObj(String::valueOf).collect(Collectors.joining(", "));
        return DB.text("SELECT COALESCE(jsonb_agg(to_jsonb(t) ORDER BY t.id), '[]'::jsonb)::text "
                + "FROM configurations t WHERE t.id IN (" + idList + ")");
    }
}
