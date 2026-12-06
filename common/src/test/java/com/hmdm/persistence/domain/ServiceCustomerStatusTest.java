/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence.domain;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ServiceCustomerStatusTest {

    @Test
    public void acceptsOnlyTheSupportedPersistentValues() {
        assertTrue(ServiceCustomerStatus.isValid("active"));
        assertTrue(ServiceCustomerStatus.isValid("suspended"));
        assertFalse(ServiceCustomerStatus.isValid(null));
        assertFalse(ServiceCustomerStatus.isValid("customer.active"));
        assertFalse(ServiceCustomerStatus.isValid("deleted"));
    }
}
