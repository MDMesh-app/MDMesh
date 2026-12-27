/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.event.Event;
import com.hmdm.event.EventService;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import org.apache.ibatis.annotations.Options;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mybatis.guice.transactional.Transactional;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies deadlock-free lock ordering (applications ORDER BY id FOR SHARE -> configurations FOR UPDATE) across
 * follow-latest configuration saves/inserts, configuration row locking before reading stored autoUpdate, and
 * CustomerDAO.copyConfigurationForCustomer rechecking main/content app references.
 */
public class ConfigurationFollowLatestLockingTest {

    private static final int CUSTOMER = 1;
    private static final int CONFIG_ID = 42;

    private List<String> trace;
    private boolean storedAutoUpdate;
    private FakeMapper<ConfigurationMapper> configMapper;
    private FakeMapper<ApplicationMapper> appMapper;
    private ConfigurationDAO configurationDAO;

    @Before
    public void setUp() throws Exception {
        trace = new ArrayList<>();
        storedAutoUpdate = true;

        configMapper = new FakeMapper<>(ConfigurationMapper.class)
                .answer("getConfigurationById", a -> {
                    trace.add("config:get:" + a[0]);
                    Configuration c = new Configuration();
                    c.setId((Integer) a[0]);
                    c.setCustomerId(CUSTOMER);
                    c.setAutoUpdate(storedAutoUpdate);
                    return c;
                })
                .answer("lockConfiguration", a -> {
                    trace.add("config:lock:" + a[0]);
                    return (Integer) a[0];
                })
                .answer("insertConfiguration", a -> {
                    Configuration c = (Configuration) a[0];
                    c.setId(CONFIG_ID);
                    trace.add("config:insert:" + CONFIG_ID);
                    return null;
                })
                .answer("updateConfiguration", a -> {
                    Configuration c = (Configuration) a[0];
                    trace.add("config:update:autoUpdate=" + c.isAutoUpdate());
                    return null;
                })
                .answer("insertConfigurationApplications", a -> {
                    trace.add("config:insertApps:" + a[0]);
                    return null;
                });

        appMapper = new FakeMapper<>(ApplicationMapper.class)
                .answer("lockApplicationsByIds", a -> {
                    trace.add("app:lockIds:" + a[0]);
                    return a[0];
                })
                .answer("lockConfigurationApplications", a -> {
                    trace.add("app:lockConfigApps:" + a[0]);
                    return Collections.emptyList();
                })
                .answer("autoUpdateConfigurationApplicationsToLatest", a -> {
                    trace.add("app:autoUpdateToLatest:" + a[0]);
                    return 1;
                })
                .answer("recheckConfigurationMainApplication", a -> {
                    trace.add("app:recheckMain:" + a[0]);
                    return 1;
                })
                .answer("recheckConfigurationContentApplication", a -> {
                    trace.add("app:recheckContent:" + a[0]);
                    return 1;
                });

        ConfigurationFileDAO files = new ConfigurationFileDAO(null, null, null) {
            @Override public List<com.hmdm.persistence.domain.ConfigurationFile> getConfigurationFiles(Integer id) {
                return Collections.emptyList();
            }
        };
        EventService events = new EventService(null) {
            @Override public void fireEvent(Event event) { }
        };
        configurationDAO = new ConfigurationDAO(
                configMapper.mapper, appMapper.mapper, null, files,
                "https://mdm.example.com", Files.createTempDirectory("cfg-lock").toString(), events);
        SecurityContext.init(Fakes.user(5, CUSTOMER, "configurations"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private static Application app(int id, boolean common) {
        Application a = new Application();
        a.setId(id);
        a.setCommonApplication(common);
        a.setAction(1);
        return a;
    }

    @Test
    public void omittedAutoUpdateLocksAppsThenConfigurationBeforeReadingStoredFlag() {
        Configuration req = new Configuration();
        req.setId(CONFIG_ID);
        req.setName("Kiosk");
        // Neither autoUpdate nor applications specified.

        configurationDAO.updateConfiguration(req);

        assertEquals(Arrays.asList(
                "config:get:42",
                "app:lockConfigApps:42",
                "config:lock:42",
                "config:get:42",
                "config:update:autoUpdate=true",
                "app:autoUpdateToLatest:42",
                "app:recheckMain:42",
                "app:recheckContent:42"
        ), trace);
    }

    @Test
    public void suppliedAppsSaveLocksSortedDistinctAppIdsBeforeConfigurationRow() {
        Configuration req = new Configuration();
        req.setId(CONFIG_ID);
        req.setName("Kiosk");
        req.setAutoUpdate(true);
        req.setApplications(Arrays.asList(app(20, false), app(5, false), app(20, false), app(12, false)));

        configurationDAO.updateConfiguration(req);

        assertEquals(Arrays.asList(
                "config:get:42",
                "app:lockIds:[5, 12, 20]",
                "config:lock:42",
                "config:get:42",
                "config:update:autoUpdate=true",
                "config:insertApps:42",
                "app:recheckMain:42",
                "app:recheckContent:42"
        ), trace);
    }

    @Test
    public void explicitAutoUpdateFalseSkipsAppLocksButStillLocksConfigurationBeforeReading() {
        Configuration req = new Configuration();
        req.setId(CONFIG_ID);
        req.setName("Kiosk");
        req.setAutoUpdate(false);
        req.setApplications(Collections.singletonList(app(10, false)));

        configurationDAO.updateConfiguration(req);

        assertEquals(Arrays.asList(
                "config:get:42",
                "config:lock:42",
                "config:get:42",
                "config:update:autoUpdate=false",
                "config:insertApps:42",
                "app:recheckMain:42",
                "app:recheckContent:42"
        ), trace);
    }

    @Test
    public void insertConfigurationIsTransactionalAndLocksSortedAppsWhenAutoUpdateOn() throws Exception {
        Method insert = ConfigurationDAO.class.getMethod("insertConfiguration", Configuration.class);
        assertNotNull("insertConfiguration must be @Transactional to hold FOR SHARE app locks",
                insert.getAnnotation(Transactional.class));

        Configuration req = new Configuration();
        req.setName("Kiosk New");
        req.setAutoUpdate(true);
        req.setApplications(Arrays.asList(app(30, false), app(7, false)));

        configurationDAO.insertConfiguration(req);

        assertEquals(Arrays.asList(
                "app:lockIds:[7, 30]",
                "config:insert:42",
                "config:insertApps:42",
                "app:recheckMain:42",
                "app:recheckContent:42"
        ), trace);
    }

    @Test
    public void copyConfigurationForCustomerLocksAppsAndRechecksMainAndContentApps() {
        configMapper.answer("getPlainConfigurationApplications", a -> Arrays.asList(
                app(25, true), app(9, false), app(4, true)));

        ApplicationSettingDAO appSettings = new ApplicationSettingDAO(null) {
            @Override public List<com.hmdm.persistence.domain.ApplicationSetting> getApplicationSettingsByConfigurationId(int id) {
                return Collections.emptyList();
            }
        };
        CustomerDAO customerDAO = new CustomerDAO(
                null, configMapper.mapper, appMapper.mapper, null, null, null, appSettings, "unused", 2, null);

        Customer customer = new Customer();
        customer.setId(99);
        Integer copyId = customerDAO.copyConfigurationForCustomer(customer, 1, 7);

        assertEquals(Integer.valueOf(CONFIG_ID), copyId);
        assertEquals(Arrays.asList(
                "config:get:7",
                "app:lockIds:[4, 25]",
                "config:insert:42",
                "config:insertApps:42",
                "app:recheckMain:42",
                "app:recheckContent:42"
        ), trace);
    }

    @Test
    public void lockMapperSqlUsesDeterministicOrderAndBypassesSessionCache() throws Exception {
        String byIdsSql = Fakes.sqlOf(ApplicationMapper.class, "lockApplicationsByIds");
        assertTrue(byIdsSql, byIdsSql.contains("ORDER BY id FOR SHARE"));

        String configAppsSql = Fakes.sqlOf(ApplicationMapper.class, "lockConfigurationApplications");
        assertTrue(configAppsSql, configAppsSql.contains("ORDER BY id FOR SHARE"));

        String lockCfgSql = Fakes.sqlOf(ConfigurationMapper.class, "lockConfiguration");
        assertTrue(lockCfgSql, lockCfgSql.contains("FOR UPDATE"));

        Method lockCfg = ConfigurationMapper.class.getMethod("lockConfiguration", int.class);
        Options opts = lockCfg.getAnnotation(Options.class);
        assertNotNull("lockConfiguration must flush L1 cache so subsequent reads see post-lock state", opts);
        assertEquals(Options.FlushCachePolicy.TRUE, opts.flushCache());
    }
}
