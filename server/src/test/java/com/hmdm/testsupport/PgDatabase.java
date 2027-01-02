/*
 * MDMesh: fork of Headwind MDM. Apache-2.0.
 */
package com.hmdm.testsupport;

import com.google.inject.AbstractModule;
import com.google.inject.Guice;
import com.google.inject.Injector;
import com.google.inject.name.Names;
import com.hmdm.guice.module.PersistenceModule;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.Assume;
import org.junit.rules.ExternalResource;

import javax.servlet.ServletContext;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.fail;

/**
 * A class rule: the server's schema and persistence on real PostgreSQL, in a schema of its own, dropped afterwards.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set (see AgentEnrollmentTransactionTest); with MDMESH_TEST_PG_REQUIRED it fails
 * without one.</p>
 */
public class PgDatabase extends ExternalResource {

    private static final String URL = System.getenv("MDMESH_TEST_PG_URL");
    private static final String USER = System.getenv("MDMESH_TEST_PG_USER");
    private static final String PASSWORD = System.getenv("MDMESH_TEST_PG_PASSWORD");
    public static final int ORG_ADMIN = 2;

    private final String prefix;
    private String schema;
    private String url;
    private Injector injector;

    public PgDatabase(String schemaPrefix) {
        this.prefix = schemaPrefix;
    }

    @Override
    protected void before() throws Throwable {
        boolean configured = URL != null && !URL.isEmpty();
        if (!configured && "true".equals(System.getenv("MDMESH_TEST_PG_REQUIRED"))) {
            fail("MDMESH_TEST_PG_REQUIRED is set but MDMESH_TEST_PG_URL is not: CI must run this test, not skip it");
        }
        Assume.assumeTrue("set MDMESH_TEST_PG_URL to run against PostgreSQL", configured);
        String name = prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection c = DriverManager.getConnection(URL, user(), password()); Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA " + name);
        }
        schema = name;
        url = URL + (URL.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        // ExternalResource doesn't run after() when before() fails.
        try {
            migrate();
        } catch (Throwable t) {
            after();
            throw t;
        }
    }

