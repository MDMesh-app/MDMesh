/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.testsupport.PgDatabase;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.SQLException;

import static org.junit.Assert.assertEquals;

/**
 * Ending a rollout's install once the device reports the target version, on real PostgreSQL
 * ({@link RolloutInstallSqlTest} pins the statement). Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).
 */
public class RolloutInstallPgTest {

    private static final String AGENT = "{\"url\":\"https://mdm.example.test/files/agent.apk\",\"version\":\"2\"}";
    private static final String OTHER = "{\"url\":\"https://mdm.example.test/files/other.apk\",\"version\":\"1\"}";
    private static final long SINCE = 1000;

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("rollout_it_");

    @Test
    public void onlyTheRolloutsOpenOrLostInstallsOnTheDeviceEndAsDone() throws Exception {
        int customer = DB.customer();
        int legacyCustomer = DB.customer();
        int otherCustomer = DB.customer();
        devices(customer, "ri-1", "ri-2", "ri-3", "ri-5", "ri-manual");
        devices(legacyCustomer, "ri-legacy");
        devices(otherCustomer, "ri-other-cust");
        int rollout = rollout(customer, "done");
        int otherRollout = rollout(customer, "canary");
        int legacyRollout = rollout(legacyCustomer, "fleet");

        int beforeRollout = install("ri-1", AGENT, "delivered", SINCE - 100, SINCE - 99, null, rollout);
        int replaced = install("ri-1", AGENT, "expired", SINCE + 100, SINCE + 101, null, rollout);
        int open = install("ri-1", AGENT, "delivered", SINCE + 200, SINCE + 201, null, rollout);
        int queued = install("ri-1", AGENT, "pending", SINCE + 210, null, null, rollout);
        int failed = install("ri-1", AGENT, "failed", SINCE + 220, SINCE + 221, null, rollout);
        int otherApp = install("ri-1", OTHER, "delivered", SINCE + 200, SINCE + 201, null, rollout);
        int otherRolloutCmd = install("ri-1", AGENT, "pending", SINCE + 230, null, null, otherRollout);
        int otherDevice = install("ri-2", AGENT, "delivered", SINCE + 200, SINCE + 201, null, rollout);
        int otherCustomerCmd = install("ri-other-cust", AGENT, "delivered", SINCE + 200, SINCE + 201, null, null);
        // Post-migration rollout (has tagged rows) never touches an untagged manual install.
        int manualUntagged = install("ri-manual", AGENT, "pending", SINCE + 200, null, null, null);
        // Pre-migration untagged rollout (0 tagged rows, active) still closes its delivered command.
        int legacyUntagged = install("ri-legacy", AGENT, "delivered", SINCE + 200, SINCE + 201, null, null);
        // The newest on their devices, so only the reason or the missing delivery keeps them.
        int withReason = install("ri-5", AGENT, "expired", SINCE + 100, SINCE + 101, "not received by the device", rollout);
        int undelivered = install("ri-3", AGENT, "expired", SINCE + 200, null, null, rollout);

        RolloutDAO dao = DB.get(RolloutDAO.class);
        assertEquals(2, dao.completeOpenInstalls(rollout, customer, "ri-1", AGENT, SINCE, 5000, "agent reports version 2"));
        assertEquals(0, dao.completeOpenInstalls(rollout, customer, "ri-manual", AGENT, SINCE, 5000, "agent reports version 2"));
        assertEquals(1, dao.completeOpenInstalls(legacyRollout, legacyCustomer, "ri-legacy", AGENT, SINCE, 5000, "agent reports version 2"));
        assertEquals(0, dao.completeOpenInstalls(rollout, customer, "ri-3", AGENT, SINCE, 5000, "agent reports version 2"));
        assertEquals(0, dao.completeOpenInstalls(rollout, customer, "ri-5", AGENT, SINCE, 5000, "agent reports version 2"));
        assertEquals(0, dao.completeOpenInstalls(rollout, customer, "ri-other-cust", AGENT, SINCE, 5000, "agent reports version 2"));
        assertEquals(0, dao.completeOpenInstalls(legacyRollout, legacyCustomer, "ri-other-cust", AGENT, SINCE, 5000, "agent reports version 2"));

        assertEquals("done|5000|agent reports version 2", row(open));
        assertEquals("done|5000|agent reports version 2", row(queued));
        assertEquals("done|5000|agent reports version 2", row(legacyUntagged));
        for (int untouched : new int[]{beforeRollout, replaced, failed, otherApp, otherRolloutCmd, otherDevice,
                otherCustomerCmd, manualUntagged, undelivered}) {
            assertEquals("command " + untouched, "-", row(untouched).split("\\|")[1]);   // completedAt not set
        }
        assertEquals("expired|-|not received by the device", row(withReason));
    }

    @Test
    public void theNewestInstallThatExpiredAfterReachingTheDeviceEndsAsDone() throws Exception {
        int customer = DB.customer();
        devices(customer, "ri-4");
        int rollout = rollout(customer, "done");
        int lost = install("ri-4", AGENT, "expired", SINCE + 100, SINCE + 101, null, rollout);

        assertEquals(1, DB.get(RolloutDAO.class).completeOpenInstalls(rollout, customer, "ri-4", AGENT, SINCE, 5000,
                "agent reports version 2"));

        assertEquals("done|5000|agent reports version 2", row(lost));
    }

    private static int rollout(int customer, String stage) throws SQLException {
        return DB.scalar("INSERT INTO agentRollout (customerId, targetVersion, packageName, apkUrl, stage, createdAt, updatedAt) "
                + "VALUES (" + customer + ", '2', 'com.mdmesh.agent', 'https://mdm.example.test/files/agent.apk', '"
                + stage + "', " + SINCE + ", " + SINCE + ") RETURNING id");
    }

    private static void devices(int customer, String... numbers) throws SQLException {
        int configuration = DB.configuration(customer, "rollout");
        for (String number : numbers) {
            DB.sql("INSERT INTO devices (number, customerId, configurationId) VALUES ('" + number + "', " + customer
                    + ", " + configuration + ")");
        }
    }

    private static int install(String device, String payload, String status, long createdAt, Long deliveredAt,
                               String detail, Integer rolloutId) throws SQLException {
        return DB.scalar("INSERT INTO agentCommand (deviceNumber, type, payload, status, createdAt, deliveredAt, detail, rolloutId) "
                + "VALUES ('" + device + "', 'app.install', '" + payload + "', '" + status + "', " + createdAt + ", "
                + deliveredAt + ", " + (detail == null ? "NULL" : "'" + detail + "'") + ", "
                + (rolloutId == null ? "NULL" : rolloutId) + ") RETURNING id");
    }

    /** status|completedAt|detail, a missing value as '-'. */
    private static String row(int id) throws SQLException {
        return DB.text("SELECT status || '|' || COALESCE(completedAt::text, '-') || '|' || COALESCE(detail, '-') "
                + "FROM agentCommand WHERE id = " + id);
    }
}
