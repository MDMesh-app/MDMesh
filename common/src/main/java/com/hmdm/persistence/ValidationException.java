/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

/**
 * Domain validation refusal carrying a client-facing error key (never raw English text).
 */
public class ValidationException extends IllegalArgumentException {

    private final String errorKey;

    public ValidationException(String errorKey) {
        super(errorKey);
        this.errorKey = errorKey;
    }

    public String getErrorKey() {
        return errorKey;
    }
}
