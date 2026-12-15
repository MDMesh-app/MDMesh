/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.hmdm.persistence.AgentEnrollmentTokenDAO;
import com.hmdm.persistence.CommonDAO;
import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.UserRoleSettingsDAO;
import com.hmdm.persistence.domain.AgentEnrollmentToken;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The configuration for new devices (GET and PUT /private/settings/newDevices) on real PostgreSQL, on an install with
 * one customer: set and cleared with no other setting changed, only to a configuration the user may use, only with the
 * settings permission, and only cleared once there are several customers; and a code made without a configuration is
 * refused while there is none.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class NewDevicesSettingPgTest {

    private static final int CUSTOMER = 1;
    private static final String SETTING = "SELECT coalesce(newDeviceConfigurationId::text, 'none') || ' '"
            + " || createNewDevices FROM settings WHERE customerId = " + CUSTOMER;

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("new_devices_it_");

    private int userId;
    private int lobby;

    @Before
    public void setUp() throws Exception {
        DB.sql("DELETE FROM settings WHERE customerId = " + CUSTOMER);
        lobby = DB.configuration(CUSTOMER, "Lobby " + UUID.randomUUID());
        userId = DB.user(CUSTOMER, PgDatabase.ORG_ADMIN, true);
        as("settings", "edit_devices");
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void setAndClearedWithNoOtherSettingChanged() throws Exception {
        DB.sql("INSERT INTO settings (customerId, backgroundColor) VALUES (" + CUSTOMER + ", '#123456')");

        assertEquals("OK null", answer(settings().updateNewDevices(newDevices(lobby))));
        assertEquals(lobby + " true", DB.text(SETTING));
        SettingsResource.NewDevices got = (SettingsResource.NewDevices) settings().getNewDevices().getData();
        assertTrue(got.available);
        assertEquals(Integer.valueOf(lobby), got.configurationId);
        assertEquals(DB.text("SELECT name FROM configurations WHERE id = " + lobby), got.name);

        assertEquals("OK null", answer(settings().updateNewDevices(newDevices(null))));
        assertEquals("none false", DB.text(SETTING));
        assertNull(((SettingsResource.NewDevices) settings().getNewDevices().getData()).configurationId);
        assertEquals("#123456", DB.text("SELECT backgroundColor FROM settings WHERE customerId = " + CUSTOMER));
    }

    @Test
    public void onlyAConfigurationTheUserMayUse() throws Exception {
        int noCustomers = DB.scalar("INSERT INTO configurations (name) VALUES ('Nobody''s') RETURNING id");
        assertEquals("ERROR error.configuration.not.found", answer(settings().updateNewDevices(newDevices(noCustomers))));

        DB.sql("UPDATE users SET allConfigAvailable = false WHERE id = " + userId);
        assertEquals("ERROR error.configuration.not.found", answer(settings().updateNewDevices(newDevices(lobby))));
        assertEquals("nothing saved", 0, DB.scalar("SELECT count(*) FROM settings WHERE customerId = " + CUSTOMER));
    }

    @Test
    public void aConfigurationDeletedMeanwhileIsNotFound() throws Exception {
        Response r = DB.whileConfigurationIsDeleted(lobby, () -> {
            as("settings");
            try {
                return settings().updateNewDevices(newDevices(lobby));
            } finally {
                SecurityContext.release();
            }
        });
        assertEquals("ERROR error.configuration.not.found", answer(r));
    }

    @Test
    public void readBySettingsOrEnrollingUsersAndSetOnlyWithSettings() throws Exception {
        as("edit_devices");
        assertEquals(Response.ResponseStatus.OK, settings().getNewDevices().getStatus());
        assertEquals("ERROR error.permission.denied", answer(settings().updateNewDevices(newDevices(lobby))));

        as("configurations");
        assertEquals("ERROR error.permission.denied", answer(settings().getNewDevices()));
    }

    @Test
    public void anInstallWithSeveralCustomersCanOnlyClearIt() throws Exception {
        settings().updateNewDevices(newDevices(lobby));
        int other = DB.customer();
        try {
            assertFalse(((SettingsResource.NewDevices) settings().getNewDevices().getData()).available);
            assertEquals("ERROR error.permission.denied", answer(settings().updateNewDevices(newDevices(lobby))));
            assertEquals(lobby + " true", DB.text(SETTING));
            assertEquals("OK null", answer(settings().updateNewDevices(newDevices(null))));
            assertEquals("none false", DB.text(SETTING));
        } finally {
            DB.sql("DELETE FROM customers WHERE id = " + other);
        }
    }

    @Test
    public void aCodeWithoutAConfigurationNeedsOneForNewDevices() throws Exception {
        assertEquals("ERROR error.enrollment.no.default", answer(admin().mintToken(new AgentEnrollmentToken())));

        settings().updateNewDevices(newDevices(lobby));
        DB.sql("UPDATE settings SET createNewDevices = false WHERE customerId = " + CUSTOMER);
        assertEquals("ERROR error.enrollment.no.default", answer(admin().mintToken(new AgentEnrollmentToken())));

        DB.sql("UPDATE settings SET createNewDevices = true WHERE customerId = " + CUSTOMER);
        assertEquals(Response.ResponseStatus.OK, admin().mintToken(new AgentEnrollmentToken()).getStatus());
    }

    private void as(String... permissions) {
        SecurityContext.release();
        SecurityContext.init(Fakes.user(userId, CUSTOMER, permissions));
    }

    private static SettingsResource.NewDevices newDevices(Integer configurationId) {
        SettingsResource.NewDevices body = new SettingsResource.NewDevices();
        body.configurationId = configurationId;
        return body;
    }

    private static String answer(Response r) {
        return r.getStatus() + " " + r.getMessage();
    }

    private static SettingsResource settings() {
        return new SettingsResource(DB.get(CommonDAO.class), DB.get(UserRoleSettingsDAO.class),
                DB.get(UnsecureDAO.class), DB.get(ConfigurationDAO.class));
    }

    private static AgentAdminResource admin() {
        return new AgentAdminResource(DB.get(AgentEnrollmentTokenDAO.class), null, DB.get(UnsecureDAO.class),
                DB.get(DeviceDAO.class), null, null, null, null, null);
    }
}
