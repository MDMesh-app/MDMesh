/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.guice.module;

import com.google.inject.CreationException;
import com.google.inject.Guice;
import com.hmdm.testsupport.PgDatabase;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.servlet.ServletContext;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Logger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** What a server start does while the database can't be reached; {@link LiquibaseModulePgTest} has the rest. */
public class LiquibaseModuleStartTest {

    /** A PostgreSQL that refuses every connection with one SQL state. */
    private static final class RefusingDriver implements Driver {
        private String sqlState;
        private int attempts;

        @Override public boolean acceptsURL(String url) { return url.startsWith("jdbc:refusing:"); }
        @Override public Connection connect(String url, Properties info) throws SQLException {
            if (!acceptsURL(url)) {
                return null;
            }
            attempts++;
            throw new SQLException("refused", sqlState);
        }
        @Override public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }
        @Override public int getMajorVersion() { return 1; }
        @Override public int getMinorVersion() { return 0; }
        @Override public boolean jdbcCompliant() { return false; }
        @Override public Logger getParentLogger() { return Logger.getGlobal(); }
    }

    private final RefusingDriver database = new RefusingDriver();
    private ServletContext context;

    @Before
    public void setUp() throws SQLException {
        DriverManager.registerDriver(database);
        Map<String, String> params = new HashMap<>();
        params.put("JDBC.driver", "org.postgresql.Driver");
        params.put("JDBC.url", "jdbc:refusing:db");
        params.put("JDBC.username", "mdmesh");
        params.put("JDBC.password", "x");
        params.put("usage.scenario", "private");
        context = PgDatabase.servletContext(params);
    }

    @After
    public void tearDown() throws SQLException {
        DriverManager.deregisterDriver(database);
    }

    private LiquibaseModule module(long waitMs) {
        LiquibaseModule module = new LiquibaseModule(context);
        module.databaseWaitMs = waitMs;
        module.retryPauseMs = 10;
        return module;
    }

    private void startFails(LiquibaseModule... modules) {
        try {
            Guice.createInjector(modules);
        } catch (CreationException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("refused"));
            return;
        }
        fail("the start must fail without a database");
    }

    @Test(timeout = 30_000)
    public void aDatabaseThatIsNotReadyIsTriedAgainForABoundedTime() {
        for (String notReady : new String[]{"08001", "08006", "57P01", "57P02", "57P03", "53300"}) {
            database.sqlState = notReady;
            database.attempts = 0;
            setContextAfresh();
            startFails(module(100));
            assertTrue(notReady + ": " + database.attempts + " attempts", database.attempts > 1);
        }
    }

    @Test(timeout = 30_000)
    public void anErrorThatWaitingDoesNotFixFailsAtOnce() {
        for (String permanent : new String[]{"28P01", "3D000", null}) {
            database.sqlState = permanent;
            database.attempts = 0;
            setContextAfresh();
            startFails(module(60_000));
            assertEquals(permanent, 1, database.attempts);
        }
    }

    /** Guice configures the other modules after one failed: they share the wait, so a start can't take it many times. */
    @Test(timeout = 30_000)
    public void theModulesOfAStartShareOneWait() {
        database.sqlState = "57P03";
        startFails(module(100));
        database.attempts = 0;
        startFails(module(60_000), module(60_000));
        assertEquals("one attempt by each module", 2, database.attempts);
    }

    private void setContextAfresh() {
        try {
            tearDown();
            setUp();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
