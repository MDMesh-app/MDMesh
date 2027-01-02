/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 * Modified by the MDMesh contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.guice.module;

import com.google.inject.AbstractModule;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.LiquibaseException;
import liquibase.lockservice.DatabaseChangeLogLock;
import liquibase.lockservice.LockService;
import liquibase.lockservice.LockServiceFactory;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.ResourceAccessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.ServletContext;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

/**
 * <p>An abstract module used for initializing or modifying the database based on the provided Liquibase change log.</p>
 *
 * @author isv
 */
public abstract class AbstractLiquibaseModule extends AbstractModule {

    /**
     * <p>The PostgreSQL advisory lock a server holds while it migrates the database ("MDMesh" in ASCII). PostgreSQL
     * frees it when the connection ends, however the server died.</p>
     */
    static final long MIGRATION_LOCK = 0x4D444D657368L;

    /** What is left of {@link #databaseWaitMs}, in nanoseconds: one wait for all modules of a start. */
    private static final String DATABASE_WAIT_LEFT = AbstractLiquibaseModule.class.getName() + ".databaseWaitLeft";

    /** The error that ended the start: Guice configures the other modules after one failed. */
    private static final String FAILURE = AbstractLiquibaseModule.class.getName() + ".failure";

    /**
     * SQL states, besides class 08 (no connection), of a PostgreSQL that is starting, stopping or full. Anything else,
     * such as a wrong password, doesn't get better by waiting.
     */
    private static final Set<String> NOT_READY = new HashSet<>(Arrays.asList("57P01", "57P02", "57P03", "53300"));

    /** How long a start waits for the database before it gives up. This and the next two are shorter in tests. */
    long databaseWaitMs = 60_000;

    /** How long a module waits for another server's migrations. */
    long migrationLockWaitMs = 300_000;

    /** The pause between two attempts at either. */
    long retryPauseMs = 2_000;

    /**
     * <p>A context for module usage.</p>
     */
    protected final ServletContext context;

    /**
     * <p>A logger to be use for logging the details on database initialization.</p>
     */
    protected final Logger log = LoggerFactory.getLogger(getClass());

    /**
     * <p>Constructs new <code>AbstractLiquibaseModule</code> instance for use in specified context.</p>
     *
     * @param context a context for module usage.
     */
    public AbstractLiquibaseModule(ServletContext context) {
        this.context = context;
    }

    /**
     * <p>Configures this module. Applies the recent changes from the {@link #getChangeLogResourcePath()} change log to
     * database. Once a module has failed, the ones after it fail with the same error at once: the start is over, and
     * each could wait for the database or for another server's migrations again.</p>
     */
    protected final void configure() {
        RuntimeException failure = (RuntimeException) this.context.getAttribute(FAILURE);
        if (failure != null) {
            throw failure;
        }
        try {
            migrate();
        } catch (RuntimeException e) {
            this.context.setAttribute(FAILURE, e);
            throw e;
        }
    }

    private void migrate() {
        try (Connection connection = this.getConnection()) {
            lockMigrations(connection);
            Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            clearStaleLock(database);
            Liquibase liquibase = new Liquibase(getChangeLogResourcePath(), getResourceAccessor(), database);
            String usageScenario = this.context.getInitParameter("usage.scenario");
            String contexts = getContexts(usageScenario);
            liquibase.update(contexts);
        } catch (LiquibaseException | SQLException e) {
            log.error(e.getMessage(), e);
            throw new RuntimeException(e);
        }
    }

    /**
     * <p>Gets the list of <code>Liquibaase</code> contexts to be applied based on specified usage scenario.</p>
     *
     * @param usageScenario  usage scenario.
     * @return a comma-separated list of <code>Liquibase</code> contexts to be applied.
     */
    protected String getContexts(String usageScenario) {
        if ("shared".equalsIgnoreCase(usageScenario)) {
            return "common,shared";
        } else if ("private".equalsIgnoreCase(usageScenario)) {
            return "common,private";
        } else {
            log.error("Usage scenario is not valid: {}", usageScenario);
            throw new RuntimeException("Invalid usage scenario specified: " + usageScenario);
        }
    }

    /**
     * <p>Gets the path to the DB change log to be used by this module.</p>
     *
     * <p>Plugins MUST override this method to provide the path to specific Db change log.</p>
     *
     * @return a path to resource with Db change log.
     */
    protected abstract String getChangeLogResourcePath();

