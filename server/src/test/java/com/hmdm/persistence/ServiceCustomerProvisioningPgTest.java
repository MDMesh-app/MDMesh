/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.persistence;

import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import org.junit.After;
import org.junit.ClassRule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Actual shared-schema provisioning test. Runs only when MDMESH_TEST_PG_URL names a disposable PostgreSQL service. */
public class ServiceCustomerProvisioningPgTest {
    @ClassRule public static final PgDatabase DB = new PgDatabase("service_customer_it_", "common,shared");

    @After public void release() { SecurityContext.release(); }

    @Test public void provisionedTenantUsesAValidTemplateAndCreatesNoDevice() throws Exception {
        int platform = DB.scalar("SELECT id FROM customers WHERE name = 'DEFAULT'");
        int template = DB.scalar("INSERT INTO configurations (name, customerId, pushOptions) VALUES " +
                "('Test service starter', " + platform + ", 'mqttAlarm') RETURNING id");
        DB.sql("UPDATE settings SET newDeviceConfigurationId = " + template + ", passwordLength = 12, passwordStrength = 0 " +
                "WHERE customerId = " + platform);
        SecurityContext.init(Fakes.superAdmin(1, 1));
        SecurityContext.get().confirmCurrentPassword();
        Customer customer = new Customer();
        customer.setName("Family " + System.nanoTime());
        customer.setFirstName("Parent");
        customer.setEmail("parent" + System.nanoTime() + "@example.test");

        DB.get(CustomerDAO.class).provisionServiceCustomer(customer);

        int id = customer.getId();
        assertEquals(0, DB.scalar("SELECT count(*) FROM devices WHERE customerId = " + id));
        assertEquals(1, DB.scalar("SELECT count(*) FROM groups WHERE customerId = " + id));
        assertEquals("mqttAlarm", DB.text("SELECT pushOptions FROM configurations WHERE customerId = " + id));
        assertEquals(1, DB.scalar("SELECT count(*) FROM users WHERE customerId = " + id + " AND passwordReset = true"));
        assertTrue(DB.text("SELECT serviceStatus FROM customers WHERE id = " + id).equals("active"));
    }
}
