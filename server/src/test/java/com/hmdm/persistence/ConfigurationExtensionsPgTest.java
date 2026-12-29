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
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies {@code configurations.extensions} against real PostgreSQL: null insert defaulting to
 * {@code '{}'::jsonb}, CHECK constraint enforcement, {@code COALESCE} preservation on null-omitted
 * updates, and explicit replacement/clearing without touching sibling or other-tenant configurations.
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
    public void insertWithNullExtensionsDefaultsToEmptyObjectAndEnforcesObjectCheckConstraint() throws Exception {
        ConfigurationDAO dao = DB.get(ConfigurationDAO.class);
        ConfigurationMapper mapper = DB.get(ConfigurationMapper.class);

        Configuration created = newConfig("null-extensions");
        created.setPolicies(MAPPER.createObjectNode());
        created.setExtensions(null);
        dao.insertConfiguration(created);
        assertNotNull(created.getId());

        Configuration loaded = mapper.getConfigurationById(created.getId());
        assertNotNull(loaded.getExtensions());
        assertEquals(0, loaded.getExtensions().size());
        assertEquals("{}", DB.text("SELECT extensions::text FROM configurations WHERE id = " + created.getId()));

        try {
            DB.sql("UPDATE configurations SET extensions = '[]'::jsonb WHERE id = " + created.getId());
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

        // Saving back a row with null extensions (such as a list row or an older client) keeps stored extensions.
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
        assertEquals(extA2, mapper.getConfigurationById(configA2).getExtensions());
        assertEquals(extB, mapper.getConfigurationById(configB).getExtensions());

        // Direct mapper update with null extensions also preserves stored JSONB.
        reloadedA1.setExtensions(null);
        reloadedA1.setDescription("mapper-updated");
        mapper.updateConfiguration(reloadedA1);

        assertEquals("mapper-updated", mapper.getConfigurationById(configA1).getDescription());
        assertEquals(extA1, mapper.getConfigurationById(configA1).getExtensions());
        assertEquals(extA2, mapper.getConfigurationById(configA2).getExtensions());
        assertEquals(extB, mapper.getConfigurationById(configB).getExtensions());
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

        // Explicit non-empty object replaces stored extensions on configA1 only.
        ObjectNode replaced = object("{\"netaccess.vpn\":{\"port\":8443},\"demo\":{\"on\":true}}");
        Configuration update = mapper.getConfigurationById(configA1);
        update.setExtensions(replaced);
        dao.updateConfiguration(update);

        assertEquals(replaced, mapper.getConfigurationById(configA1).getExtensions());
        assertEquals(extA2, mapper.getConfigurationById(configA2).getExtensions());
        assertEquals(extB, mapper.getConfigurationById(configB).getExtensions());

        // Explicit empty object clears stored extensions on configA1 only.
        Configuration clear = mapper.getConfigurationById(configA1);
        clear.setExtensions(MAPPER.createObjectNode());
        dao.updateConfiguration(clear);

        Configuration cleared = mapper.getConfigurationById(configA1);
        assertNotNull(cleared.getExtensions());
        assertEquals(0, cleared.getExtensions().size());
        assertEquals("{}", DB.text("SELECT extensions::text FROM configurations WHERE id = " + configA1));
        assertEquals(extA2, mapper.getConfigurationById(configA2).getExtensions());
        assertEquals(extB, mapper.getConfigurationById(configB).getExtensions());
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
