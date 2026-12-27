/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.event.Event;
import com.hmdm.event.EventService;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationVersion;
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
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies deadlock-free lock ordering (applications ORDER BY id FOR SHARE -> configurations FOR UPDATE) across
 * follow-latest configuration saves/inserts (including turning autoUpdate off and removing/replacing existing apps),
 * configuration row locking before reading stored autoUpdate, @Transactional boundaries on CustomerDAO copy and
 * ApplicationDAO version removal, and CustomerDAO.copyConfigurationForCustomer rechecking main/content apps.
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
                .answer("removeConfigurationApplicationsById", a -> {
                    trace.add("config:removeApps:" + a[0]);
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
                .answer("lockConfigurationAndIncomingApplications", a -> {
                    trace.add("app:lockUnion:" + a[0] + ":" + a[1]);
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
    public void omittedAutoUpdateLocksUnionAppsThenConfigurationBeforeReadingStoredFlag() {
        Configuration req = new Configuration();
        req.setId(CONFIG_ID);
        req.setName("Kiosk");
        // Neither autoUpdate nor applications specified.

        configurationDAO.updateConfiguration(req);

        assertEquals(Arrays.asList(
                "config:get:42",
                "app:lockUnion:42:[]",
                "config:lock:42",
                "config:get:42",
                "config:update:autoUpdate=true",
                "app:autoUpdateToLatest:42",
                "app:recheckMain:42",
                "app:recheckContent:42"
        ), trace);
    }

    /** Path B: replacing/removing existing apps locks union of currently-linked + sorted incoming apps before config row. */
    @Test
    public void replacingOrRemovingAppsLocksUnionBeforeConfigurationRow() {
        Configuration req = new Configuration();
        req.setId(CONFIG_ID);
        req.setName("Kiosk");
        req.setAutoUpdate(true);
        req.setApplications(Arrays.asList(app(20, false), app(5, false), app(20, false), app(12, false)));

        configurationDAO.updateConfiguration(req);

        assertEquals(Arrays.asList(
                "config:get:42",
                "app:lockUnion:42:[5, 12, 20]",
                "config:lock:42",
                "config:get:42",
                "config:update:autoUpdate=true",
                "config:removeApps:42",
                "config:insertApps:42",
                "app:recheckMain:42",
                "app:recheckContent:42"
        ), trace);

        // Removing all apps (empty incoming list) still locks currently-linked apps before locking config row.
        trace.clear();
        Configuration clearApps = new Configuration();
        clearApps.setId(CONFIG_ID);
        clearApps.setName("Kiosk");
        clearApps.setAutoUpdate(true);
        clearApps.setApplications(Collections.emptyList());

        configurationDAO.updateConfiguration(clearApps);

        assertEquals(Arrays.asList(
                "config:get:42",
                "app:lockUnion:42:[]",
                "config:lock:42",
                "config:get:42",
                "config:update:autoUpdate=true",
                "config:removeApps:42",
                "app:recheckMain:42",
                "app:recheckContent:42"
        ), trace);
    }

    /** Path A: turning autoUpdate off still locks union of linked + incoming apps before locking configuration row. */
    @Test
    public void turningAutoUpdateOffStillLocksUnionAppsBeforeConfigurationRow() {
        Configuration req = new Configuration();
        req.setId(CONFIG_ID);
        req.setName("Kiosk");
        req.setAutoUpdate(false);
        req.setApplications(Collections.singletonList(app(10, false)));

        configurationDAO.updateConfiguration(req);

        assertEquals(Arrays.asList(
                "config:get:42",
                "app:lockUnion:42:[10]",
                "config:lock:42",
                "config:get:42",
                "config:update:autoUpdate=false",
                "config:removeApps:42",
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
    public void copyConfigurationForCustomerIsTransactionalLocksAppsAndRechecksMainAndContentApps() throws Exception {
        Method copy = CustomerDAO.class.getMethod(
                "copyConfigurationForCustomer", Customer.class, int.class, Integer.class);
        assertNotNull("copyConfigurationForCustomer must be @Transactional to hold FOR SHARE app locks",
                copy.getAnnotation(Transactional.class));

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
    public void removeApplicationVersionOverloadIsTransactionalAndUsedByWithApkFile() throws Exception {
        Method overload = ApplicationDAO.class.getMethod("removeApplicationVersionById", Integer.class, Set.class);
        assertNotNull("removeApplicationVersionById(id, moved) must be @Transactional",
                overload.getAnnotation(Transactional.class));

        Customer customer = new Customer();
        customer.setId(CUSTOMER);
        CustomerDAO customerDAO = new CustomerDAO(null, null, null, null, null, null, null, "unused", 0, null) {
            @Override public Customer findById(int id) { return customer; }
        };
        ApplicationVersion ver = new ApplicationVersion();
        ver.setId(200);
        ver.setApplicationId(10);
        FakeMapper<ApplicationMapper> am = new FakeMapper<>(ApplicationMapper.class)
                .answer("findVersionById", a -> ver);

        AtomicBoolean transactionalOverloadCalled = new AtomicBoolean();
        ApplicationDAO dao = new ApplicationDAO(am.mapper, customerDAO, "unused", "https://mdm.example.com", "", null) {
            @Override public String removeApplicationVersionById(Integer id, Set<Integer> moved) {
                transactionalOverloadCalled.set(true);
                moved.add(CONFIG_ID);
                return null;
            }
        };

        Set<Integer> moved = dao.removeApplicationVersionByIdWithAPKFile(200);
        assertTrue("removeApplicationVersionByIdWithAPKFile must delegate through the @Transactional overload",
                transactionalOverloadCalled.get());
        assertEquals(Collections.singleton(CONFIG_ID), moved);
    }

    @Test
    public void lockMapperSqlUsesDeterministicOrderAndBypassesSessionCache() throws Exception {
        String byIdsSql = Fakes.sqlOf(ApplicationMapper.class, "lockApplicationsByIds");
        assertTrue(byIdsSql, byIdsSql.contains("ORDER BY id FOR SHARE"));

        String unionSql = Fakes.sqlOf(ApplicationMapper.class, "lockConfigurationAndIncomingApplications");
        assertTrue(unionSql, unionSql.contains("SELECT applicationId FROM configurationApplications"));
        assertTrue(unionSql, unionSql.contains("OR id IN"));
        assertTrue(unionSql, unionSql.contains("ORDER BY id FOR SHARE"));

        String lockCfgSql = Fakes.sqlOf(ConfigurationMapper.class, "lockConfiguration");
        assertTrue(lockCfgSql, lockCfgSql.contains("FOR UPDATE"));

        Method lockCfg = ConfigurationMapper.class.getMethod("lockConfiguration", int.class);
        Options opts = lockCfg.getAnnotation(Options.class);
        assertNotNull("lockConfiguration must flush L1 cache so subsequent reads see post-lock state", opts);
        assertEquals(Options.FlushCachePolicy.TRUE, opts.flushCache());
    }
}
