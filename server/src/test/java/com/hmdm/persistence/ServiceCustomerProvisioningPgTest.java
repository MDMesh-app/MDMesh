/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.persistence;

import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.User;
import com.hmdm.security.SecurityException;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.After;
import org.junit.ClassRule;
import org.junit.Test;

import java.util.List;

import static java.util.Collections.singletonList;

import java.sql.Connection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

/** Actual shared-schema provisioning test. Runs only when MDMESH_TEST_PG_URL names a disposable PostgreSQL service. */
public class ServiceCustomerProvisioningPgTest {
    @ClassRule public static final PgDatabase DB = new PgDatabase("service_customer_it_", "common,shared");

    @After public void release() { SecurityContext.release(); }

    @Test public void trustedOperatorCanCreateOnlyCustomerOwnedConfigurationsAndDevices() throws Exception {
        int platform = DB.scalar("SELECT id FROM customers WHERE name = 'DEFAULT'");
        DB.sql("UPDATE customers SET sharedOperatingProfile = 'trusted-family' WHERE id = " + platform);
        int owner = DB.customer();
        int other = DB.customer();
        DB.sql("UPDATE customers SET serviceStatus = 'active' WHERE id IN (" + owner + ", " + other + ")");
        int group = DB.scalar("INSERT INTO groups (name, customerId, enrollmentDefault) VALUES ('Devices', "
                + owner + ", true) RETURNING id");
        SecurityContext.init(Fakes.superAdmin(1, platform));
        ConfigurationDAO configurations = DB.get(ConfigurationDAO.class);

        int template = DB.configuration(platform, "Ownership test template");
        Configuration config = configurations.getConfigurationById(template).newCopy();
        config.setName("Trusted customer configuration");
        config.setCustomerId(0);
        assertThrows(SecurityException.class, () -> configurations.insertConfiguration(config));

        config.setCustomerId(owner);
        configurations.insertConfiguration(config);
        assertEquals(owner, DB.scalar("SELECT customerId FROM configurations WHERE id = " + config.getId()));
        assertTrue(configurations.hasConfigurationAccess(config.getId()));

        int foreignApp = DB.scalar("INSERT INTO applications(name,pkg,customerId) VALUES ('Other tenant', "
                + "'example.foreign', " + other + ") RETURNING id");
        int foreignVersion = DB.scalar("INSERT INTO applicationVersions(applicationId,version) VALUES ("
                + foreignApp + ", '1.0') RETURNING id");
        Configuration invalid = config.newCopy();
        invalid.setName("Refuses foreign references");
        invalid.setMainAppId(foreignVersion);
        assertThrows(SecurityException.class, () -> configurations.insertConfiguration(invalid));
        assertEquals(1, DB.scalar("SELECT count(*) FROM configurations WHERE customerId = " + owner));

        Device device = new Device();
        device.setNumber("trusted-owned-device");
        device.setLastUpdate(0L);
        device.setConfigurationId(config.getId());
        assertTrue(DB.get(DeviceDAO.class).insertDeviceWithinLimit(device, 0));
        assertEquals(owner, DB.scalar("SELECT customerId FROM devices WHERE id = " + device.getId()));
        assertEquals(group, DB.scalar("SELECT groupId FROM deviceGroups WHERE deviceId = " + device.getId()));

        int next = DB.configuration(owner, "Second customer configuration");
        int foreign = DB.configuration(other, "Foreign configuration");
        DB.sql("INSERT INTO groups (name, customerId, enrollmentDefault) VALUES ('Other devices', "
                + other + ", true)");
        int foreignDevice = DB.scalar("INSERT INTO devices (number, customerId, configurationId) VALUES "
                + "('trusted-foreign-device', " + other + ", " + foreign + ") RETURNING id");
        DeviceDAO deviceDAO = DB.get(DeviceDAO.class);
        assertThrows(SecurityException.class,
                () -> deviceDAO.updateDevicesConfiguration(List.of(device.getId(), foreignDevice), next));
        assertEquals(config.getId().intValue(),
                DB.scalar("SELECT configurationId FROM devices WHERE id = " + device.getId()));
        assertEquals(1, deviceDAO.updateDevicesConfiguration(singletonList(device.getId()), next).size());
        Device edit = deviceDAO.getDeviceById(device.getId());
        edit.setConfigurationId(foreign);
        assertThrows(SecurityException.class, () -> deviceDAO.applyDeviceUpdate(edit));
        edit.setConfigurationId(config.getId());
        assertTrue(deviceDAO.applyDeviceUpdate(edit));
        assertEquals(config.getId().intValue(),
                DB.scalar("SELECT configurationId FROM devices WHERE id = " + device.getId()));

        assertThrows(java.sql.SQLException.class, () -> DB.sql("INSERT INTO devices(number, customerId, configurationId) "
                + "VALUES ('platform-device', " + platform + ", " + config.getId() + ")"));

        SecurityContext.get().setCrossCustomerSuperAdminAccess(false);
        assertThrows(SecurityException.class, () -> configurations.insertConfiguration(invalid));
    }

