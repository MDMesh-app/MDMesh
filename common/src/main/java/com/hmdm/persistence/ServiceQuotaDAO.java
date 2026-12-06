/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.persistence;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.persistence.mapper.UserMapper;
import javax.inject.Named;

/**
 * Shared Service Mode quota checks. These are deliberately at persistence write boundaries so an API caller cannot
 * bypass a disabled console affordance. A zero limit means unlimited.
 */
@Singleton
public class ServiceQuotaDAO {
    private final CustomerMapper customers;
    private final UserMapper users;
    private final ApplicationMapper applications;
    private final boolean shared;

    @Inject
    public ServiceQuotaDAO(CustomerMapper customers, UserMapper users, ApplicationMapper applications,
                           @Named("usage.scenario") String usageScenario) {
        this.customers = customers;
        this.users = users;
        this.applications = applications;
        this.shared = "shared".equalsIgnoreCase(usageScenario);
    }

    public void requireUserSlot(int customerId) {
        Customer customer = serviceCustomer(customerId);
        if (customer != null && customer.getUserLimit() > 0) {
            customers.lockServiceQuotaCustomer(customerId);
            customer = serviceCustomer(customerId);
        }
        if (customer != null && customer.getUserLimit() > 0 && users.countByCustomerId(customerId) >= customer.getUserLimit()) {
            throw new ServiceQuotaExceededException("error.service.quota.users.exceeded");
        }
    }

    /**
     * A plan counts application identities, not versions. Updating an existing customer-owned package therefore does
     * not spend another slot, while a platform-curated package does not grant a tenant a free custom-app identity.
     */
    public void requireApplicationSlotForPackage(int customerId, String pkg) {
        Customer customer = serviceCustomer(customerId);
        if (customer != null && customer.getApplicationLimit() > 0) {
            customers.lockServiceQuotaCustomer(customerId);
            customer = serviceCustomer(customerId);
        }
        if (customer != null && customer.getApplicationLimit() > 0
                && applications.countByPackageId(customerId, pkg) == 0
                && applications.countOwnedByCustomer(customerId) >= customer.getApplicationLimit()) {
            throw new ServiceQuotaExceededException("error.service.quota.applications.exceeded");
        }
    }

    private Customer serviceCustomer(int customerId) {
        if (!shared) return null;
        Customer customer = customers.findCustomerById(customerId);
        // The master/DEFAULT account supplies platform-curated apps and must never consume tenant plans.
        return customer != null && !customer.isMaster() && !"DEFAULT".equalsIgnoreCase(customer.getName()) ? customer : null;
    }
}
