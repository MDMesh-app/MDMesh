/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.PgDatabase;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies {@code configurations.extensions} against real PostgreSQL: null insert defaulting to
 * {@code '{}'::jsonb}, non-null insert persistence, CHECK constraint enforcement, {@code COALESCE}
 * preservation on null-omitted updates, and explicit replacement/clearing without touching sibling
 * or other-tenant configurations across all columns.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class ConfigurationExtensionsPgTest {

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("extensions_it_");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private int tenantA;
    private int tenantB;

    @Before
    public void setUp() throws Exception {
        tenantA = DB.customer();
        tenantB = DB.customer();
        initUser(tenantA);
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void insertWithNullAndSuppliedExtensionsPersistsExactJsonbAndEnforcesCheckConstraint() throws Exception {
        ConfigurationDAO dao = DB.get(ConfigurationDAO.class);
        ConfigurationMapper mapper = DB.get(ConfigurationMapper.class);

        int siblingId = DB.configuration(tenantA, "existing-sibling");
        int foreignId = DB.configuration(tenantB, "existing-foreign");
        String existingBefore = configRowsSnapshot(siblingId, foreignId);

        // Null extensions insert defaults to '{}'::jsonb via COALESCE.
        Configuration nullInserted = newConfig("null-extensions");
        nullInserted.setPolicies(MAPPER.createObjectNode());
        nullInserted.setExtensions(null);
        dao.insertConfiguration(nullInserted);
        assertNotNull(nullInserted.getId());

        Configuration loadedNull = mapper.getConfigurationById(nullInserted.getId());
        assertEquals(MAPPER.createObjectNode(), loadedNull.getExtensions());
        assertEquals(MAPPER.createObjectNode(),
                MAPPER.readTree(DB.text("SELECT extensions::text FROM configurations WHERE id = " + nullInserted.getId())));
        assertEquals(existingBefore, configRowsSnapshot(siblingId, foreignId));

        // Non-null supplied extensions insert persists the exact supplied JSONB object (not '{}').
        ObjectNode supplied = object("{\"netaccess.vpn\":{\"port\":443,\"strict\":true},\"demo\":{\"tier\":\"gold\"}}");
        Configuration suppliedInserted = newConfig("supplied-extensions");
        suppliedInserted.setPolicies(MAPPER.createObjectNode());
        suppliedInserted.setExtensions(supplied);
        dao.insertConfiguration(suppliedInserted);
        assertNotNull(suppliedInserted.getId());

        Configuration loadedSupplied = mapper.getConfigurationById(suppliedInserted.getId());
        assertEquals(supplied, loadedSupplied.getExtensions());
        assertEquals(supplied,
                MAPPER.readTree(DB.text("SELECT extensions::text FROM configurations WHERE id = " + suppliedInserted.getId())));
        assertEquals(existingBefore, configRowsSnapshot(siblingId, foreignId));

        try {
            DB.sql("UPDATE configurations SET extensions = '[]'::jsonb WHERE id = " + nullInserted.getId());
            fail("CHECK constraint configurations_extensions_object must reject JSON arrays");
        } catch (SQLException e) {
            assertEquals("23514", e.getSQLState());
            assertTrue(e.getMessage(), e.getMessage().contains("configurations_extensions_object"));
        }
    }

    @Test
    public void omittedExtensionsOnUpdatePreservesStoredJsonbWithoutTouchingOtherConfigs() throws Exception {
        ConfigurationDAO dao = DB.get(ConfigurationDAO.class);
        ConfigurationMapper mapper = DB.get(ConfigurationMapper.class);

        ObjectNode extA1 = object("{\"netaccess.vpn\":{\"port\":443}}");
        ObjectNode extA2 = object("{\"sibling\":{\"keep\":true}}");
        ObjectNode extB = object("{\"foreign\":{\"tenant\":\"b\"}}");

        int configA1 = insertConfig(dao, "a-primary", extA1);
        int configA2 = insertConfig(dao, "a-sibling", extA2);
        initUser(tenantB);
        int configB = insertConfig(dao, "b-config", extB);
        initUser(tenantA);

        String untouchedBefore = configRowsSnapshot(configA2, configB);

        // Saving back a row with null extensions (such as a list row or an older client) keeps exact stored extensions.
        List<Configuration> listRows = dao.getAllConfigurations();
        Configuration listRowA1 = listRows.stream()
                .filter(c -> Integer.valueOf(configA1).equals(c.getId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("configA1 not in list"));
        assertNull("list rows omit extensions", listRowA1.getExtensions());

        listRowA1.setDescription("updated-without-extensions");
        dao.updateConfiguration(listRowA1);

        Configuration reloadedA1 = mapper.getConfigurationById(configA1);
        assertEquals("updated-without-extensions", reloadedA1.getDescription());
        assertEquals(extA1, reloadedA1.getExtensions());
        assertEquals(extA1,
                MAPPER.readTree(DB.text("SELECT extensions::text FROM configurations WHERE id = " + configA1)));
        assertEquals(untouchedBefore, configRowsSnapshot(configA2, configB));

        // Direct mapper update with null extensions also preserves exact stored JSONB and leaves other rows untouched.
        reloadedA1.setExtensions(null);
        reloadedA1.setDescription("mapper-updated");
        mapper.updateConfiguration(reloadedA1);

        Configuration afterMapper = mapper.getConfigurationById(configA1);
        assertEquals("mapper-updated", afterMapper.getDescription());
        assertEquals(extA1, afterMapper.getExtensions());
        assertEquals(extA1,
                MAPPER.readTree(DB.text("SELECT extensions::text FROM configurations WHERE id = " + configA1)));
        assertEquals(untouchedBefore, configRowsSnapshot(configA2, configB));
    }

    @Test
    public void explicitExtensionsUpdateReplacesAndClearsWithoutTouchingOtherConfigs() throws Exception {
        ConfigurationDAO dao = DB.get(ConfigurationDAO.class);
        ConfigurationMapper mapper = DB.get(ConfigurationMapper.class);

        ObjectNode initialA1 = object("{\"netaccess.vpn\":{\"port\":443}}");
        ObjectNode extA2 = object("{\"sibling\":{\"keep\":true}}");
        ObjectNode extB = object("{\"foreign\":{\"tenant\":\"b\"}}");

        int configA1 = insertConfig(dao, "a-replace", initialA1);
        int configA2 = insertConfig(dao, "a-sibling", extA2);
        initUser(tenantB);
        int configB = insertConfig(dao, "b-config", extB);
        initUser(tenantA);

        String untouchedBefore = configRowsSnapshot(configA2, configB);

        // Explicit non-empty object replaces stored extensions on configA1 only.
        ObjectNode replaced = object("{\"netaccess.vpn\":{\"port\":8443},\"demo\":{\"on\":true}}");
        Configuration update = mapper.getConfigurationById(configA1);
        update.setExtensions(replaced);
        dao.updateConfiguration(update);

        assertEquals(replaced, mapper.getConfigurationById(configA1).getExtensions());
        assertEquals(replaced,
                MAPPER.readTree(DB.text("SELECT extensions::text FROM configurations WHERE id = " + configA1)));
        assertEquals(untouchedBefore, configRowsSnapshot(configA2, configB));

        // Explicit empty object clears stored extensions on configA1 only.
        Configuration clear = mapper.getConfigurationById(configA1);
        clear.setExtensions(MAPPER.createObjectNode());
        dao.updateConfiguration(clear);

        Configuration cleared = mapper.getConfigurationById(configA1);
        assertEquals(MAPPER.createObjectNode(), cleared.getExtensions());
        assertEquals(MAPPER.createObjectNode(),
                MAPPER.readTree(DB.text("SELECT extensions::text FROM configurations WHERE id = " + configA1)));
        assertEquals(untouchedBefore, configRowsSnapshot(configA2, configB));
    }

    private static int insertConfig(ConfigurationDAO dao, String name, ObjectNode extensions) {
        Configuration c = newConfig(name);
        c.setExtensions(extensions);
        dao.insertConfiguration(c);
        assertNotNull(c.getId());
        return c.getId();
    }

    private static Configuration newConfig(String name) {
        Configuration c = new Configuration();
        c.setName(name);
        c.setPushOptions("mqttWorker");
        c.setDefaultFilePath("/");
        c.setDisableLocation(false);
        return c;
    }

    private static ObjectNode object(String json) throws Exception {
        return (ObjectNode) MAPPER.readTree(json);
    }

    private static String configRowsSnapshot(int... ids) throws Exception {
        String idList = Arrays.stream(ids).mapToObj(String::valueOf).collect(Collectors.joining(", "));
        return DB.text("SELECT COALESCE(jsonb_agg(to_jsonb(t) ORDER BY t.id), '[]'::jsonb)::text "
                + "FROM configurations t WHERE t.id IN (" + idList + ")");
    }

    private static void initUser(int customerId) throws Exception {
        UserRole role = new UserRole();
        role.setSuperAdmin(false);
        User user = new User();
        user.setId(DB.user(customerId, PgDatabase.ORG_ADMIN, true));
        user.setCustomerId(customerId);
        user.setUserRole(role);
        user.setAllConfigAvailable(true);
        SecurityContext.init(user);
    }
}