    @Test public void upgradeBackfillsOnlyUngroupedDevicesAndReusesTheOldEnrollmentGroup() throws Exception {
        try (Connection connection = DB.connect();
             Liquibase migration = new Liquibase("liquibase/db.changelog.xml", new ClassLoaderResourceAccessor(),
                     DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection)))) {
            migration.rollback(4, "common,shared");
            int customer = DB.customer();
            DB.sql("UPDATE customers SET serviceStatus = 'active' WHERE id = " + customer);
            String name = DB.text("SELECT name FROM customers WHERE id = " + customer);
            int config = DB.configuration(customer, name + " Configuration");
            int oldDefault = DB.scalar("INSERT INTO groups (name, customerId) VALUES ('Old default', " + customer + ") RETURNING id");
            int other = DB.scalar("INSERT INTO groups (name, customerId) VALUES ('Existing team', " + customer + ") RETURNING id");
            DB.sql("INSERT INTO settings(customerId, newDeviceGroupId) VALUES (" + customer + ", " + oldDefault + ")");
            int ungrouped = DB.scalar("INSERT INTO devices(number, customerId, configurationId) VALUES " +
                    "('legacy-ungrouped', " + customer + ", " + config + ") RETURNING id");
            int grouped = DB.scalar("INSERT INTO devices(number, customerId, configurationId) VALUES " +
                    "('legacy-grouped', " + customer + ", " + config + ") RETURNING id");
            DB.sql("INSERT INTO deviceGroups(deviceId, groupId) VALUES (" + grouped + ", " + other + ")");

            migration.update("common,shared");

            assertEquals(config, DB.scalar("SELECT newDeviceConfigurationId FROM settings WHERE customerId = " + customer));
            assertEquals(oldDefault, DB.scalar("SELECT id FROM groups WHERE enrollmentDefault AND customerId = " + customer));
            assertEquals(oldDefault, DB.scalar("SELECT groupId FROM deviceGroups WHERE deviceId = " + ungrouped));
            assertEquals(other, DB.scalar("SELECT groupId FROM deviceGroups WHERE deviceId = " + grouped));
            assertEquals(1, DB.scalar("SELECT count(*) FROM deviceGroups WHERE deviceId = " + grouped));
        }
    }

    @Test public void serviceProviderProvisionsAStarterAdminAndNoDevices() throws Exception {
        int platform = DB.scalar("SELECT id FROM customers WHERE name = 'DEFAULT'");
        int template = DB.scalar("INSERT INTO configurations (name, customerId, pushOptions) VALUES " +
                "('Test service starter', " + platform + ", 'mqttAlarm') RETURNING id");
        DB.sql("INSERT INTO settings (customerId, newDeviceConfigurationId, passwordLength, passwordStrength) VALUES (" +
                platform + ", " + template + ", 12, 0)");
        SecurityContext.init(Fakes.superAdmin(1, platform));
        SecurityContext.get().setCrossCustomerSuperAdminAccess(false);
        SecurityContext.get().confirmCurrentPassword();
        Customer customer = new Customer();
        customer.setName("Family " + System.nanoTime());
        customer.setFirstName("Parent");
        customer.setEmail("parent" + System.nanoTime() + "@example.test");

        DB.get(CustomerDAO.class).provisionServiceCustomer(customer);

        int id = customer.getId();
        assertEquals(0, DB.scalar("SELECT count(*) FROM devices WHERE customerId = " + id));
        assertEquals(1, DB.scalar("SELECT count(*) FROM groups WHERE customerId = " + id));
        int defaultGroup = DB.scalar("SELECT id FROM groups WHERE enrollmentDefault AND customerId = " + id);
        assertEquals("mqttAlarm", DB.text("SELECT pushOptions FROM configurations WHERE customerId = " + id));
        assertEquals(1, DB.scalar("SELECT count(*) FROM users WHERE customerId = " + id + " AND passwordReset = true"));
        User extra = new User();
        extra.setCustomerId(id);
        extra.setLogin("unapproved-extra-admin");
        assertThrows(SecurityException.class, () -> DB.get(UserDAO.class).insert(extra));
        assertTrue(DB.text("SELECT serviceStatus FROM customers WHERE id = " + id).equals("active"));

        int config = DB.scalar("SELECT id FROM configurations WHERE customerId = " + id);
        assertEquals(config, DB.scalar("SELECT newDeviceConfigurationId FROM settings WHERE customerId = " + id));
        int enrolled = DB.scalar("INSERT INTO devices(number, customerId, configurationId) VALUES " +
                "('shared-default', " + id + ", " + config + ") RETURNING id");
        assertEquals(defaultGroup, DB.scalar("SELECT groupId FROM deviceGroups WHERE deviceId = " + enrolled));

        int explicitGroup = DB.scalar("INSERT INTO groups(name, customerId) VALUES ('Secondary', " + id + ") RETURNING id");
        DB.sql("BEGIN",
                "INSERT INTO devices(number, customerId, configurationId) VALUES ('shared-explicit', " + id + ", " + config + ")",
                "INSERT INTO deviceGroups(deviceId, groupId) SELECT id, " + explicitGroup + " FROM devices WHERE number = 'shared-explicit'",
                "COMMIT");
        int explicit = DB.scalar("SELECT id FROM devices WHERE number = 'shared-explicit'");
        assertEquals(explicitGroup, DB.scalar("SELECT groupId FROM deviceGroups WHERE deviceId = " + explicit));
        assertEquals(1, DB.scalar("SELECT count(*) FROM deviceGroups WHERE deviceId = " + explicit));
        DB.sql("DELETE FROM deviceGroups WHERE deviceId = " + explicit);
        assertEquals(defaultGroup, DB.scalar("SELECT groupId FROM deviceGroups WHERE deviceId = " + explicit));
        DB.sql("DELETE FROM devices WHERE id = " + explicit);
        assertEquals(0, DB.scalar("SELECT count(*) FROM deviceGroups WHERE deviceId = " + explicit));
    }
}
