/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.security;

import com.hmdm.persistence.domain.User;
import org.junit.After;
import org.junit.Test;

import static com.hmdm.testsupport.Fakes.superAdmin;
import static com.hmdm.testsupport.Fakes.user;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Who a command or an enrollment token is recorded as created by, from the request's security context. */
public class ActorTest {

    private static final Actor SERVER = new Actor("server", null, null, null);

    @After
    public void releaseContext() {
        SecurityContext.release();
    }

    @Test
    public void withoutASignedInUserItIsTheServer() {
        assertEquals("a device check-in sets no context", SERVER, Actor.current());
        SecurityContext.init(7);                    // the legacy device paths: a customer, no user
        assertEquals(SERVER, Actor.current());
    }

    @Test
    public void aSignedInUserIsThatUser() {
        SecurityContext.init(user(5, 7));
        assertEquals(new Actor("user", 5, "user5", null), Actor.current());
    }

    @Test
    public void anAdminSignedInAsAnotherAccountOfTheCustomerIsTheAdminAsThatAccount() {
        SecurityContext.init(user(5, 7), user(9, 7, "settings"));
        assertEquals(new Actor("user", 9, "user9", "user5"), Actor.current());
    }

    @Test
    public void anAccountFromAnotherCustomerSignedInAsThisOneIsSupport() {
        SecurityContext.init(user(5, 7), superAdmin(1, 1));
        assertEquals(new Actor("support", 1, "user1", "user5"), Actor.current());
    }

    @Test
    public void loginsAreVisibleToSettingsHoldersAndSuperAdminsOnly() {
        assertFalse("no context", Actor.loginsVisible());
        assertFalse(visibleTo(user(5, 7)));
        assertFalse(visibleTo(user(5, 7, "edit_devices")));
        assertTrue(visibleTo(user(5, 7, "settings")));
        assertTrue(visibleTo(superAdmin(1, 1)));
    }

    @Test
    public void loginsFollowTheAccountActedAsNotTheOneWhoSignedIn() {
        SecurityContext.init(user(5, 7), superAdmin(1, 1));
        assertFalse(Actor.loginsVisible());
    }

    private static boolean visibleTo(User u) {
        SecurityContext.init(u);
        return Actor.loginsVisible();
    }
}
