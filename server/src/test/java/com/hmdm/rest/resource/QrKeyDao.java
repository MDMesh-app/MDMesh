/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Configuration;

import java.util.function.Function;

/** An UnsecureDAO with no database whose legacy QR-key lookup is the given function, for QRCodeResource tests. */
final class QrKeyDao {

    private QrKeyDao() {
    }

    static UnsecureDAO of(Function<String, Configuration> lookup) {
        return new UnsecureDAO(null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                "/nonexistent-mdmesh-test-files", 2, "com.hmdm.launcher") {
            @Override
            public Configuration getLegacyConfigurationByQRCodeKey(String id) {
                return lookup.apply(id);
            }
        };
    }
}
