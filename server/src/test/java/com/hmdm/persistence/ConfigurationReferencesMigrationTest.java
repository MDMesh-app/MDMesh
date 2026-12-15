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
import static org.junit.Assert.fail;

/**
 * The 26.12.15-configuration-references changeset on an install an earlier version left with a device on a deleted
 * configuration and configurations for new devices that are gone or another customer's: the device stays and still
 * saves, those settings are cleared, and from then on no write can name a configuration that is gone. The install is
 * made by migrating, then rolling back this changeset and the ones after it.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class ConfigurationReferencesMigrationTest {

    private static final String CHANGESET = "26.12.15-configuration-references";
    private static final String FROM_CHANGESET = "SELECT count(*) FROM databasechangelog WHERE orderexecuted >="
            + " (SELECT orderexecuted FROM databasechangelog WHERE id = '" + CHANGESET + "')";

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("config_refs_it_");

    @Test
    public void strandedDevicesStayAndUnusableDefaultsAreCleared() throws Exception {
        int fromHere = DB.scalar(FROM_CHANGESET);
        try (Connection c = DB.connect()) {
            new Liquibase("liquibase/db.changelog.xml", new ClassLoaderResourceAccessor(),
                    DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(c)))
                    .rollback(fromHere, "common,private");
        }
        int acme = DB.customer();
        int other = DB.customer();
        int gone = DB.configuration(acme, "Gone");
        int kept = DB.configuration(acme, "Kept");
        int stranded = DB.scalar("INSERT INTO devices (number, customerId, configurationId, lastUpdate) VALUES "
                + "('stranded', " + acme + ", " + gone + ", 0) RETURNING id");
        int third = DB.customer();
        int own = DB.configuration(third, "Own");
        DB.sql("INSERT INTO settings (customerId, newDeviceConfigurationId) VALUES (" + acme + ", " + gone + "), ("
                + other + ", " + kept + "), (" + third + ", " + own + ")",
                "DELETE FROM configurations WHERE id = " + gone);

        DB.migrate();

        assertEquals(gone, DB.scalar("SELECT configurationId FROM devices WHERE id = " + stranded));
        DB.sql("UPDATE devices SET description = 'still saves' WHERE id = " + stranded);
        assertEquals("gone, another customer's, own", "none none " + own, DB.text("SELECT string_agg("
                + "coalesce(newDeviceConfigurationId::text, 'none'), ' ' ORDER BY customerId) FROM settings WHERE "
                + "customerId IN (" + acme + ", " + other + ", " + third + ")"));
        assertEquals("the names the server reads refusals by", "agentenrollmenttoken_configurationid_fkey true, "
                        + "devices_configurationid_fkey false, settings_newdeviceconfigurationid_fkey true",
                DB.text("SELECT string_agg(conname || ' ' || convalidated, ', ' ORDER BY conrelid::regclass::text) "
                        + "FROM pg_constraint WHERE contype = 'f' AND confrelid = 'configurations'::regclass AND "
                        + "conname IN ('devices_configurationid_fkey', 'settings_newdeviceconfigurationid_fkey', "
                        + "'agentenrollmenttoken_configurationid_fkey')"));
        // A stranded device keeps its configuration (its key is unchanged, so not checked); no other device gets it
        refused("INSERT INTO devices (number, customerId, configurationId, lastUpdate) VALUES ('new', " + acme + ", "
                + gone + ", 0)");
        refused("UPDATE settings SET newDeviceConfigurationId = " + gone + " WHERE customerId = " + acme);
    }

    private static void refused(String sql) throws Exception {
        try {
            DB.sql(sql);
            fail("refused: " + sql);
        } catch (SQLException e) {
            assertEquals(sql, SqlErrors.FOREIGN_KEY_VIOLATION, e.getSQLState());
        }
    }
}
