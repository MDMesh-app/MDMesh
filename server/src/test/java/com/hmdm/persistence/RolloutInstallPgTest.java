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
        devices(customer, "ri-1", "ri-2", "ri-3", "ri-5");
        int beforeRollout = install("ri-1", AGENT, "delivered", SINCE - 100, SINCE - 99, null);
        int replaced = install("ri-1", AGENT, "expired", SINCE + 100, SINCE + 101, null);
        int open = install("ri-1", AGENT, "delivered", SINCE + 200, SINCE + 201, null);
        int queued = install("ri-1", AGENT, "pending", SINCE + 210, null, null);
        int failed = install("ri-1", AGENT, "failed", SINCE + 220, SINCE + 221, null);
        int otherApp = install("ri-1", OTHER, "delivered", SINCE + 200, SINCE + 201, null);
        int otherDevice = install("ri-2", AGENT, "delivered", SINCE + 200, SINCE + 201, null);
        // The newest on their devices, so only the reason or the missing delivery keeps them.
        int withReason = install("ri-5", AGENT, "expired", SINCE + 100, SINCE + 101, "not received by the device");
        int undelivered = install("ri-3", AGENT, "expired", SINCE + 200, null, null);

        RolloutDAO dao = DB.get(RolloutDAO.class);
        assertEquals(2, dao.completeOpenInstalls("ri-1", AGENT, SINCE, 5000, "agent reports version 2"));
        assertEquals(0, dao.completeOpenInstalls("ri-3", AGENT, SINCE, 5000, "agent reports version 2"));
        assertEquals(0, dao.completeOpenInstalls("ri-5", AGENT, SINCE, 5000, "agent reports version 2"));

        assertEquals("done|5000|agent reports version 2", row(open));
        assertEquals("done|5000|agent reports version 2", row(queued));
        for (int untouched : new int[]{beforeRollout, replaced, failed, otherApp, otherDevice, undelivered}) {
            assertEquals("command " + untouched, "-", row(untouched).split("\\|")[1]);   // completedAt not set
        }
        assertEquals("expired|-|not received by the device", row(withReason));
    }

    @Test
    public void theNewestInstallThatExpiredAfterReachingTheDeviceEndsAsDone() throws Exception {
        int customer = DB.customer();
        devices(customer, "ri-4");
        int lost = install("ri-4", AGENT, "expired", SINCE + 100, SINCE + 101, null);

        assertEquals(1, DB.get(RolloutDAO.class).completeOpenInstalls("ri-4", AGENT, SINCE, 5000,
                "agent reports version 2"));

        assertEquals("done|5000|agent reports version 2", row(lost));
    }

    private static void devices(int customer, String... numbers) throws SQLException {
        int configuration = DB.configuration(customer, "rollout");
        for (String number : numbers) {
            DB.sql("INSERT INTO devices (number, customerId, configurationId) VALUES ('" + number + "', " + customer
                    + ", " + configuration + ")");
        }
    }

    private static int install(String device, String payload, String status, long createdAt, Long deliveredAt,
                               String detail) throws SQLException {
        return DB.scalar("INSERT INTO agentCommand (deviceNumber, type, payload, status, createdAt, deliveredAt, detail) "
                + "VALUES ('" + device + "', 'app.install', '" + payload + "', '" + status + "', " + createdAt + ", "
                + deliveredAt + ", " + (detail == null ? "NULL" : "'" + detail + "'") + ") RETURNING id");
    }

    /** status|completedAt|detail, a missing value as '-'. */
    private static String row(int id) throws SQLException {
        return DB.text("SELECT status || '|' || COALESCE(completedAt::text, '-') || '|' || COALESCE(detail, '-') "
                + "FROM agentCommand WHERE id = " + id);
    }
}
