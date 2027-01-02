/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationVersion;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.User;
import com.hmdm.rest.json.ApplicationConfigurationLink;
import com.hmdm.rest.json.LinkConfigurationsToAppRequest;
import com.hmdm.rest.json.LinkConfigurationsToAppVersionRequest;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;

/**
 * Concurrent writers of a configuration and its app links on real PostgreSQL: each takes the configuration rows before
 * the links, so a save and an upgrade, an unlink or a new version wait for each other instead of deadlocking.
 *
 * <p>The interleaving is forced, not hoped for: a third transaction holds the configuration row until both writers wait
 * on a lock. A writer that changed links first holds them by then, and PostgreSQL ends one of the two (40P01).</p>
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class ConfigurationLockOrderPgTest {

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("lock_order_it_");

    private ConfigurationDAO configurations;
    private ApplicationDAO applications;
    private int customer;
    private User user;
    private int app, v1, v2;

    @Before
    public void setUp() throws Exception {
        configurations = DB.get(ConfigurationDAO.class);
        applications = DB.get(ApplicationDAO.class);
        customer = DB.customer();
        user = Fakes.user(DB.user(customer, PgDatabase.ORG_ADMIN, true), customer,
                "configurations", "add_config", "edit_applications", "edit_application_versions");
        app = app("com.example.scanner");
        v1 = version(app, "1.0");
        v2 = version(app, "2.0");
        DB.sql("UPDATE applications SET latestVersion = " + v2 + " WHERE id = " + app);
    }

    @Test
    public void aSaveAndAnUpgradeOfItsApp() throws Exception {
        int id = configuration("upgrade", app, v1);

        inOrder(id, save(id, Collections.singletonList(sent(app, v1))), () -> {
            configurations.upgradeConfigurationApplication(id, app);
            return null;
        });

        assertEquals("the upgrade came last", String.valueOf(v2), links(id));
        assertEquals("one version for each change", 3, version(id));
    }

    @Test
    public void aSaveAndUnlinkingTheApplication() throws Exception {
        int id = configuration("app-unlink", app, v1);
        DB.sql("UPDATE configurations SET autoUpdate = true WHERE id = " + id);
        ApplicationConfigurationLink unlink = new ApplicationConfigurationLink();
        unlink.setId(DB.scalar("SELECT id FROM configurationApplications WHERE configurationId = " + id));
        unlink.setConfigurationId(id);
        unlink.setApplicationId(app);
        unlink.setAction(0);
        LinkConfigurationsToAppRequest request = new LinkConfigurationsToAppRequest();
        request.setApplicationId(app);
        request.setConfigurations(new ArrayList<>(Collections.singletonList(unlink)));

        // A save without its apps keeps the link and moves it to the latest version.
        inOrder(id, save(id, null), () -> applications.updateApplicationConfigurations(request));

        assertEquals("none", links(id));
        assertEquals("one version for each change", 3, version(id));
    }

    @Test
    public void aSaveAndUnlinkingTheVersion() throws Exception {
        int id = configuration("version-unlink", app, v1);

        inOrder(id, save(id, Collections.singletonList(sent(app, v1))),
                () -> applications.updateApplicationVersionConfigurations(unlinked(v1), user));

        assertEquals("none", links(id));
        assertEquals("one version for each change", 3, version(id));
    }

    /** Two apps, so no application row makes the two wait for each other: only the configurations' order does. */
    @Test
    public void aNewVersionOfOneAppAndUnlinkingAnother() throws Exception {
        int published = app("com.example.kiosk");
        int old = version(published, "1.0");
        DB.sql("UPDATE applications SET latestVersion = " + old + " WHERE id = " + published);
        int first = configuration("first", published, old);
        int second = configuration("second", published, old);
        link(first, app, v1);
        link(second, app, v1);
        // In two statements, the second configuration first: its row now comes before the first one's in the table, so
        // an UPDATE of both without the locks reaches them out of id order.
        for (int id : new int[]{second, first}) {
            DB.sql("UPDATE configurations SET autoUpdate = true, mainAppId = " + old + " WHERE id = " + id);
        }

        ApplicationVersion next = new ApplicationVersion();
        next.setApplicationId(published);
        next.setVersion("2.0");
        inOrder(first, () -> applications.updateApplicationVersionConfigurations(unlinked(v1), user),
                () -> applications.insertApplicationVersion(next, new LinkedHashSet<>()));

        int latest = DB.scalar("SELECT latestVersion FROM applications WHERE id = " + published);
        for (int id : new int[]{first, second}) {
            assertEquals(String.valueOf(latest), links(id));
            assertEquals(latest, DB.scalar("SELECT mainAppId FROM configurations WHERE id = " + id));
        }
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    /**
     * Runs both writers at once, the first ahead in the queue for the configuration row: a third transaction holds the
     * row until each waits on a lock. Fails with the writer's own error, a deadlock included.
     */
    private void inOrder(int configurationId, Callable<?> first, Callable<?> second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Connection gate = DB.connect(); Statement s = gate.createStatement()) {
            gate.setAutoCommit(false);
            s.execute("SELECT id FROM configurations WHERE id = " + configurationId + " FOR UPDATE");
            Future<?> one = pool.submit(asUser(first));
            DB.awaitLockWaits(1, one);
            Future<?> two = pool.submit(asUser(second));
            DB.awaitLockWaits(2, two);
            assertEquals("both writers wait for the configuration", "false false", one.isDone() + " " + two.isDone());
            gate.commit();
            one.get(30, TimeUnit.SECONDS);
            two.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private <T> Callable<T> asUser(Callable<T> write) {
        return () -> {
            SecurityContext.init(user);
            try {
                return write.call();
            } finally {
                SecurityContext.release();
            }
        };
    }

    /** A save of the configuration as it is now, with these apps (null: the save leaves them out). */
    private Callable<?> save(int id, List<Application> apps) throws Exception {
        Configuration opened = asUser(() -> configurations.getConfigurationById(id)).call();
        opened.setApplications(apps);
        opened.setDescription("saved");
        return () -> {
            configurations.updateConfiguration(opened);
            return null;
        };
    }

    private static Application sent(int application, int version) {
        Application a = new Application();
        a.setId(application);
        a.setUsedVersionId(version);
        a.setAction(1);
        a.setShowIcon(true);
        return a;
    }

    /** The version leaves every configuration it is on. */
    private static LinkConfigurationsToAppVersionRequest unlinked(int version) {
        LinkConfigurationsToAppVersionRequest request = new LinkConfigurationsToAppVersionRequest();
        request.setApplicationVersionId(version);
        request.setConfigurations(new ArrayList<>());
        return request;
    }

    private int app(String pkg) throws Exception {
        return DB.scalar("INSERT INTO applications (pkg, name, customerId) VALUES ('" + pkg + "', '" + pkg + "', "
                + customer + ") RETURNING id");
    }

    private static int version(int application, String version) throws Exception {
        return DB.scalar("INSERT INTO applicationVersions (applicationId, version) VALUES (" + application + ", '"
                + version + "') RETURNING id");
    }

    /** A configuration at version 1 that installs this app version. */
    private int configuration(String name, int application, int version) throws Exception {
        int id = DB.configuration(customer, name);
        link(id, application, version);
        return id;
    }

    private static void link(int configuration, int application, int version) throws Exception {
        DB.sql("INSERT INTO configurationApplications (configurationId, applicationId, applicationVersionId, action, "
                + "remove, showIcon) VALUES (" + configuration + ", " + application + ", " + version
                + ", 1, false, true)");
    }

    private static int version(int configuration) throws Exception {
        return DB.scalar("SELECT version FROM configurations WHERE id = " + configuration);
    }

    private static String links(int configuration) throws Exception {
        return DB.text("SELECT COALESCE(string_agg(applicationVersionId::text, ',' ORDER BY applicationVersionId), "
                + "'none') FROM configurationApplications WHERE configurationId = " + configuration);
    }
}
