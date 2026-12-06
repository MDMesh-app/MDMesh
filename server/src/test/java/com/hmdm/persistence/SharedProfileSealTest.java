/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.persistence;

import com.hmdm.persistence.domain.SharedOperatingProfile;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SharedProfileSealTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void promotionStillSealsTheInstallAfterAnOlderDatabaseIsRestored() throws Exception {
        File base = temp.newFolder();
        Fakes.FakeMapper<CustomerMapper> database = new Fakes.FakeMapper<>(CustomerMapper.class)
                .answer("findSharedOperatingProfile", a -> "trusted-family")
                .answer("findSharedOperatingProfileSealedAt", a -> null)
                .answer("updateSharedOperatingProfile", a -> 1);
        SecurityContext.init(Fakes.superAdmin(1, 1));
        try {
            CustomerDAO original = dao(base, database);
            assertFalse(original.updateSharedOperatingProfile(SharedOperatingProfile.TRUSTED_FAMILY));
            assertTrue(original.updateSharedOperatingProfile(SharedOperatingProfile.SERVICE_PROVIDER));
            assertTrue(new File(base, "service-provider.seal").isFile());
            assertEquals(SharedOperatingProfile.SERVICE_PROVIDER, dao(base, database).sharedOperatingProfile());
        } finally {
            SecurityContext.release();
        }
    }

    private static CustomerDAO dao(File base, Fakes.FakeMapper<CustomerMapper> database) {
        UserDAO users = new UserDAO(new Fakes.FakeMapper<>(UserMapper.class).mapper, 2);
        CustomerDAO dao = new CustomerDAO(database.mapper, null, null, null, users, null, null, "unused", 2, null);
        dao.configureServiceProviderSeal(base.getPath());
        return dao;
    }
}
