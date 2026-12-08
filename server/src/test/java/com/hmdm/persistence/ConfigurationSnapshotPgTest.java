/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.persistence.domain.Application;
import com.hmdm.testsupport.PgDatabase;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.SQLException;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * What a check-in reads to build a device's config.apply, on real PostgreSQL: the configuration and its apps in one
 * snapshot ({@link UnsecureDAO#inOneSnapshot}), and a queued config.apply brought up to date only while it is pending
 * ({@link AgentCommandDAO#refreshPending}).
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class ConfigurationSnapshotPgTest {

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("snapshot_it_");

    private int customer;
    private int configuration;

    @Before
    public void setUp() throws Exception {
        customer = DB.customer();
        configuration = DB.configuration(customer, "kiosk");
    }

    @Test
    public void aSaveThatCommitsBetweenTheReadsIsSeenByNoneOfThem() throws Exception {
        UnsecureDAO dao = DB.get(UnsecureDAO.class);
        int app = DB.scalar("INSERT INTO applications (pkg, name, customerId) VALUES ('com.example.b', 'b', " + customer
                + ") RETURNING id");
        int version = DB.scalar("INSERT INTO applicationVersions (applicationId, version) VALUES (" + app
                + ", '1.0') RETURNING id");

        List<Application> apps = dao.inOneSnapshot(() -> {
            assertEquals("kiosk", dao.getConfigurationById(configuration).getName());
            // The console saves the configuration with a new app, from another connection, and commits.
            save("UPDATE configurations SET name = 'kiosk b' WHERE id = " + configuration,
                    "INSERT INTO configurationApplications (configurationId, applicationId, applicationVersionId, "
                            + "action) VALUES (" + configuration + ", " + app + ", " + version + ", 1)");
            return dao.getPlainConfigurationAppsOptimized(configuration);
        });

        assertEquals("the apps as they were with the configuration read first", 0, apps.size());
        assertEquals("committed: the next read sees it", 1,
                dao.getPlainConfigurationAppsOptimized(configuration).size());
    }

    @Test
    public void onlyAPendingCommandIsBroughtUpToDate() throws Exception {
        AgentCommandDAO dao = DB.get(AgentCommandDAO.class);
        DB.sql("INSERT INTO devices (number, customerId, configurationId, lastUpdate) VALUES ('d1', " + customer + ", "
                + configuration + ", 0)");
        int pending = DB.scalar("INSERT INTO agentCommand (deviceNumber, type, payload, status, createdAt) VALUES ("
                + "'d1', 'config.apply', '{\"revision\":\"a\"}', 'pending', 0) RETURNING id");

        assertTrue(dao.refreshPending("d1", "config.apply", "{\"revision\":\"b\"}"));
        assertEquals("{\"revision\":\"b\"}", payload(pending));
        assertFalse("already this payload", dao.refreshPending("d1", "config.apply", "{\"revision\":\"b\"}"));

        DB.sql("UPDATE agentCommand SET status = 'delivered' WHERE id = " + pending);
        assertFalse("delivered: the device may be applying it",
                dao.refreshPending("d1", "config.apply", "{\"revision\":\"c\"}"));
        assertEquals("{\"revision\":\"b\"}", payload(pending));
    }

    private static String payload(int id) throws SQLException {
        return DB.text("SELECT payload FROM agentCommand WHERE id = " + id);
    }

    private static void save(String... statements) {
        try {
            DB.sql(statements);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
