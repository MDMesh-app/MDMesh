/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.rest.resource;

import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.json.ServiceCustomerSummary;
import com.hmdm.rest.json.SharedOperatingProfileView;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The new service endpoint is superadmin-only and serializes its deliberately narrow summary view. */
public class ServiceCustomerResourceTest {
    private Fakes.FakeMapper<CustomerMapper> customers;
    private Fakes.FakeMapper<DeviceMapper> devices;
    private Fakes.FakeMapper<UserMapper> users;
    private CustomerDAO dao;
    private ServiceCustomerResource resource;

    @Before
    public void setUp() {
        customers = new Fakes.FakeMapper<>(CustomerMapper.class);
        devices = new Fakes.FakeMapper<>(DeviceMapper.class);
        users = new Fakes.FakeMapper<>(UserMapper.class);
        users.answer("countByCustomerId", a -> 1L);
        dao = new CustomerDAO(customers.mapper, null, null, devices.mapper, new com.hmdm.persistence.UserDAO(users.mapper, 2), null, null,
                "target/service-customer-resource-test", 2, null);
        resource = new ServiceCustomerResource(dao, null, null, null, "shared");
    }

    @After
    public void release() {
        SecurityContext.release();
    }

    @Test
    public void aTenantAdministratorCannotListCustomers() {
        SecurityContext.init(Fakes.user(7, 2, "devices"));

        assertEquals(Response.ResponseStatus.ERROR, resource.list().getStatus());
        assertEquals("error.permission.denied", resource.list().getMessage());
        assertEquals(0, customers.calls.size());
    }

    @SuppressWarnings("unchecked")
    @Test
    public void superadminGetsSummaryNotRawCustomer() {
        Customer customer = new Customer();
        customer.setId(2);
        customer.setName("Family");
        customer.setFilesDir("never-exposed");
        customer.setServiceStatus("active");
        customers.answer("findAllExceptMaster", a -> Collections.singletonList(customer));
        devices.answer("countAllDevicesForCustomer", a -> 3L);
        SecurityContext.init(Fakes.superAdmin(1, 1));

        Response response = resource.list();

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        List<ServiceCustomerSummary> result = (List<ServiceCustomerSummary>) response.getData();
        assertEquals(1, result.size());
        assertEquals(3, result.get(0).getDeviceCount());
    }

    @SuppressWarnings("unchecked")
    @Test
    public void platformDefaultIsNotExposedAsAServicetenant() {
        Customer platform = new Customer();
        platform.setId(1);
        platform.setName("DEFAULT");
        Customer customer = new Customer();
        customer.setId(2);
        customer.setName("Family");
        customer.setServiceStatus("active");
        customers.answer("findAllExceptMaster", a -> Arrays.asList(platform, customer));
        devices.answer("countAllDevicesForCustomer", a -> 0L);
        SecurityContext.init(Fakes.superAdmin(1, 1));

        Response response = resource.list();

        List<ServiceCustomerSummary> result = (List<ServiceCustomerSummary>) response.getData();
        assertEquals(1, result.size());
        assertEquals("Family", result.get(0).getName());
    }

    @Test
    public void privateModeDoesNotExposeTheServiceSurface() {
        CustomerDAO dao = new CustomerDAO(customers.mapper, null, null, devices.mapper, new com.hmdm.persistence.UserDAO(users.mapper, 2), null, null,
                "target/service-customer-resource-test", 2, null);
        ServiceCustomerResource privateResource = new ServiceCustomerResource(dao, null, null, null, "private");
        SecurityContext.init(Fakes.superAdmin(1, 1));

        assertEquals("error.permission.denied", privateResource.list().getMessage());
        assertTrue(customers.calls.isEmpty());
    }

    @Test
    public void onlySuperadminCanReadTheSharedOperatingProfile() {
        customers.answer("findSharedOperatingProfile", a -> "trusted-family")
                .answer("findSharedOperatingProfileSealedAt", a -> null);
        SecurityContext.init(Fakes.user(7, 2, "devices"));
        assertEquals("error.permission.denied", resource.profile().getMessage());

        SecurityContext.release();
        SecurityContext.init(Fakes.superAdmin(1, 1));
        Response response = resource.profile();
        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertEquals("trusted-family", ((SharedOperatingProfileView) response.getData()).getProfile());
    }

    @Test
    public void profileChangeRevokesEveryExistingSessionToken() {
        customers.answer("findSharedOperatingProfile", a -> "trusted-family")
                .answer("findSharedOperatingProfileSealedAt", a -> null)
                .answer("updateSharedOperatingProfile", a -> 1);
        SecurityContext.init(Fakes.superAdmin(1, 1));

        assertTrue(dao.updateSharedOperatingProfile(com.hmdm.persistence.domain.SharedOperatingProfile.SERVICE_PROVIDER));
        assertEquals(1, customers.callsTo("updateSharedOperatingProfile").size());
        assertEquals(1, customers.callsTo("revokePlatformEnrollmentTokens").size());
        assertEquals(1, users.callsTo("clearAllAuthTokens").size());
    }

    @Test
    public void platformDevicesPreventPromotionBeforeAnySessionsOrCodesAreRevoked() {
        customers.answer("findSharedOperatingProfile", a -> "trusted-family")
                .answer("findSharedOperatingProfileSealedAt", a -> null)
                .answer("countPlatformDevices", a -> 1L);
        SecurityContext.init(Fakes.superAdmin(1, 1));

        assertFalse(dao.updateSharedOperatingProfile(com.hmdm.persistence.domain.SharedOperatingProfile.SERVICE_PROVIDER));
        assertTrue(customers.callsTo("updateSharedOperatingProfile").isEmpty());
        assertTrue(customers.callsTo("revokePlatformEnrollmentTokens").isEmpty());
    }

    @Test
    public void tenantCanReadOnlyItsOwnQuotaSummary() {
        Customer customer = new Customer();
        customer.setId(2); customer.setName("Family"); customer.setDeviceLimit(3); customer.setUserLimit(4);
        customer.setApplicationLimit(5); customer.setSizeLimit(512);
        customers.answer("findCustomerById", a -> customer);
        devices.answer("countAllDevicesForCustomer", a -> 2L);
        SecurityContext.init(Fakes.user(7, 2, "devices"));

        Response response = resource.currentPlan();

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        ServiceCustomerSummary summary = (ServiceCustomerSummary) response.getData();
        assertEquals(2, summary.getDeviceCount());
        assertEquals(3, summary.getDeviceLimit());
        assertEquals(4, summary.getUserLimit());
    }
}
