/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.persistence;

import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.testsupport.Fakes;
import org.junit.Test;

/** Regression tests for server-side Service Mode quota boundaries. */
public class ServiceQuotaDAOTest {
    @Test(expected = ServiceQuotaExceededException.class)
    public void blocksUserCreationAtTheCustomerPlanLimit() {
        Fakes.FakeMapper<CustomerMapper> customers = new Fakes.FakeMapper<>(CustomerMapper.class);
        Fakes.FakeMapper<UserMapper> users = new Fakes.FakeMapper<>(UserMapper.class);
        Customer tenant = tenant(); tenant.setUserLimit(2);
        customers.answer("findCustomerById", a -> tenant);
        users.answer("countByCustomerId", a -> 2L);
        new ServiceQuotaDAO(customers.mapper, users.mapper, new Fakes.FakeMapper<>(ApplicationMapper.class).mapper, "shared")
                .requireUserSlot(7);
    }

    @Test(expected = ServiceQuotaExceededException.class)
    public void blocksCustomerOwnedAppsButNotPlatformApps() {
        Fakes.FakeMapper<CustomerMapper> customers = new Fakes.FakeMapper<>(CustomerMapper.class);
        Fakes.FakeMapper<ApplicationMapper> apps = new Fakes.FakeMapper<>(ApplicationMapper.class);
        Customer tenant = tenant(); tenant.setApplicationLimit(1);
        customers.answer("findCustomerById", a -> tenant);
        apps.answer("countOwnedByCustomer", a -> 1L);
        new ServiceQuotaDAO(customers.mapper, new Fakes.FakeMapper<>(UserMapper.class).mapper, apps.mapper, "shared")
                .requireApplicationSlotForPackage(7, "com.example.new");
    }

    @Test
    public void zeroIsUnlimitedAndPrivateModeDoesNotApplyAServicePlan() {
        Fakes.FakeMapper<CustomerMapper> customers = new Fakes.FakeMapper<>(CustomerMapper.class);
        Fakes.FakeMapper<UserMapper> users = new Fakes.FakeMapper<>(UserMapper.class);
        Customer tenant = tenant(); tenant.setUserLimit(0);
        customers.answer("findCustomerById", a -> tenant);
        users.answer("countByCustomerId", a -> Long.MAX_VALUE);
        new ServiceQuotaDAO(customers.mapper, users.mapper, new Fakes.FakeMapper<>(ApplicationMapper.class).mapper, "shared")
                .requireUserSlot(7);
        new ServiceQuotaDAO(customers.mapper, users.mapper, new Fakes.FakeMapper<>(ApplicationMapper.class).mapper, "private")
                .requireUserSlot(7);
    }

    @Test
    public void permitsAnotherVersionOfAnOwnedPackageAtTheAppLimit() {
        Fakes.FakeMapper<CustomerMapper> customers = new Fakes.FakeMapper<>(CustomerMapper.class);
        Fakes.FakeMapper<ApplicationMapper> apps = new Fakes.FakeMapper<>(ApplicationMapper.class);
        Customer tenant = tenant(); tenant.setApplicationLimit(1);
        customers.answer("findCustomerById", a -> tenant);
        apps.answer("countByPackageId", a -> 1L);
        apps.answer("countOwnedByCustomer", a -> 1L);
        new ServiceQuotaDAO(customers.mapper, new Fakes.FakeMapper<>(UserMapper.class).mapper, apps.mapper, "shared")
                .requireApplicationSlotForPackage(7, "com.example.existing");
    }

    private static Customer tenant() {
        Customer customer = new Customer(); customer.setId(7); customer.setName("Family"); return customer;
    }
}
