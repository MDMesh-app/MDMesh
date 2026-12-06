/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.persistence;

import com.hmdm.event.Event;
import com.hmdm.event.EventService;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.domain.Group;
import com.hmdm.persistence.domain.Settings;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.mapper.CommonMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Service tenant bootstrap has management defaults, never legacy placeholder devices. */
public class ServiceCustomerProvisioningTest {
    private final File files = new File("target/service-customer-provisioning-test");

    @After
    public void tearDown() {
        SecurityContext.release();
        delete(files);
    }

    @Test
    public void createsInitialConfigurationAndGroupButNoDeviceRows() {
        Fakes.FakeMapper<CustomerMapper> customers = new Fakes.FakeMapper<>(CustomerMapper.class);
        customers.answer("insert", a -> { ((Customer) a[0]).setId(27); return null; });
        Fakes.FakeMapper<ConfigurationMapper> configurations = new Fakes.FakeMapper<>(ConfigurationMapper.class);
        configurations.answer("getConfigurationById", a -> template());
        configurations.answer("insertConfiguration", a -> { ((Configuration) a[0]).setId(42); return null; });
        Fakes.FakeMapper<DeviceMapper> devices = new Fakes.FakeMapper<>(DeviceMapper.class);
        Fakes.FakeMapper<UserMapper> users = new Fakes.FakeMapper<>(UserMapper.class);
        Fakes.FakeMapper<CommonMapper> common = new Fakes.FakeMapper<>(CommonMapper.class);
        CommonDAO settings = new CommonDAO(common.mapper, null, null) {
            @Override public Settings getSettings() { return settings(); }
        };
        EventService events = new EventService(null) { @Override public void fireEvent(Event ignored) { } };
        CustomerDAO dao = new CustomerDAO(customers.mapper, configurations.mapper, null, devices.mapper,
                new UserDAO(users.mapper, 2), settings, null, files.getPath(), 2, events);
        SecurityContext.init(Fakes.superAdmin(1, 1));
        SecurityContext.get().confirmCurrentPassword();
        Customer tenant = new Customer();
        tenant.setName("Addison");
        tenant.setFirstName("Jessica");
        tenant.setEmail("jessica@example.test");

        String credential = dao.provisionServiceCustomer(tenant);

        assertTrue(credential.startsWith("addison/"));
        assertTrue("Service provisioning satisfies the legacy non-null prefix schema without exposing it to operators",
                tenant.getPrefix().startsWith("service-"));
        assertEquals(0, devices.callsTo("insertDevice").size());
        assertEquals(1, configurations.callsTo("insertConfiguration").size());
        Configuration configuration = (Configuration) configurations.callsTo("insertConfiguration").get(0).args[0];
        assertEquals(Integer.valueOf(27), Integer.valueOf(configuration.getCustomerId()));
        assertEquals("Addison Configuration", configuration.getName());
        assertEquals("mqttAlarm", configuration.getPushOptions());
        assertEquals(1, common.callsTo("saveEnrollmentConfiguration").size());
        assertEquals(27, common.callsTo("saveEnrollmentConfiguration").get(0).args[0]);
        assertEquals(42, common.callsTo("saveEnrollmentConfiguration").get(0).args[1]);
        User administrator = (User) users.callsTo("insert").get(0).args[0];
        assertTrue("Service bootstrap credentials must be replaced by the tenant administrator",
                administrator.isPasswordReset());
        assertTrue(administrator.getPasswordResetToken() != null && !administrator.getPasswordResetToken().isEmpty());
        assertEquals(1, devices.callsTo("insertGroup").size());
        Group group = (Group) devices.callsTo("insertGroup").get(0).args[0];
        assertEquals(Integer.valueOf(27), Integer.valueOf(group.getCustomerId()));
        assertEquals("Addison Devices", group.getName());
    }

    @Test
    public void usesDefaultTenantSettingsWhenTheSharedPlatformAccountHasNone() {
        Fakes.FakeMapper<CustomerMapper> customers = new Fakes.FakeMapper<>(CustomerMapper.class);
        Customer defaults = new Customer();
        defaults.setId(1);
        customers.answer("findCustomerByName", a -> "DEFAULT".equals(a[0]) ? defaults : null);
        customers.answer("insert", a -> { ((Customer) a[0]).setId(27); return null; });
        Fakes.FakeMapper<ConfigurationMapper> configurations = new Fakes.FakeMapper<>(ConfigurationMapper.class);
        configurations.answer("getConfigurationById", a -> template());
        configurations.answer("insertConfiguration", a -> { ((Configuration) a[0]).setId(42); return null; });
        Fakes.FakeMapper<DeviceMapper> devices = new Fakes.FakeMapper<>(DeviceMapper.class);
        Fakes.FakeMapper<UserMapper> users = new Fakes.FakeMapper<>(UserMapper.class);
        final int[] defaultSettingsCustomer = {-1};
        CommonDAO settings = new CommonDAO(new Fakes.FakeMapper<>(CommonMapper.class).mapper, null, null) {
            @Override public Settings getSettings() { return null; }
            @Override public Settings getSettingsForCustomer(int customerId) {
                defaultSettingsCustomer[0] = customerId;
                return settings();
            }
        };
        EventService events = new EventService(null) { @Override public void fireEvent(Event ignored) { } };
        CustomerDAO dao = new CustomerDAO(customers.mapper, configurations.mapper, null, devices.mapper,
                new UserDAO(users.mapper, 2), settings, null, files.getPath(), 2, events);
        SecurityContext.init(Fakes.superAdmin(1, 2));
        SecurityContext.get().confirmCurrentPassword();
        Customer tenant = new Customer();
        tenant.setName("Addison"); tenant.setFirstName("Jessica"); tenant.setEmail("jessica@example.test");

        dao.provisionServiceCustomer(tenant);

        assertEquals(1, defaultSettingsCustomer[0]);
    }

    private static Settings settings() {
        Settings result = new Settings();
        result.setPasswordLength(12);
        result.setNewDeviceConfigurationId(1);
        return result;
    }

    private static Configuration template() {
        Configuration result = new Configuration();
        result.setCustomerId(1);
        result.setPushOptions("mqttAlarm");
        return result;
    }

    private static void delete(File path) {
        if (path.isDirectory()) { File[] children = path.listFiles(); if (children != null) for (File child : children) delete(child); }
        path.delete();
    }
}
