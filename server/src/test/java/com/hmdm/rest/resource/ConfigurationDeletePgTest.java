/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.hmdm.event.EventService;
import com.hmdm.notification.AgentWakeHub;
import com.hmdm.notification.PushService;
import com.hmdm.persistence.AgentEnrollmentDAO;
import com.hmdm.persistence.AgentEnrollmentTokenDAO;
import com.hmdm.persistence.ApplicationDAO;
import com.hmdm.persistence.ApplicationSettingDAO;
import com.hmdm.persistence.CommonDAO;
import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.ConfigurationFileDAO;
import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.UserDAO;
import com.hmdm.persistence.domain.AgentEnrollmentToken;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.ConfigurationUsage;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.rest.json.LookupItem;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Deleting a configuration on real PostgreSQL, on an install with several customers: refused while devices, the
 * configuration for new devices or enrollment codes that still work use it; the codes stopped on request; and, raced
 * by an enrollment, a bulk move, a new code, a copy or a customer delete, never a deadlock, a lost device or a
 * key error.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class ConfigurationDeletePgTest {

    private static final String DEVICES = "ERROR error.configuration.device.use";
    private static final String NEW_DEVICES = "ERROR error.configuration.new.device.default";
    private static final String CODES = "ERROR error.configuration.enrollment.codes";
    private static final String NOT_FOUND = "ERROR error.configuration.not.found";
    /** The advisory lock enrollment takes for the customer's device limit (CustomerDeviceLimit.LOCK_SQL). */
    private static final int DEVICE_LIMIT_LOCK = 1296321861;

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("config_delete_it_");

    private User user;
    private int customer;
    private int lobby;

    @Before
    public void setUp() throws Exception {
        DB.customer();   // a second customer: enrollment then counts against the device limit, under its lock
        customer = DB.customer();
        lobby = DB.configuration(customer, "Lobby");
        user = Fakes.user(DB.user(customer, PgDatabase.ORG_ADMIN, true), customer,
                "configurations", "copy_config", "edit_devices");
        SecurityContext.init(user);
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void devicesKeepItIncludingWipedOnes() throws Exception {
        int device = device("lobby-1", lobby);
        DB.sql("UPDATE devices SET wipedAt = 1 WHERE id = " + device);

        Response refused = configurations().removeConfiguration(lobby, false);

        assertEquals(DEVICES, answer(refused));
        ConfigurationUsage usage = (ConfigurationUsage) refused.getData();
        assertEquals(1, usage.getDevices());
        assertEquals(1, usage.getWiped());
        assertEquals(1, DB.scalar("SELECT count(*) FROM configurations WHERE id = " + lobby));
    }

    @Test
    public void theConfigurationForNewDevicesKeepsIt() throws Exception {
        DB.sql("INSERT INTO settings (customerId, newDeviceConfigurationId, createNewDevices) VALUES (" + customer
                + ", " + lobby + ", true)");

        assertEquals(NEW_DEVICES, answer(configurations().removeConfiguration(lobby, false)));
        assertEquals(true, ((ConfigurationUsage) configurations().getConfigurationUsage(lobby).getData())
                .isNewDevices());
    }

    @Test
    public void namedForNewDevicesWithCreatingThemOffItIsUnusedAndCleared() throws Exception {
        // As /settings/misc can leave it: Settings, Enroll and enrollment say there is no configuration for new devices
        DB.sql("INSERT INTO settings (customerId, newDeviceConfigurationId, createNewDevices) VALUES (" + customer
                + ", " + lobby + ", false)");
        assertEquals(false, ((ConfigurationUsage) configurations().getConfigurationUsage(lobby).getData())
                .isNewDevices());

        assertEquals("OK null", answer(configurations().removeConfiguration(lobby, false)));
        assertEquals("none false", DB.text("SELECT coalesce(newDeviceConfigurationId::text, 'none') || ' ' || "
                + "createNewDevices FROM settings WHERE customerId = " + customer));
    }

    @Test
    public void codesThatStillWorkKeepItUntilStopped() throws Exception {
        long until = System.currentTimeMillis() + 3_600_000L;
        int live = token(lobby, 2, 0, until, null);
        int usedUp = token(lobby, 1, 1, until, null);
        int expired = token(lobby, 1, 0, 1L, null);
        int stopped = token(lobby, 1, 0, until, 5L);

        Response refused = configurations().removeConfiguration(lobby, false);
        assertEquals(CODES, answer(refused));
        ConfigurationUsage usage = (ConfigurationUsage) refused.getData();
        assertEquals("only the live code counts", 1, usage.getCodes());
        assertEquals(Long.valueOf(until), usage.getCodesUntil());

        assertEquals("OK null", answer(configurations().removeConfiguration(lobby, true)));
        assertEquals(0, DB.scalar("SELECT count(*) FROM configurations WHERE id = " + lobby));
        assertNotNull(DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = " + live));
        for (int other : new int[] {usedUp, expired}) {
            assertNull(DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = " + other));
        }
        assertEquals("5", DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = " + stopped));
    }

    @Test
    public void aRefusedDeleteStopsNoCodes() throws Exception {
        int live = token(lobby, 1, 0, System.currentTimeMillis() + 3_600_000L, null);
        device("lobby-1", lobby);

        assertEquals(DEVICES, answer(configurations().removeConfiguration(lobby, true)));
        assertNull(DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = " + live));
    }

    @Test
    public void onlySomeoneWhoMayEnrollDevicesStopsCodes() throws Exception {
        int live = token(lobby, 1, 0, System.currentTimeMillis() + 3_600_000L, null);
        SecurityContext.release();
        SecurityContext.init(Fakes.user(user.getId(), customer, "configurations", "copy_config"));

        assertEquals("ERROR error.permission.denied", answer(configurations().removeConfiguration(lobby, true)));
        assertNull(DB.text("SELECT revokedAt FROM agentEnrollmentToken WHERE id = " + live));
        assertEquals(1, DB.scalar("SELECT count(*) FROM configurations WHERE id = " + lobby));
    }

    /**
     * An enrollment holds its code and is about to add the device when the delete, stopping the codes, starts: the
     * delete waits for the code, then sees the device. (Taking the configuration first deadlocked: the enrollment's new
     * device waits for the configuration, the delete for the code.)
     */
    @Test
    public void anEnrollmentUnderwayWinsOverADeleteThatStopsItsCode() throws Exception {
        int code = token(lobby, 1, 0, System.currentTimeMillis() + 3_600_000L, null);
        assertEquals(DEVICES, raceEnrollment(code, true, 0L));
    }

    /**
     * As above, without stopping codes, and the code expires while the enrollment holds it: the delete must still wait
     * for it, not count it as expired and delete the configuration under the device being added.
     */
    @Test
    public void anEnrollmentUnderwayWinsOverADeleteWhenItsCodeExpires() throws Exception {
        long expires = System.currentTimeMillis() + 1_500L;
        int code = token(lobby, 1, 0, expires, null);
        assertEquals(DEVICES, raceEnrollment(code, false, expires));
    }

    @Test
    public void aBulkMoveIntoADeletedConfigurationIsNotFound() throws Exception {
        int device = device("lobby-1", DB.configuration(customer, "Hall"));
        Device move = new Device();
        move.setIds(Collections.singletonList(device));
        move.setConfigurationId(lobby);

        assertEquals(NOT_FOUND, answer(DB.whileConfigurationIsDeleted(lobby, asUser(() -> devices().updateDevice(move)))));
    }

    @Test
    public void aSaveOfADeviceLeftOnADeletedConfigurationIsNotFoundAndChangesNothing() throws Exception {
        // As an earlier version left it: the key came later, NOT VALID, so the device still names the configuration
        int gone = DB.configuration(customer, "Gone");
        int stranded = device("stranded", gone);
        int front = DB.scalar("INSERT INTO groups (name, customerId) VALUES ('Front', " + customer + ") RETURNING id");
        DB.sql("ALTER TABLE devices DROP CONSTRAINT devices_configurationid_fkey",
                "DELETE FROM configurations WHERE id = " + gone,
                "ALTER TABLE devices ADD CONSTRAINT devices_configurationid_fkey FOREIGN KEY (configurationId) "
                        + "REFERENCES configurations (id) NOT VALID");
        Device save = new Device();
        save.setId(stranded);
        save.setNumber("stranded-" + customer);
        save.setDescription("edited");
        save.setConfigurationId(gone);
        save.setGroups(Collections.singletonList(new LookupItem(front, "Front")));

        String refused = answer(asUser(() -> devices().updateDevice(save)).call());
        assertEquals("its groups unchanged", 0, DB.scalar("SELECT count(*) FROM deviceGroups WHERE deviceId = "
                + stranded));
        assertEquals("null", DB.text("SELECT coalesce(description, 'null') FROM devices WHERE id = " + stranded));
        assertEquals(NOT_FOUND, refused);

        save.setConfigurationId(lobby);   // moved to a configuration, it saves
        assertEquals("OK null", answer(asUser(() -> devices().updateDevice(save)).call()));
        assertEquals(1, DB.scalar("SELECT count(*) FROM deviceGroups WHERE deviceId = " + stranded));
        assertEquals(lobby, DB.scalar("SELECT configurationId FROM devices WHERE id = " + stranded));
    }

    @Test
    public void aCodeForADeletedConfigurationIsNotFound() throws Exception {
        AgentEnrollmentToken body = new AgentEnrollmentToken();
        body.setConfigurationId(lobby);

        assertEquals(NOT_FOUND, answer(DB.whileConfigurationIsDeleted(lobby, asUser(() -> admin().mintToken(body)))));
        assertEquals(0, DB.scalar("SELECT count(*) FROM agentEnrollmentToken WHERE customerId = " + customer));
    }

    @Test
    public void aCopyOfAConfigurationDeletedMeanwhileIsNotFound() throws Exception {
        // Deleted between the copy's access check and its read of the source, as another admin's delete could
        ConfigurationDAO deletedOnLookup = new ConfigurationDAO(DB.get(ConfigurationMapper.class),
                DB.get(ApplicationMapper.class), DB.get(ApplicationSettingDAO.class),
                DB.get(ConfigurationFileDAO.class), "https://mdm.example.test", "/nonexistent-mdmesh-test-files",
                DB.get(EventService.class)) {
            @Override
            public Configuration getConfigurationByName(String name) {
                try {
                    DB.sql("DELETE FROM configurations WHERE id = " + lobby);
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
                return super.getConfigurationByName(name);
            }
        };
        Configuration copy = new Configuration();
        copy.setId(lobby);
        copy.setName("Lobby copy");

        assertEquals(NOT_FOUND, answer(new ConfigurationResource(deletedOnLookup, DB.get(ApplicationDAO.class),
                new PushService(null, null, null, null, false), DB.get(CustomerDAO.class), DB.get(UserDAO.class),
                "https://mdm.example.test", Fakes.noExtensionPoints()).copyConfiguration(copy)));
    }

    @Test
    public void aCustomerWithAConfigurationForNewDevicesCanBeDeleted() throws Exception {
        DB.sql("INSERT INTO settings (customerId, newDeviceConfigurationId, createNewDevices) VALUES (" + customer
                + ", " + lobby + ", true)");
        device("lobby-1", lobby);

        DB.sql("DELETE FROM customers WHERE id = " + customer);   // as CustomerMapper.delete
        assertEquals(0, DB.scalar("SELECT count(*) FROM configurations WHERE id = " + lobby));
    }

    /**
     * Enrolls with {@code code} into the configuration, paused (by the customer's device-limit lock) once it holds the
     * code, and deletes the configuration meanwhile; the enrollment must create its device.
     *
     * @return the delete's answer
     */
    private String raceEnrollment(int code, boolean stopCodes, long expires) throws Exception {
        AgentEnrollmentDAO enrollments = DB.get(AgentEnrollmentDAO.class);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Connection pause = DB.connect(); Statement s = pause.createStatement()) {
            pause.setAutoCommit(false);
            s.execute("SELECT pg_advisory_xact_lock(" + DEVICE_LIMIT_LOCK + ", " + customer + ")");
            Future<AgentEnrollmentDAO.Outcome> enrolled = pool.submit(() ->
                    enrollments.enroll(code, customer, lobby, "enrolled-" + customer, "{}", null, null, false));
            DB.awaitLockWaits(1, enrolled);
            while (System.currentTimeMillis() <= expires) {
                Thread.sleep(50);
            }
            Future<Response> deleted = pool.submit(asUser(() -> configurations().removeConfiguration(lobby, stopCodes)));
            DB.awaitLockWaits(2, deleted);
            pause.commit();

            assertEquals(AgentEnrollmentDAO.Outcome.Kind.CREATED, enrolled.get(30, TimeUnit.SECONDS).kind);
            assertEquals(lobby, DB.scalar("SELECT configurationId FROM devices WHERE number = 'enrolled-" + customer
                    + "'"));
            return answer(deleted.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    /** {@code call} as the test's user, on whichever thread runs it. */
    private <T> Callable<T> asUser(Callable<T> call) {
        return () -> {
            SecurityContext.init(user);
            try {
                return call.call();
            } finally {
                SecurityContext.release();
            }
        };
    }

    /** A device of the test's customer; numbers are unique across customers, so the customer's id ends it. */
    private int device(String number, int configurationId) throws Exception {
        return DB.scalar("INSERT INTO devices (number, customerId, configurationId, lastUpdate) VALUES ('" + number
                + "-" + customer + "', " + customer + ", " + configurationId + ", 0) RETURNING id");
    }

    private int token(int configurationId, int maxUses, int useCount, long expiresAt, Long revokedAt) throws Exception {
        return DB.code(customer, configurationId, maxUses, useCount, expiresAt, revokedAt);
    }

    private static String answer(Response r) {
        return r.getStatus() + " " + r.getMessage();
    }

    private static ConfigurationResource configurations() {
        return new ConfigurationResource(DB.get(ConfigurationDAO.class), DB.get(ApplicationDAO.class),
                new PushService(null, null, null, null, false), DB.get(CustomerDAO.class), DB.get(UserDAO.class),
                "https://mdm.example.test", Fakes.noExtensionPoints());
    }

    private static DeviceResource devices() {
        return new DeviceResource(DB.get(DeviceDAO.class), DB.get(ConfigurationDAO.class),
                new PushService(null, null, null, null, false), null, DB.get(CommonDAO.class),
                DB.get(UnsecureDAO.class), new AgentWakeHub(null));   // no agent connected: wakes no one
    }

    private static AgentAdminResource admin() {
        return new AgentAdminResource(DB.get(AgentEnrollmentTokenDAO.class), null, DB.get(UnsecureDAO.class),
                DB.get(DeviceDAO.class), null, null, null, null, null);
    }
}