    /**
     * <p>Gets the resource accessor to be uused for loading the change log file.</p>
     *
     * @return a resource accessor for change log file.
     */
    /**
     * <p>Resolves the change log from the web application class path. Every change log declares a
     * <code>logicalFilePath</code>, so the stored <code>DATABASECHANGELOG.FILENAME</code> is independent of
     * how the file was located.</p>
     */
    protected ResourceAccessor getResourceAccessor() {
        return new ClassLoaderResourceAccessor(getClass().getClassLoader());
    }

    /**
     * <p>Connects to target database using the parameters from the context. Waits up to {@link #databaseWaitMs} for a
     * PostgreSQL that isn't ready yet: after a host reboot it can start after the server, or still be recovering. Only
     * the time it takes to connect counts, so long migrations leave the modules after them their wait.</p>
     *
     * @return a connection to target database.
     */
    private Connection getConnection() {
        try {
            Class.forName(this.context.getInitParameter("JDBC.driver"));
            String url = this.context.getInitParameter("JDBC.url");
            DriverManager.getDriver(url);   // a URL no driver knows fails here, and not as a database that isn't ready
            Properties login = new Properties();
            login.setProperty("user", this.context.getInitParameter("JDBC.username"));
            login.setProperty("password", this.context.getInitParameter("JDBC.password"));
            Long waitLeft = (Long) this.context.getAttribute(DATABASE_WAIT_LEFT);
            long deadline = System.nanoTime() + (waitLeft == null ? databaseWaitMs * 1_000_000L : waitLeft);
            while (true) {
                // A host that doesn't answer can't hang an attempt, or the last one past the deadline.
                long seconds = (deadline - System.nanoTime()) / 1_000_000_000L;
                login.setProperty("loginTimeout", String.valueOf(Math.max(1, Math.min(10, seconds))));
                try {
                    Connection connection = DriverManager.getConnection(url, login);
                    this.context.setAttribute(DATABASE_WAIT_LEFT, deadline - System.nanoTime());
                    return connection;
                } catch (SQLException e) {
                    long left = deadline - System.nanoTime();
                    if (left <= retryPauseMs * 1_000_000L || !notReady(e)) {
                        throw e;
                    }
                    log.warn("The database is not ready yet, trying again for up to {} s: {}",
                            left / 1_000_000_000L + 1, e.getMessage());
                    Thread.sleep(retryPauseMs);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        } catch (Exception e) {
            log.error("Error during open JDBC connection", e);
            throw new RuntimeException(e);
        }
    }

    private static boolean notReady(SQLException e) {
        String state = e.getSQLState();
        return state != null && (state.startsWith("08") || NOT_READY.contains(state));
    }

    /**
     * <p>Takes {@link #MIGRATION_LOCK} for as long as the connection lives. It is the migrations' own connection on
     * purpose: while PostgreSQL still runs a dead server's last statement, the lock is still held.</p>
     */
    private void lockMigrations(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            // A server whose host went down can't close its connection: have PostgreSQL notice within about a minute.
            statement.execute("SET tcp_keepalives_idle = 30; SET tcp_keepalives_interval = 10; SET tcp_keepalives_count = 3");
            long deadline = System.nanoTime() + migrationLockWaitMs * 1_000_000L;
            boolean waiting = false;
            while (!tryLock(statement)) {
                if (System.nanoTime() - deadline >= 0) {
                    throw new SQLException("Another server is still migrating the database after "
                            + migrationLockWaitMs / 1000 + " s (it holds the advisory lock " + MIGRATION_LOCK + ")");
                }
                if (!waiting) {
                    log.warn("Another server is migrating the database: waiting up to {} s for it",
                            migrationLockWaitMs / 1000);
                    waiting = true;
                }
                Thread.sleep(retryPauseMs);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLException("Interrupted while waiting for another server's migrations", e);
        }
    }

    private static boolean tryLock(Statement statement) throws SQLException {
        try (ResultSet result = statement.executeQuery("SELECT pg_try_advisory_lock(" + MIGRATION_LOCK + ")")) {
            return result.next() && result.getBoolean(1);
        }
    }

    /**
     * <p>Clears a lock row (DATABASECHANGELOGLOCK) that a killed server left behind, which Liquibase would wait for and
     * then fail on at every start. Every server takes {@link #MIGRATION_LOCK} first, so while this one holds it no other
     * can own the row.</p>
     */
    private void clearStaleLock(Database database) throws LiquibaseException {
        LockService lockService = LockServiceFactory.getInstance().getLockService(database);
        DatabaseChangeLogLock[] stale = lockService.listLocks();
        if (stale.length == 0) {
            return;
        }
        for (DatabaseChangeLogLock lock : stale) {
            log.warn("Clearing the database migration lock a stopped server left behind: {}, since {}",
                    lock.getLockedBy(), lock.getLockGranted());
        }
        lockService.forceReleaseLock();
    }
}
