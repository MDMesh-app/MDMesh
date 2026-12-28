/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationVersion;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * "Follow latest versions" on a configuration: a version that becomes the app's latest moves the configurations that
 * have it on and reports their ids so their devices can be woken; nothing else moves (ConfigurationFollowLatestPgTest
 * runs the SQL).
 */
public class ApplicationAutoUpdateTest {

    private static final int CUSTOMER = 1;
    private static final int APP = 100, OLD_VERSION = 1000, NEW_VERSION = 1001;

    private FakeMapper<ApplicationMapper> fake;
    private ApplicationDAO dao;
    private int latestVersion;

    @Before
    public void setUp() {
        latestVersion = NEW_VERSION;
        fake = new FakeMapper<>(ApplicationMapper.class)
                .answer("findById", a -> {
                    Application app = new Application();
                    app.setId(APP);
                    app.setPkg("com.example");
                    app.setCustomerId(CUSTOMER);
                    app.setLatestVersion(latestVersion);
                    return (Integer) a[0] == APP ? app : null;
                })
                .answer("findVersionById", a -> {
                    int id = (Integer) a[0];
                    return id == OLD_VERSION || id == NEW_VERSION ? version(id) : null;
                })
                .answer("autoUpdateConfigurationsApplication", a -> Arrays.asList(10, 11))
                .answer("autoUpdateConfigurationsMainApplication", a -> Collections.singletonList(10))
                .answer("autoUpdateConfigurationsContentApplication", a -> Collections.singletonList(12));
        dao = new ApplicationDAO(fake.mapper, null, "files", "https://mdm.example.com", "", null);
        SecurityContext.init(Fakes.user(5, CUSTOMER, "edit_applications", "edit_application_versions"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private static ApplicationVersion version(int id) {
        ApplicationVersion v = new ApplicationVersion();
        v.setId(id);
        v.setApplicationId(APP);
        v.setVersion("2.0");
        return v;
    }

    @Test
    public void aNewLatestVersionMovesTheFollowingConfigurationsAndReturnsTheirIds() {
        Set<Integer> moved = new LinkedHashSet<>();
        dao.insertApplicationVersion(version(NEW_VERSION), moved);
        for (String m : Arrays.asList("autoUpdateConfigurationsApplication", "autoUpdateConfigurationsMainApplication",
                "autoUpdateConfigurationsContentApplication")) {
            assertEquals(m, 1, fake.callsTo(m).size());
            assertEquals(m, Arrays.asList(APP, NEW_VERSION), Arrays.asList(fake.callsTo(m).get(0).args));
        }
        assertEquals(new LinkedHashSet<>(Arrays.asList(10, 11, 12)), moved);
    }

    @Test
    public void aVersionThatIsNotTheLatestMovesNothing() {
        latestVersion = NEW_VERSION;
        Set<Integer> moved = new LinkedHashSet<>();
        dao.insertApplicationVersion(version(OLD_VERSION), moved);
        assertTrue(fake.calls.toString(), fake.callsStartingWith("autoUpdate").isEmpty());
        assertTrue(moved.isEmpty());
    }

    @Test
    public void updatingAVersionToBecomeLatestReturnsMovedConfigurations() {
        latestVersion = OLD_VERSION;
        fake.answer("recalculateLatestVersion", a -> {
            latestVersion = NEW_VERSION;
            return null;
        });
        Set<Integer> moved = dao.updateApplicationVersion(version(NEW_VERSION));
        assertEquals(new LinkedHashSet<>(Arrays.asList(10, 11, 12)), moved);
    }

    @Test
    public void onlyConfigurationsWithTheSwitchOnAndAppsNotRemovedMove() {
        for (String m : Arrays.asList("autoUpdateConfigurationsApplication", "autoUpdateConfigurationsMainApplication",
                "autoUpdateConfigurationsContentApplication")) {
            String sql = Fakes.sqlOf(ApplicationMapper.class, m).replaceAll("\\s+", " ").toLowerCase();
            assertTrue(m + ": " + sql, sql.contains("configurations.autoupdate is true"));
            assertTrue(m + ": " + sql, sql.contains("returning "));
            if (!m.equals("autoUpdateConfigurationsApplication")) {
                String reference = m.contains("Main") ? "mainappid" : "contentappid";
                assertTrue(m + ": " + sql, sql.contains("ca.configurationid = configurations.id "
                        + "and ca.applicationversionid = configurations." + reference + " and ca.action = 2"));
            }
        }
        String links = Fakes.sqlOf(ApplicationMapper.class, "autoUpdateConfigurationsApplication")
                .replaceAll("\\s+", " ").toLowerCase();
        assertTrue(links, links.contains("action <> 2"));
    }

    @Test
    public void updateApplicationVersionSqlPersistsParts() {
        String sql = Fakes.sqlOf(ApplicationMapper.class, "updateApplicationVersion")
                .replaceAll("\\s+", " ").toLowerCase();
        assertTrue(sql, sql.contains("parts = #{parts}"));
    }
}
