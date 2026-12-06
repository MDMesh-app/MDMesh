/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.rest.resource;

import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SharedResourceDeletionTest {
    @After public void release() {
        SecurityContext.release();
    }

    @Test
    public void aSharedUserCannotDeleteEvenWithTheBroaderEditPermissions() {
        SecurityContext.init(Fakes.user(9, 3, "copy_config", "edit_applications", "edit_application_versions"));
        SecurityContext.get().setResourceDeletionAllowed(false);

        // No DAOs are supplied: the routes must reject the request before a lookup or write.
        String denied = Response.PERMISSION_DENIED().getMessage();
        ApplicationResource apps = new ApplicationResource();
        assertEquals(denied, apps.removeApplication(7).getMessage());
        assertEquals(denied, apps.removeApplicationVersion(8).getMessage());
        assertEquals(denied, new ConfigurationResource().removeConfiguration(9).getMessage());
    }
}