    /** Runs the changelog: what a server start does. */
    public void migrate() throws Exception {
        try (Connection c = connect()) {
            Database db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(c));
            new Liquibase("liquibase/db.changelog.xml", new ClassLoaderResourceAccessor(), db).update("common,private");
        }
        injector = Guice.createInjector(new PersistenceModule(servletContext(contextParams())), new AbstractModule() {
            @Override
            protected void configure() {
                Properties props = new Properties();
                props.setProperty("files.directory", "/nonexistent-mdmesh-test-files");
                props.setProperty("role.orgadmin.id", String.valueOf(ORG_ADMIN));
                props.setProperty("launcher.package", "com.hmdm.launcher");
                props.setProperty("device.fast.search.chars", "5");
                props.setProperty("aapt.command", "aapt");
                props.setProperty("apk.trusted.url", "");
                props.setProperty("base.url", "https://mdm.example.test");
                props.setProperty("hash.secret", "test-hash-secret");
                Names.bindProperties(binder(), props);
            }
        });
    }

    @Override
    protected void after() {
        if (schema == null) return;
        try (Connection c = DriverManager.getConnection(URL, user(), password()); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA " + schema + " CASCADE");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public <T> T get(Class<T> type) {
        return injector.getInstance(type);
    }

    /** The context parameters of a server that runs on this database. */
    public Map<String, String> contextParams() {
        Map<String, String> params = new HashMap<>();
        params.put("JDBC.driver", "org.postgresql.Driver");
        params.put("JDBC.url", url);
        params.put("JDBC.username", user());
        params.put("JDBC.password", password());
        params.put("usage.scenario", "private");
        return params;
    }

    public Connection connect() throws SQLException {
        return DriverManager.getConnection(url, user(), password());
    }

    public void sql(String... statements) throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            for (String statement : statements) {
                s.execute(statement);
            }
        }
    }

    public int scalar(String query) throws SQLException {
        return Integer.parseInt(text(query));
    }

    public String text(String query) throws SQLException {
        try (Connection c = connect()) {
            return text(c, query);
        }
    }

    private static String text(Connection c, String query) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(query)) {
            r.next();
            return r.getString(1);
        }
    }

    public int customer() throws SQLException {
        String name = "c" + UUID.randomUUID().toString().substring(0, 8);
        return scalar("INSERT INTO customers (name, filesDir, prefix) VALUES ('" + name + "', '" + name + "', '"
                + name + "') RETURNING id");
    }

    public int configuration(int customerId, String name) throws SQLException {
        return scalar("INSERT INTO configurations (name, customerId) VALUES ('" + name + "', " + customerId
                + ") RETURNING id");
    }

    /** An enrollment code of the customer; a null configuration uses the one for new devices. */
    public int code(int customerId, Integer configurationId, int maxUses, int useCount, long expiresAt, Long revokedAt)
            throws SQLException {
        return scalar("INSERT INTO agentEnrollmentToken (token, customerId, used, createdAt, expiresAt, "
                + "configurationId, maxUses, useCount, revokedAt) VALUES (md5(random()::text), " + customerId + ", "
                + (useCount >= maxUses) + ", 0, " + expiresAt + ", " + configurationId + ", " + maxUses + ", "
                + useCount + ", " + revokedAt + ") RETURNING id");
    }

    /** A user who may use every configuration, and every device or none. */
    public int user(int customerId, int roleId, boolean allDevices) throws SQLException {
        String login = "u" + UUID.randomUUID().toString().substring(0, 8);
        return scalar("INSERT INTO users (login, email, name, password, customerId, userRoleId, allDevicesAvailable, "
                + "allConfigAvailable) VALUES ('" + login + "', '" + login + "@example.test', '" + login + "', 'x', "
                + customerId + ", " + roleId + ", " + allDevices + ", true) RETURNING id");
    }

    /**
     * Runs {@code write} while another transaction deletes the configuration: it holds the configuration's row lock
     * (as ConfigurationDAO.removeConfigurationById does), waits until {@code write} waits on it, then deletes it and
     * commits. A write that references the configuration therefore finds it gone.
     */
    public <T> T whileConfigurationIsDeleted(int configurationId, Callable<T> write) throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection c = connect(); Statement s = c.createStatement()) {
            c.setAutoCommit(false);
            s.execute("SELECT id FROM configurations WHERE id = " + configurationId + " FOR UPDATE");
            Future<T> written = pool.submit(write);
            awaitLockWaits(1, written);
            s.execute("DELETE FROM configurations WHERE id = " + configurationId);
            c.commit();
            return written.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    /** Waits until {@code count} statements wait for a lock, or {@code until} is done; fails after 10 seconds. */
    public void awaitLockWaits(int count, Future<?> until) throws Exception {
        try (Connection c = connect()) {
            awaitLockWaits(c, count, until);
        }
    }

    /** As {@link #awaitLockWaits(int, Future)}, asking through {@code c}. */
    public static void awaitLockWaits(Connection c, int count, Future<?> until) throws Exception {
        String waiting = "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = "
                + "current_database()";
        long deadline = System.currentTimeMillis() + 10_000L;
        while (Integer.parseInt(text(c, waiting)) < count && !until.isDone()) {
            if (System.currentTimeMillis() > deadline) {
                fail(count + " statements did not wait for a lock within 10 seconds");
            }
            Thread.sleep(20);
        }
    }

    /** A servlet context with those parameters, and attributes. */
    public static ServletContext servletContext(Map<String, String> params) {
        Map<String, Object> attributes = new HashMap<>();
        return (ServletContext) Proxy.newProxyInstance(ServletContext.class.getClassLoader(),
                new Class<?>[]{ServletContext.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getInitParameterNames": return Collections.enumeration(params.keySet());
                        case "getInitParameter": return params.get((String) args[0]);
                        case "getAttribute": return attributes.get((String) args[0]);
                        case "setAttribute": return attributes.put((String) args[0], args[1]);
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private static String user() {
        return USER == null ? "postgres" : USER;
    }

    private static String password() {
        return PASSWORD == null ? "" : PASSWORD;
    }
}
