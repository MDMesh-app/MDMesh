/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.persistence;

/** A deliberate customer-plan refusal, distinct from an unexpected persistence failure. */
public class ServiceQuotaExceededException extends RuntimeException {
    private final String errorCode;

    public ServiceQuotaExceededException(String errorCode) {
        super(errorCode);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
