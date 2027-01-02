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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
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
        /** The login timeout each attempt got, in seconds. */
        private final List<Integer> attempts = new ArrayList<>();
        /** Like a host that doesn't answer: an attempt takes all the time it may. */
        private boolean silent;

        @Override public boolean acceptsURL(String url) { return url.startsWith("jdbc:refusing:"); }
        @Override public Connection connect(String url, Properties info) throws SQLException {
            int seconds = Integer.parseInt(info.getProperty("loginTimeout", "0"));
            attempts.add(seconds);   // before the URL: DriverManager asks every driver at each attempt
            if (!acceptsURL(url)) {
                return null;
            }
            if (silent) {
                try {
                    Thread.sleep(seconds * 1000L);
                } catch (InterruptedException e) {
                    throw new SQLException(e);
                }
            }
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
        useContext("jdbc:refusing:db");
    }

    /** A new server start: nothing of the last one is left. */
    private void useContext(String url) {
        database.attempts.clear();
        Map<String, String> params = new HashMap<>();
        params.put("JDBC.driver", "org.postgresql.Driver");
        params.put("JDBC.url", url);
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

    private void startFails(String reason, LiquibaseModule... modules) {
        try {
            Guice.createInjector(modules);
        } catch (CreationException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(reason));
            return;
        }
        fail("the start must fail without a database");
    }

    @Test(timeout = 30_000)
    public void aDatabaseThatIsNotReadyIsTriedAgainForABoundedTime() {
        for (String notReady : new String[]{"08001", "08006", "57P01", "57P02", "57P03", "53300"}) {
            database.sqlState = notReady;
            useContext("jdbc:refusing:db");
            startFails("refused", module(100));
            assertTrue(notReady + ": " + database.attempts.size() + " attempts", database.attempts.size() > 1);
        }
    }

    @Test(timeout = 30_000)
    public void anErrorThatWaitingDoesNotFixFailsAtOnce() {
        for (String permanent : new String[]{"28P01", "3D000", null}) {
            database.sqlState = permanent;
            useContext("jdbc:refusing:db");
            startFails("refused", module(60_000));
            assertEquals(permanent, 1, database.attempts.size());
        }
    }

    /** DriverManager has the SQL state of a refused connection for it, 08001. */
    @Test(timeout = 30_000)
    public void aUrlNoDriverKnowsFailsAtOnce() {
        useContext("jdbc:postgreql://127.0.0.1:5432/mdmesh");
        startFails("No suitable driver", module(1_000));
        assertEquals("no attempt to connect", Collections.emptyList(), database.attempts);
    }

    /** Guice configures the other modules after one failed: they fail with it, so a start can't wait many times. */
    @Test(timeout = 30_000)
    public void theModulesOfAStartShareOneWait() {
        database.sqlState = "08001";
        database.silent = true;
        LiquibaseModule[] modules = new LiquibaseModule[10];
        Arrays.setAll(modules, i -> module(2_500));
        long start = System.nanoTime();
        startFails("refused", modules);
        long tookMs = (System.nanoTime() - start) / 1_000_000;

        // 2 s, which leaves less than a second for the last attempt; a second attempt has at least that.
        assertEquals("only the first module tried, within what was left", Arrays.asList(2, 1), database.attempts);
        assertTrue("took " + tookMs + " ms", tookMs < 10_000);
    }

    /** With an error that waiting doesn't fix, too. */
    @Test(timeout = 30_000)
    public void noModuleTriesAgainAfterOneFailed() {
        database.sqlState = "28P01";
        startFails("refused", module(60_000), module(60_000), module(60_000));
        assertEquals(1, database.attempts.size());
    }
}
