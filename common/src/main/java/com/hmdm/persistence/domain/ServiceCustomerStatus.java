/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence.domain;

/** The deliberately small management state of a non-master customer in a shared installation. */
public enum ServiceCustomerStatus {
    ACTIVE("active"),
    SUSPENDED("suspended");

    private final String value;

    ServiceCustomerStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static boolean isValid(String value) {
        return ACTIVE.value.equals(value) || SUSPENDED.value.equals(value);
    }
}
