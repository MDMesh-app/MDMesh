/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.plugins.audit.rest.filter;

import org.junit.Test;

import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Service Mode lifecycle routes must be auditable and never accidentally match a broader legacy customer rule. */
public class ServiceCustomerAuditTest {
    @Test
    public void serviceCustomerLifecycleRoutesHaveSpecificAuditRules() {
        assertEquals(Optional.of(ResourceAuditInfo.CREATE_SERVICE_CUSTOMER),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/service/customers"));
        assertEquals(Optional.of(ResourceAuditInfo.UPDATE_SERVICE_CUSTOMER),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/service/customers/42/suspend"));
        assertEquals(Optional.of(ResourceAuditInfo.UPDATE_SERVICE_CUSTOMER),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/service/customers/42/resume/"));
        assertEquals(Optional.of(ResourceAuditInfo.TERMINATE_SERVICE_CUSTOMER),
                ResourceAuditInfo.findAuditInfo("DELETE", "/rest/private/service/customers/42"));
        assertTrue(!ResourceAuditInfo.findAuditInfo("POST", "/rest/private/service/customers/42/export").isPresent());
        assertTrue(!ResourceAuditInfo.findAuditInfo("POST", "/rest/private/service/customers/42/unknown").isPresent());
    }
}
