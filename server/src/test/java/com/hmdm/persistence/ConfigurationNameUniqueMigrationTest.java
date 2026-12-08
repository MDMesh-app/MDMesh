/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.testsupport.PgDatabase;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.Connection;
import java.sql.SQLException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The 26.12.08-configuration-name-unique changeset on an install with configurations whose names differ only in case
 * or spaces at either end: the update stops, says which to rename, and leaves the database as it was (no index, and
 * none of the changesets after it); renamed, it migrates. The install is made by migrating, then rolling back this
 * changeset and the ones after it.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set (see AgentEnrollmentTransactionTest); with MDMESH_TEST_PG_REQUIRED it fails
 * without one.</p>
 */
public class ConfigurationNameUniqueMigrationTest {

    private static final String CHANGESET = "26.12.08-configuration-name-unique";
    private static final String INDEX = "SELECT count(*) FROM pg_indexes WHERE schemaname = current_schema()"
            + " AND indexname = 'configurations_customer_name_key'";
    private static final String FROM_CHANGESET = "SELECT count(*) FROM databasechangelog WHERE orderexecuted >="
            + " (SELECT orderexecuted FROM databasechangelog WHERE id = '" + CHANGESET + "')";

    private static final String RAN = "SELECT count(*) FROM databasechangelog";

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("cfgname_it_");

    @Test
    public void duplicateNamesStopTheUpdateUntilRenamed() throws Exception {
        int fromHere = DB.scalar(FROM_CHANGESET);
        assertTrue("the changeset ran", fromHere > 0);
        try (Connection c = DB.connect()) {
            new Liquibase("liquibase/db.changelog.xml", new ClassLoaderResourceAccessor(),
                    DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(c)))
                    .rollback(fromHere, "common,private");
        }
        assertEquals(0, DB.scalar(INDEX));

        int acme = DB.customer();
        int kiosk = DB.configuration(acme, "Kiosk");
        int kiosk2 = DB.configuration(acme, "kiosk ");
        for (int i = 0; i < 20; i++) {   // 21 clashes in all: the message lists 20
            DB.configuration(acme, "Lobby " + i);
            DB.configuration(acme, "LOBBY " + i);
        }
        // Not clashes: another customer, rows with no customer, a tab (only spaces are trimmed)
        DB.configuration(DB.customer(), "Kiosk");
        DB.sql("INSERT INTO configurations (name) VALUES ('Kiosk'), ('Kiosk')");
        DB.configuration(acme, "Kiosk\t");

        int ran = DB.scalar(RAN);
        try {
            DB.migrate();
            fail("the update must stop");
        } catch (Exception e) {
            String said = messages(e);
            assertTrue(said, said.contains("Configurations were not changed: some have the same name"));
            assertTrue(said, said.contains("#" + kiosk + " \"Kiosk\", #" + kiosk2 + " \"kiosk \""));
            assertTrue(said, said.contains("; and 1 more."));
        }
        assertEquals("no index", 0, DB.scalar(INDEX));
        assertEquals("none of the changesets from here ran", ran, DB.scalar(RAN));

        DB.sql("UPDATE configurations SET name = name || ' 2' WHERE id = " + kiosk2 + " OR name LIKE 'LOBBY %'");
        DB.migrate();
        assertEquals(fromHere, DB.scalar(FROM_CHANGESET));
        assertEquals(1, DB.scalar(INDEX));
        try {
            DB.configuration(acme, " KIOSK");
            fail("the index refuses a name that differs only in case and spaces");
        } catch (SQLException e) {
            assertEquals("23505", e.getSQLState());
        }
    }

    private static String messages(Throwable e) {
        StringBuilder all = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) all.append(t.getMessage()).append('\n');
        return all.toString();
    }
}
