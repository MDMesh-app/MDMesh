/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.guice.module;

import com.google.inject.CreationException;
import com.google.inject.Guice;
import com.hmdm.testsupport.PgDatabase;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** A server start's migrations next to what a killed server left, or a running one holds, on real PostgreSQL. */
public class LiquibaseModulePgTest {

    /** A changeSet that can run twice: taken out of Liquibase's table, it is a migration the next start has to do. */
    private static final String PENDING = "26.10.15-device_location-provider-plain";
    private static final String COUNT_PENDING = "SELECT count(*) FROM databasechangelog WHERE id = '" + PENDING + "'";
    private static final String COUNT_LOCKED = "SELECT count(*) FROM databasechangeloglock WHERE locked";

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("liquibase_start_");

    @Before
    public void aKilledServerLeftAMigrationAndTheLockRow() throws Exception {
        DB.sql("DELETE FROM databasechangelog WHERE id = '" + PENDING + "'",
                "UPDATE databasechangeloglock SET locked = true, lockgranted = now(), lockedby = 'killed (10.0.0.9)'");
        assertEquals(0, DB.scalar(COUNT_PENDING));
        assertEquals(1, DB.scalar(COUNT_LOCKED));
    }

    private static void start(long lockWaitMs) {
        LiquibaseModule module = new LiquibaseModule(PgDatabase.servletContext(DB.contextParams()));
        module.migrationLockWaitMs = lockWaitMs;
        module.retryPauseMs = 20;
        Guice.createInjector(module);
    }

    /** Without the fix Liquibase waits 5 minutes for the row and fails, at every start. */
    @Test(timeout = 60_000)
    public void aKilledServersLockRowDoesNotStopTheNextStart() throws Exception {
        start(10_000);
        assertEquals("the pending migration ran", 1, DB.scalar(COUNT_PENDING));
        assertEquals("the lock row is free", 0, DB.scalar(COUNT_LOCKED));
    }

    @Test(timeout = 60_000)
    public void aRunningServersMigrationIsWaitedFor() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection other = DB.connect(); Statement s = other.createStatement()) {
            s.execute("SELECT pg_advisory_lock(" + AbstractLiquibaseModule.MIGRATION_LOCK + ")");
            Future<?> second = pool.submit(() -> start(50_000));
            try {
                second.get(2, TimeUnit.SECONDS);
                fail("the second server must wait while the first migrates");
            } catch (TimeoutException expected) {
                // Still waiting.
            }
            assertEquals("the running server's lock row is left alone", 1, DB.scalar(COUNT_LOCKED));
            assertEquals(0, DB.scalar(COUNT_PENDING));

            // The first server ends, however it does: its connection is gone.
            other.close();
            second.get(30, TimeUnit.SECONDS);
            assertEquals(1, DB.scalar(COUNT_PENDING));
            assertEquals(0, DB.scalar(COUNT_LOCKED));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test(timeout = 60_000)
    public void theWaitForARunningServerIsBounded() throws Exception {
        try (Connection other = DB.connect(); Statement s = other.createStatement()) {
            s.execute("SELECT pg_advisory_lock(" + AbstractLiquibaseModule.MIGRATION_LOCK + ")");
            try {
                start(200);
                fail("the start must give up");
            } catch (CreationException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("Another server is still migrating the database"));
            }
            assertEquals("and leaves the running server's lock row alone", 1, DB.scalar(COUNT_LOCKED));
        }
    }
}
