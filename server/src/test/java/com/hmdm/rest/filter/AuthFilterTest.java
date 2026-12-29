/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.filter;

import com.hmdm.persistence.UserDAO;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.security.Actor;
import com.hmdm.security.ConsoleSession;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.FakeSessions;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.servlet.FilterChain;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * {@link AuthFilter} session verification against {@link UserDAO} and {@link ConsoleSession}: deleted accounts,
 * stale tokens, forced password resets, valid sessions, and revoked impersonation.
 */
public class AuthFilterTest {

    private static final int ORG_ADMIN_ROLE_ID = 2;
    private static final int USER_ROLE_ID = 3;

    private final Map<Integer, User> users = new LinkedHashMap<>();
    private Runnable onNextFindById;
    private AuthFilter filter;

    @Before
    public void setUp() {
        Fakes.FakeMapper<UserMapper> mapper = new Fakes.FakeMapper<>(UserMapper.class);
        mapper.answer("findById", args -> {
            if (onNextFindById != null) {
                Runnable hook = onNextFindById;
                onNextFindById = null;
                hook.run();
            }
            Integer id = (Integer) args[0];
            return id == null ? null : users.get(id);
        });
        UserDAO userDAO = new UserDAO(mapper.mapper, ORG_ADMIN_ROLE_ID);
        filter = new AuthFilter(userDAO);
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void deletedUserWithActiveSessionReturns403EndsSessionAndReleasesContext() throws Exception {
        User stored = addUser(11, 2, "operator", "token-11", false, USER_ROLE_ID);
        FakeSessions sessions = new FakeSessions();
        ConsoleSession.start(sessions.request(), copyOf(stored));
        FakeSessions.Session session = sessions.current();

        users.remove(stored.getId());

        Outcome outcome = runFilter(sessions);

        assertEquals(Integer.valueOf(403), outcome.errorStatus);
        assertTrue("obsolete session must be ended", session.invalidated);
        assertFalse("filter chain must not run for a deleted user", outcome.chainCalled);
        assertNull("SecurityContext must be released", SecurityContext.get());
    }

    @Test
    public void deletedUserWithActiveImpersonatedSessionReturns403EndsSessionAndReleasesContext() throws Exception {
        User admin = addUser(1, 1, "admin", "token-1", true, 1);
        User target = addUser(11, 2, "operator", "token-11", false, USER_ROLE_ID);
        FakeSessions sessions = new FakeSessions();
        ConsoleSession.startImpersonated(sessions.request(), copyOf(target), admin);
        FakeSessions.Session session = sessions.current();

        users.remove(target.getId());

        Outcome outcome = runFilter(sessions);

        assertEquals(Integer.valueOf(403), outcome.errorStatus);
        assertTrue("obsolete impersonated session must be ended", session.invalidated);
        assertFalse("filter chain must not run for a deleted user", outcome.chainCalled);
        assertNull("SecurityContext must be released", SecurityContext.get());
    }

    @Test
    public void deletedUserWhenSessionEndedConcurrentlyStillReturns403AndReleasesContext() throws Exception {
        User stored = addUser(11, 2, "operator", "token-11", false, USER_ROLE_ID);
        FakeSessions sessions = new FakeSessions();
        ConsoleSession.start(sessions.request(), copyOf(stored));
        FakeSessions.Session session = sessions.current();

        users.remove(stored.getId());
        onNextFindById = () -> session.proxy.invalidate();

        Outcome outcome = runFilter(sessions);

        assertEquals(Integer.valueOf(403), outcome.errorStatus);
        assertTrue(session.invalidated);
        assertFalse(outcome.chainCalled);
        assertNull(SecurityContext.get());
    }

    @Test
    public void sessionUserWithoutIdReturns403EndsSessionAndReleasesContext() throws Exception {
        User malformed = Fakes.user(11, 2);
        malformed.setId(null);
        malformed.setAuthToken("token-11");
        FakeSessions sessions = new FakeSessions();
        ConsoleSession.start(sessions.request(), malformed);
        FakeSessions.Session session = sessions.current();

        Outcome outcome = runFilter(sessions);

        assertEquals(Integer.valueOf(403), outcome.errorStatus);
        assertTrue(session.invalidated);
        assertFalse(outcome.chainCalled);
        assertNull(SecurityContext.get());
    }

    @Test
    public void staleAuthTokenReturns403DoesNotInvokeChainAndReleasesContext() throws Exception {
        User stored = addUser(11, 2, "operator", "token-old", false, USER_ROLE_ID);
        FakeSessions sessions = new FakeSessions();
        ConsoleSession.start(sessions.request(), copyOf(stored));

        stored.setAuthToken("token-new");

        Outcome outcome = runFilter(sessions);

        assertEquals(Integer.valueOf(403), outcome.errorStatus);
        assertFalse(outcome.chainCalled);
        assertNull(SecurityContext.get());
    }

    @Test
    public void missingAuthTokenReturns403DoesNotInvokeChainAndReleasesContext() throws Exception {
        User stored = addUser(11, 2, "operator", "token-11", false, USER_ROLE_ID);
        FakeSessions sessions = new FakeSessions();
        ConsoleSession.start(sessions.request(), copyOf(stored));

        stored.setAuthToken(null);
        Outcome dbNull = runFilter(sessions);
        assertEquals(Integer.valueOf(403), dbNull.errorStatus);
        assertFalse(dbNull.chainCalled);
        assertNull(SecurityContext.get());

        stored.setAuthToken("token-11");
        User sessionUser = copyOf(stored);
        sessionUser.setAuthToken(null);
        FakeSessions sessionNullTokens = new FakeSessions();
        ConsoleSession.start(sessionNullTokens.request(), sessionUser);
        Outcome sessionNull = runFilter(sessionNullTokens);
        assertEquals(Integer.valueOf(403), sessionNull.errorStatus);
        assertFalse(sessionNull.chainCalled);
        assertNull(SecurityContext.get());
    }

    @Test
    public void passwordResetRequiredReturns403DoesNotInvokeChainAndReleasesContext() throws Exception {
        User stored = addUser(11, 2, "operator", "token-11", false, USER_ROLE_ID);
        FakeSessions sessions = new FakeSessions();
        ConsoleSession.start(sessions.request(), copyOf(stored));

        stored.setPasswordReset(true);

        Outcome outcome = runFilter(sessions);

        assertEquals(Integer.valueOf(403), outcome.errorStatus);
        assertFalse(outcome.chainCalled);
        assertNull(SecurityContext.get());
    }

    @Test
    public void validSessionRunsChainWithFreshDbUserAndReleasesContextAfterward() throws Exception {
        User stored = addUser(11, 2, "operator", "token-11", false, USER_ROLE_ID);
        User sessionCopy = copyOf(stored);
        sessionCopy.setName("Stale Session Name");
        stored.setName("Fresh DB Name");

        FakeSessions sessions = new FakeSessions();
        ConsoleSession.start(sessions.request(), sessionCopy);

        Outcome outcome = runFilter(sessions);

        assertNull("no error status for valid session", outcome.errorStatus);
        assertTrue("filter chain must run", outcome.chainCalled);
        assertSame("SecurityContext must carry fresh DB user", stored, outcome.chainUser);
        assertEquals("Fresh DB Name", outcome.chainUser.getName());
        assertNotNull("session markers must be set on request", outcome.chainMarkers);
        assertFalse(outcome.chainMarkers.impersonated);
        assertNull("SecurityContext must be released after doFilter", SecurityContext.get());
    }

    @Test
    public void expiredOrRevokedImpersonationReturns403EndsSessionAndReleasesContext() throws Exception {
        // Case 1: impersonator's auth token rotated (revoked / password changed)
        User admin = addUser(1, 1, "admin", "admin-token-1", true, 1);
        User target = addUser(11, 2, "operator", "token-11", false, USER_ROLE_ID);
        FakeSessions rotated = new FakeSessions();
        ConsoleSession.startImpersonated(rotated.request(), copyOf(target), admin);
        FakeSessions.Session rotatedSession = rotated.current();

        admin.setAuthToken("admin-token-2");
        Outcome rotatedOutcome = runFilter(rotated);

        assertEquals(Integer.valueOf(403), rotatedOutcome.errorStatus);
        assertTrue("revoked impersonation session must be ended", rotatedSession.invalidated);
        assertFalse(rotatedOutcome.chainCalled);
        assertNull(SecurityContext.get());

        // Case 2: impersonator deleted
        admin.setAuthToken("admin-token-2");
        FakeSessions deletedImpersonator = new FakeSessions();
        ConsoleSession.startImpersonated(deletedImpersonator.request(), copyOf(target), admin);
        FakeSessions.Session deletedImpersonatorSession = deletedImpersonator.current();

        users.remove(admin.getId());
        Outcome deletedOutcome = runFilter(deletedImpersonator);

        assertEquals(Integer.valueOf(403), deletedOutcome.errorStatus);
        assertTrue("deleted impersonator session must be ended", deletedImpersonatorSession.invalidated);
        assertFalse(deletedOutcome.chainCalled);
        assertNull(SecurityContext.get());
    }

    @Test
    public void validImpersonatedSessionRunsChainWithDbUserAndImpersonatorThenReleasesContext() throws Exception {
        User admin = addUser(1, 1, "admin", "admin-token", true, 1);
        User target = addUser(11, 2, "operator", "token-11", false, USER_ROLE_ID);
        FakeSessions sessions = new FakeSessions();
        ConsoleSession.startImpersonated(sessions.request(), copyOf(target), admin);

        Outcome outcome = runFilter(sessions);

        assertNull(outcome.errorStatus);
        assertTrue(outcome.chainCalled);
        assertSame(target, outcome.chainUser);
        assertEquals(new Actor("support", 1, "admin", "operator"), outcome.chainActor);
        assertTrue(outcome.chainImpersonated);
        assertNull(SecurityContext.get());
    }

    // ---- helpers ----------------------------------------------------------------------------------------------------

    private static final class Outcome {
        Integer errorStatus;
        boolean chainCalled;
        User chainUser;
        Actor chainActor;
        ConsoleSession.Markers chainMarkers;
        boolean chainImpersonated;
    }

    private Outcome runFilter(FakeSessions sessions) throws Exception {
        Outcome outcome = new Outcome();
        HttpServletRequest request = sessions.request();
        HttpServletResponse response = (HttpServletResponse) Proxy.newProxyInstance(
                AuthFilterTest.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, method, args) -> {
                    if ("sendError".equals(method.getName())) {
                        outcome.errorStatus = (Integer) args[0];
                    }
                    return null;
                });
        FilterChain chain = (req, res) -> {
            outcome.chainCalled = true;
            SecurityContext ctx = SecurityContext.get();
            outcome.chainUser = ctx == null ? null : ctx.getCurrentUser().orElse(null);
            outcome.chainActor = Actor.current();
            outcome.chainMarkers = (ConsoleSession.Markers) req.getAttribute(ConsoleSession.MARKERS);
            outcome.chainImpersonated = ConsoleSession.isImpersonated((HttpServletRequest) req);
        };
        filter.doFilter(request, response, chain);
        return outcome;
    }

    private User addUser(int id, int customerId, String login, String authToken, boolean superAdmin, int roleId) {
        User u = superAdmin ? Fakes.superAdmin(id, customerId) : Fakes.user(id, customerId);
        u.setLogin(login);
        u.setAuthToken(authToken);
        UserRole role = u.getUserRole();
        role.setId(roleId);
        users.put(id, u);
        return u;
    }

    private static User copyOf(User source) {
        User copy = new User();
        copy.setId(source.getId());
        copy.setCustomerId(source.getCustomerId());
        copy.setLogin(source.getLogin());
        copy.setName(source.getName());
        copy.setAuthToken(source.getAuthToken());
        copy.setPasswordReset(source.isPasswordReset());
        copy.setUserRole(source.getUserRole());
        return copy;
    }
}
