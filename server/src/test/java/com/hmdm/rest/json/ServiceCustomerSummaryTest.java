/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.rest.json;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.persistence.domain.Customer;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The supported Service Mode customer representation must not accidentally expose the legacy entity's internals. */
public class ServiceCustomerSummaryTest {
    @Test
    public void serializationContainsOnlyOperatorContractFields() throws Exception {
        Customer customer = new Customer();
        customer.setId(9);
        customer.setName("Addison family");
        customer.setEmail("parent@example.test");
        customer.setFilesDir("tenant-storage-path");
        customer.setPrefix("legacy-prefix");
        customer.setServiceStatus("active");

        String json = new ObjectMapper().writeValueAsString(new ServiceCustomerSummary(customer, 2, 1));

        assertTrue(json.contains("Addison family"));
        assertTrue(json.contains("deviceCount"));
        assertFalse(json.contains("tenant-storage-path"));
        assertFalse(json.contains("legacy-prefix"));
        assertFalse(json.contains("filesDir"));
        assertFalse(json.contains("customerStatus"));
    }
}
