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
import com.hmdm.persistence.domain.Settings;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The configuration for new devices (GET and PUT /private/settings/newDevices) on real PostgreSQL, on an install with
 * one customer: set and cleared with no other setting changed, only to a configuration the user may use, only with the
 * settings permission, and only cleared once there are several customers; and a code made without a configuration is
 * refused while there is none. Clearing it while codes that name no configuration still work stops them, once asked.
 * The legacy POST /settings/misc can't turn it off while they work.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class NewDevicesSettingPgTest {

    private static final int CUSTOMER = 1;
    private static final String CODES = "ERROR error.enrollment.default.codes";
    private static final String SETTING = "SELECT coalesce(newDeviceConfigurationId::text, 'none') || ' '"
            + " || createNewDevices FROM settings WHERE customerId = " + CUSTOMER;

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("new_devices_it_");

    private int userId;
    private int lobby;

    @Before
    public void setUp() throws Exception {
        DB.sql("DELETE FROM settings WHERE customerId = " + CUSTOMER,
                "DELETE FROM agentEnrollmentToken WHERE customerId = " + CUSTOMER);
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

    @Test
    public void clearingItCountsTheCodesThatUseItAndStopsOnlyThoseOnceAsked() throws Exception {
        settings().updateNewDevices(newDevices(lobby));
        long until = System.currentTimeMillis() + 3_600_000L;
        int[] usingIt = {DB.code(CUSTOMER, null, 1, 0, until, null), DB.code(CUSTOMER, null, 3, 1, until, null)};
        int named = DB.code(CUSTOMER, lobby, 1, 0, until, null);
        int expired = DB.code(CUSTOMER, null, 1, 0, 1L, null);
        int usedUp = DB.code(CUSTOMER, null, 1, 1, until, null);
        int stopped = DB.code(CUSTOMER, null, 1, 0, until, 5L);

        Response refused = settings().updateNewDevices(newDevices(null));
        assertEquals(CODES, answer(refused));
        assertEquals("only live codes that name no configuration", 2, refused.getData());
        assertEquals("nothing changed", lobby + " true", DB.text(SETTING));
        assertEquals(1, DB.scalar("SELECT count(*) FROM agentEnrollmentToken WHERE revokedAt IS NOT NULL"));

        // Another admin makes one before this one confirms: it is stopped too
        int meanwhile = DB.code(CUSTOMER, null, 1, 0, until, null);
        assertEquals("OK null", answer(settings().updateNewDevices(clear(true))));
        assertEquals("none false", DB.text(SETTING));
        for (int code : new int[] {usingIt[0], usingIt[1], meanwhile}) {
            assertNotNull(DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = " + code));
        }
        for (int code : new int[] {named, expired, usedUp}) {
            assertNull(DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = " + code));
        }
        assertEquals("5", DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = " + stopped));
    }

    @Test
    public void withNoLiveCodeThatUsesItItClearsAtOnce() throws Exception {
        settings().updateNewDevices(newDevices(lobby));
        long until = System.currentTimeMillis() + 3_600_000L;
        int named = DB.code(CUSTOMER, lobby, 1, 0, until, null);
        DB.code(CUSTOMER, null, 1, 0, 1L, null);

        assertEquals("OK null", answer(settings().updateNewDevices(newDevices(null))));
        assertEquals("none false", DB.text(SETTING));
        assertNull(DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = " + named));
    }

    /** The legacy POST /settings/misc turns it off only as the PUT above clears it: not while codes use it. */
    @Test
    public void theLegacyMiscSaveDoesNotTurnItOffWhileCodesUseIt() throws Exception {
        settings().updateNewDevices(newDevices(lobby));
        int code = DB.code(CUSTOMER, null, 1, 0, System.currentTimeMillis() + 3_600_000L, null);

        Response off = settings().updateMiscSettings(misc(false, lobby));
        assertEquals(CODES, answer(off));
        assertEquals(1, off.getData());
        assertEquals(CODES, answer(settings().updateMiscSettings(misc(true, null))));
        assertEquals("nothing changed", lobby + " true", DB.text(SETTING));
        assertNull(DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = " + code));

        DB.sql("UPDATE agentEnrollmentToken SET revokedAt = 1 WHERE id = " + code);
        assertEquals("OK null", answer(settings().updateMiscSettings(misc(false, lobby))));
        assertEquals(lobby + " false", DB.text(SETTING));
    }

    /**
     * /misc saves every misc setting at once, so a legacy client changing another one sends new devices back as they
     * are. Already off, or with no configuration, they stay so and the save goes through: the codes from before, made
     * when it was on, already can't enroll.
     */
    @Test
    public void aLegacyMiscSaveThatKeepsItOffGoesThrough() throws Exception {
        int code = oldDefaultCode("createNewDevices = false");

        assertEquals("OK null", answer(settings().updateMiscSettings(misc(false, lobby))));
        assertEquals(lobby + " false", DB.text(SETTING));
        assertNull("the code is left as it was", DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = "
                + code));
    }

    @Test
    public void aLegacyMiscSaveThatKeepsNoConfigurationGoesThrough() throws Exception {
        int code = oldDefaultCode("createNewDevices = false, newDeviceConfigurationId = NULL");

        assertEquals("OK null", answer(settings().updateMiscSettings(misc(false, null))));
        assertEquals("none false", DB.text(SETTING));
        assertNull("the code is left as it was", DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = "
                + code));
    }

    /** A code is being made, its settings read, when another admin clears them: the clear waits, then counts it. */
    @Test
    public void aCodeBeingMadeWhenItIsClearedIsCounted() throws Exception {
        settings().updateNewDevices(newDevices(lobby));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection c = DB.connect(); Statement s = c.createStatement()) {
            c.setAutoCommit(false);
            s.execute("SELECT 1 FROM settings WHERE customerId = " + CUSTOMER + " FOR SHARE");  // as the mint does
            s.execute("INSERT INTO agentEnrollmentToken (token, customerId, createdAt, expiresAt) VALUES "
                    + "('being-made', " + CUSTOMER + ", 0, " + (System.currentTimeMillis() + 3_600_000L) + ")");
            Future<Response> cleared = pool.submit(asUser(() -> settings().updateNewDevices(newDevices(null))));
            DB.awaitLockWaits(1, cleared);
            c.commit();
            Response r = cleared.get(30, TimeUnit.SECONDS);
            assertEquals(CODES, answer(r));
            assertEquals(1, r.getData());
            assertEquals(lobby + " true", DB.text(SETTING));
        } finally {
            pool.shutdownNow();
        }
    }

    /** Another admin is clearing it when a code is made: the mint waits, then finds no configuration for new devices. */
    @Test
    public void aCodeMadeWhileItIsClearedIsRefused() throws Exception {
        settings().updateNewDevices(newDevices(lobby));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection c = DB.connect(); Statement s = c.createStatement()) {
            c.setAutoCommit(false);
            s.execute("SELECT 1 FROM settings WHERE customerId = " + CUSTOMER + " FOR UPDATE");  // as the clear does
            s.execute("UPDATE settings SET newDeviceConfigurationId = NULL, createNewDevices = false WHERE customerId = "
                    + CUSTOMER);
            Future<Response> minted = pool.submit(asUser(() -> admin().mintToken(new AgentEnrollmentToken())));
            DB.awaitLockWaits(1, minted);
            c.commit();
            assertEquals("ERROR error.enrollment.no.default", answer(minted.get(30, TimeUnit.SECONDS)));
            assertEquals(0, DB.scalar("SELECT count(*) FROM agentEnrollmentToken"));
        } finally {
            pool.shutdownNow();
        }
    }

    /** {@code call} as the test's user, on whichever thread runs it. */
    private <T> Callable<T> asUser(Callable<T> call) {
        return () -> {
            SecurityContext.init(Fakes.user(userId, CUSTOMER, "settings", "edit_devices"));
            try {
                return call.call();
            } finally {
                SecurityContext.release();
            }
        };
    }

    private static SettingsResource.NewDevices clear(boolean stopCodes) {
        SettingsResource.NewDevices body = newDevices(null);
        body.stopCodes = stopCodes;
        return body;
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

    /** A live code made without a configuration while Lobby was the default; then {@code set}, as /misc could. */
    private int oldDefaultCode(String set) throws Exception {
        settings().updateNewDevices(newDevices(lobby));
        int code = DB.code(CUSTOMER, null, 1, 0, System.currentTimeMillis() + 3_600_000L, null);
        DB.sql("UPDATE settings SET " + set + " WHERE customerId = " + CUSTOMER);
        return code;
    }

    private static Settings misc(boolean createNewDevices, Integer configurationId) {
        Settings misc = new Settings();
        misc.setCreateNewDevices(createNewDevices);
        misc.setNewDeviceConfigurationId(configurationId);
        return misc;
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
