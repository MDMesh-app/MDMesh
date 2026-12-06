/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.rest.json;

import com.hmdm.persistence.domain.Customer;

/**
 * Deliberately small operator-facing representation of a Service Mode tenant.
 * It prevents legacy CRM fields, tenant storage paths, and account internals
 * from becoming an accidental supported API contract.
 */
public class ServiceCustomerSummary {
    private final int id;
    private final String name;
    private final String description;
    private final String email;
    private final String serviceStatus;
    private final Long registrationTime;
    private final Long lastLoginTime;
    private final long deviceCount;
    private final long userCount;

    public ServiceCustomerSummary(Customer customer, long deviceCount, long userCount) {
        this.id = customer.getId();
        this.name = customer.getName();
        this.description = customer.getDescription();
        this.email = customer.getEmail();
        this.serviceStatus = customer.getServiceStatus();
        this.registrationTime = customer.getRegistrationTime();
        this.lastLoginTime = customer.getLastLoginTime();
        this.deviceCount = deviceCount;
        this.userCount = userCount;
    }

    public int getId() { return id; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public String getEmail() { return email; }
    public String getServiceStatus() { return serviceStatus; }
    public Long getRegistrationTime() { return registrationTime; }
    public Long getLastLoginTime() { return lastLoginTime; }
    public long getDeviceCount() { return deviceCount; }
    public long getUserCount() { return userCount; }
}
