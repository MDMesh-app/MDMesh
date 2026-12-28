/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.hmdm.auth.HmdmAuthInterface;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.persistence.mapper.CommonMapper;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.rest.filter.AuthFilter;
import com.hmdm.rest.json.AuthOptionsResponse;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.json.UserCredentials;
import com.hmdm.rest.json.view.user.UserView;
import com.hmdm.security.LoginThrottle;
import com.hmdm.service.EmailService;
import com.hmdm.service.RsaKeyService;
import com.hmdm.testsupport.FakeSessions;
import com.hmdm.testsupport.Fakes;
import com.hmdm.util.BackgroundTaskRunnerService;
import com.hmdm.util.PasswordResetTokens;
import org.junit.Before;
import org.junit.Test;

import javax.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** POST /public/auth/login and GET /public/auth/options. */
public class AuthResourceTest {

    private User stored;
    private Fakes.FakeMapper<UserMapper> users;
    private Fakes.FakeMapper<CommonMapper> settings;
    private AuthResource resource;

    @Before
    public void setUp() {
        stored = new User();
        stored.setId(1);
        stored.setLogin("admin");
        stored.setCustomerId(1);
        stored.setUserRole(new UserRole());
        stored.setAuthToken("session-token");

        users = new Fakes.FakeMapper<>(UserMapper.class);
        settings = new Fakes.FakeMapper<>(CommonMapper.class);
        Fakes.FakeMapper<CustomerMapper> customers = new Fakes.FakeMapper<>(CustomerMapper.class);
        UnsecureDAO unsecureDAO = new UnsecureDAO(null, users.mapper, null, settings.mapper, null, null, null, null,
                null, null, null, null, customers.mapper, null, ".", 2, "com.hmdm.launcher");
        HmdmAuthInterface auth = new HmdmAuthInterface() {
            @Override
            public User findUser(String login) {
                return "admin".equals(login) ? stored : null;
            }

            @Override
            public boolean authenticate(User user, String password) {
                return "right".equals(password);
            }
        };
        BackgroundTaskRunnerService tasks = new BackgroundTaskRunnerService() {
            @Override
            public void submitTask(Runnable task) {
            }
        };
        EmailService email = new EmailService("smtp.example.com", 25, false, false, "", "", "", "", "mdm@localhost",
                "", "", "", "");
        newResource = rsa -> new AuthResource(unsecureDAO, null, unsecureDAO, tasks, email, rsa, rsa != null, auth,
                new LoginThrottle("", true, "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                        "https://mdm.example.com"));
        resource = newResource.apply(null);
    }

    /** An AuthResource built as in {@link #setUp}; with an RSA key service, it takes passwords encrypted (transmit.password). */
    private java.util.function.Function<RsaKeyService, AuthResource> newResource;

    /** A 1024-bit key: answers "right" for any ciphertext and records each one it is asked to decrypt. */
    private static class FakeRsa extends RsaKeyService {
        final java.util.List<byte[]> decrypted = new java.util.ArrayList<>();

        FakeRsa() {
            super(".");
        }

        @Override
        public int blockBytes() {
            return 128;
        }

        @Override
        public String decrypt(byte[] encrypted) {
            decrypted.add(encrypted);
            return "right";
        }
    }

    private static String base64(int bytes) {
        return java.util.Base64.getEncoder().encodeToString(new byte[bytes]);
    }

    private static String repeat(char c, int n) {
        char[] chars = new char[n];
        java.util.Arrays.fill(chars, c);
        return new String(chars);
    }

    @Test
    public void theOptionsSayWhetherTheSessionCookieIsSecure() {
        // The console explains a sign-in over plain http that can't hold: an https base.url makes the cookie Secure.
        assertTrue(options("https://mdm.example.com").isHttps());
        assertFalse(options("http://192.168.1.10:8080").isHttps());
        assertFalse(options(null).isHttps());
    }

    @Test
    public void theOptionsAdvertiseAuthV2() {
        assertEquals(Integer.valueOf(com.hmdm.util.PasswordUtil.AUTH_VERSION_V2),
                options("https://mdm.example.com").getAuthVersion());
    }

    @Test
    public void anUnsupportedAuthVersionIsRefused() {
        UserCredentials c = credentials("right");
        c.setAuthVersion(99);
        assertEquals(Response.ResponseStatus.ERROR, login(c, request()).getStatus());
    }

    private AuthOptionsResponse options(String baseUrl) {
        return (AuthOptionsResponse) resource.options(
                Fakes.servletContext(java.util.Collections.singletonMap("base.url", baseUrl))).getData();
    }

    @Test
    public void anEncryptedPasswordOfOneBlockOfTheKeyIsDecrypted() throws Exception {
        FakeRsa rsa = new FakeRsa();
        resource = newResource.apply(rsa);
        String block = base64(128);
        assertEquals(172, block.length());

        Response response = login(credentials(block), request());

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertEquals(1, rsa.decrypted.size());
        assertEquals(128, rsa.decrypted.get(0).length);
    }

    @Test
    public void aBlockWithoutItsLeadingZeroByteIsDecrypted() throws Exception {
        // Clients such as JSEncrypt drop a leading zero byte (about 1 sign-in in 128-256): 127 bytes, still 172
        // characters, ending in "=="
        FakeRsa rsa = new FakeRsa();
        resource = newResource.apply(rsa);
        String shortBlock = base64(127);
        assertEquals(172, shortBlock.length());
        assertTrue(shortBlock.endsWith("=="));

        Response response = login(credentials(shortBlock), request());

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertEquals(1, rsa.decrypted.size());
        assertEquals(127, rsa.decrypted.get(0).length);
    }

    @Test
    public void anEncryptedPasswordNotOneBlockOfTheKeyIsRefusedBeforeItIsDecoded() throws Exception {
        String block = base64(128);
        String[] refused = {
                repeat('A', 1024 * 1024),                       // well-formed base64, a megabyte
                repeat('A', 128) + "=",                         // 129 characters
                base64(126), base64(130),                       // 168 and 176 characters
                base64(129),                                    // 172 characters, unpadded: 129 bytes
                block.substring(0, 170) + "!=",                 // 172 characters, not all base64
                block.substring(0, 170) + "-=",                 // base64url's alphabet
                block.substring(0, 171) + " ",
                base64(127).substring(0, 171) + "A",            // 127 bytes' length, padding replaced
                base64(126) + "A==A",                           // 172 characters, padding in the middle
                "=" + block.substring(1),
                "not base64!", "", null};
        for (int i = 0; i < refused.length; i++) {
            FakeRsa rsa = new FakeRsa();
            resource = newResource.apply(rsa);

            Response response = login(credentials(refused[i]), request());

            assertEquals("case " + i, Response.ResponseStatus.ERROR, response.getStatus());
            assertTrue("case " + i, rsa.decrypted.isEmpty());
        }
    }

    @Test
    public void aKeyThatCannotBeReadDecryptsNothing() throws Exception {
        FakeRsa rsa = new FakeRsa() {
            @Override
            public int blockBytes() {
                return 0;
            }
        };
        resource = newResource.apply(rsa);

        Response response = login(credentials(base64(128)), request());

        assertEquals(Response.ResponseStatus.ERROR, response.getStatus());
        assertTrue(rsa.decrypted.isEmpty());
    }

    @Test
    public void aRefusedEncryptedPasswordTakesAsLongAsAPasswordCheck() throws Exception {
        // An unknown login pays one bcrypt check; a password refused for its shape must too, or the time tells the
        // login exists. The two are timed in turn, so a slow moment of the machine weighs on both.
        long check = Long.MAX_VALUE;
        long refused = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long start = System.nanoTime();
            com.hmdm.util.PasswordUtil.passwordMatch("not base64!", null);
            check = Math.min(check, System.nanoTime() - start);

            resource = newResource.apply(new FakeRsa());
            start = System.nanoTime();
            login(credentials("not base64!"), request());
            refused = Math.min(refused, System.nanoTime() - start);
        }

        assertTrue("refused in " + refused + " ns, a check takes " + check + " ns", refused >= check / 2);
    }

    @Test
    public void aForcedChangeGetsAFreshLinkAtSignIn() throws Exception {
        stored.setPasswordReset(true);
        stored.setPasswordResetToken("seeded-by-the-installer");   // no issue time: expired

        Response response = login(credentials("right"), request());

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertEquals(1, users.callsTo("setPasswordResetToken").size());
        String token = ((UserView) response.getData()).getPasswordResetToken();
        assertNotEquals("seeded-by-the-installer", token);
        assertTrue(PasswordResetTokens.isFresh(stored, System.currentTimeMillis()));
        assertTrue("signing in changes neither the password nor the sessions",
                users.callsStartingWith("setNewPassword", "updatePassword").isEmpty());
    }

    @Test
    public void aFreshLinkIsKeptAtSignIn() throws Exception {
        stored.setPasswordReset(true);
        PasswordResetTokens.issue(stored, System.currentTimeMillis());
        String token = stored.getPasswordResetToken();

        Response response = login(credentials("right"), request());

        assertEquals(token, ((UserView) response.getData()).getPasswordResetToken());
        assertTrue(users.callsTo("setPasswordResetToken").isEmpty());
    }

    @Test
    public void aFirstSignInStoresOnlyTheAuthToken() throws Exception {
        stored.setAuthToken(null);
        stored.setPassword("hash");

        Response response = login(credentials("right"), request());

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertEquals(1, users.callsTo("setAuthToken").size());
        assertTrue(users.callsStartingWith("setNewPassword", "updatePassword", "setPasswordResetToken").isEmpty());
    }

    @Test
    public void aWrongPasswordIssuesNothing() throws Exception {
        stored.setPasswordReset(true);

        Response response = login(credentials("wrong"), request());

        assertEquals(Response.ResponseStatus.ERROR, response.getStatus());
        assertTrue(users.callsTo("setPasswordResetToken").isEmpty());
    }

    // ---- the limit on failed sign-ins ----------------------------------------------------------------------------------

    @Test
    public void tooManyFailedSignInsAreRefusedWithAKeyTheConsoleShows() throws Exception {
        long start = System.nanoTime();
        for (int i = 0; i < 10; i++) {
            Response r = login(credentials("wrong"), request("203.0.113.7"));
            assertEquals(Response.ResponseStatus.ERROR, r.getStatus());
            assertEquals("a failure reads as a wrong password", AuthResource.INVALID_CREDENTIALS, r.getMessage());
        }
        assertTrue("no failed sign-in sleeps", System.nanoTime() - start < 2_000_000_000L);

        Response refused = login(credentials("right"), request("203.0.113.7"));
        assertEquals(Response.ResponseStatus.ERROR, refused.getStatus());
        assertEquals(AuthResource.TOO_MANY_ATTEMPTS, refused.getMessage());

        assertEquals("the owner, elsewhere, still signs in", Response.ResponseStatus.OK,
                login(credentials("right"), request("198.51.100.1")).getStatus());
    }

    @Test
    public void aForwardedForFromAPublicPeerIsNotBelieved() throws Exception {
        // A client on the internet that reaches the server directly can't pick a new address per guess.
        for (int i = 0; i < 10; i++) {
            login(credentials("wrong"), request("203.0.113.7", "X-Forwarded-For", "10.9.9." + i));
        }
        assertEquals(AuthResource.TOO_MANY_ATTEMPTS,
                login(credentials("right"), request("203.0.113.7", "X-Forwarded-For", "10.9.9.99")).getMessage());
    }

    @Test
    public void behindTheEdgeEachClientCountsOnItsOwn() throws Exception {
        // Docker: every request comes from Caddy, which names the client in X-Forwarded-For.
        for (int i = 0; i < 10; i++) {
            login(credentials("wrong"), request("172.18.0.4", "X-Forwarded-For", "203.0.113.7"));
        }
        assertEquals(AuthResource.TOO_MANY_ATTEMPTS,
                login(credentials("right"), request("172.18.0.4", "X-Forwarded-For", "203.0.113.7")).getMessage());
        assertEquals(Response.ResponseStatus.OK,
                login(credentials("right"), request("172.18.0.4", "X-Forwarded-For", "198.51.100.1")).getStatus());
    }

    @Test
    public void aSuccessfulSignInDoesNotCountAgainstTheLimit() throws Exception {
        for (int i = 0; i < 30; i++) {
            assertEquals(Response.ResponseStatus.OK,
                    login(credentials("right"), request("203.0.113.7")).getStatus());
        }
    }

    @Test
    public void aSuccessfulSignInMarksTheBrowserKnownSoAnAttackerCantLockItOut() throws Exception {
        assertEquals(Response.ResponseStatus.OK, login(credentials("right"), request("198.51.100.1")).getStatus());
        assertEquals(1, setCookies.size());
        String cookie = setCookies.get(0);
        assertTrue(cookie, cookie.startsWith(LoginThrottle.KNOWN_BROWSER_COOKIE + "="));
        assertTrue(cookie, cookie.contains("HttpOnly"));
        assertTrue("Secure on an https install", cookie.endsWith("; Secure"));
        String value = cookie.substring(cookie.indexOf('=') + 1, cookie.indexOf(';'));

        // Failed sign-ins for the account from many addresses: new browsers are refused, the owner's isn't.
        for (int i = 0; i < 40; i++) {
            login(credentials("wrong"), request("203.0.113." + i));
        }
        assertEquals(AuthResource.TOO_MANY_ATTEMPTS,
                login(credentials("right"), request("198.51.100.2")).getMessage());
        assertEquals("the browser, from an address new to the account", Response.ResponseStatus.OK,
                login(credentials("right"), request("198.51.100.3", "Cookie:" + LoginThrottle.KNOWN_BROWSER_COOKIE, value))
                        .getStatus());
        assertEquals("the address it signed in from, without the cookie", Response.ResponseStatus.OK,
                login(credentials("right"), request("198.51.100.1")).getStatus());
    }

    @Test
    public void aRefusalIsTheSameWhicheverLimitRefused() throws Exception {
        for (int i = 0; i < 10; i++) {
            login(credentials("wrong"), request("203.0.113.7"));   // the address's limit
        }
        for (int i = 0; i < 40; i++) {
            login(credentials("wrong"), request("198.51.100." + i));   // the account's limit
        }
        Response byAddress = login(credentials("right"), request("203.0.113.7"));
        Response byAccount = login(credentials("right"), request("192.0.2.1"));
        assertEquals(AuthResource.TOO_MANY_ATTEMPTS, byAddress.getMessage());
        assertEquals(byAddress.getStatus(), byAccount.getStatus());
        assertEquals(byAddress.getMessage(), byAccount.getMessage());
    }

    // ---- the session -------------------------------------------------------------------------------------------------

    @Test
    public void aSignInStartsAFreshSession() throws Exception {
        FakeSessions sessions = new FakeSessions();
        FakeSessions.Session before = sessions.existing("given-before-sign-in");
        before.attributes.put("left-over", "x");

        Response response = login(credentials("right"), request(sessions, "198.51.100.1"));

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        FakeSessions.Session after = sessions.current();
        assertNotNull(after);
        assertNotEquals("the session id changes at sign-in", "given-before-sign-in", after.id);
        assertTrue("the session from before ends", before.invalidated);
        assertSame("the new session holds the signed-in user", stored, after.attributes.get(AuthFilter.sessionCredentials));
        assertFalse("nothing from before is carried over", after.attributes.containsKey("left-over"));
    }

    @Test
    public void aSignInWithoutASessionOpensOne() throws Exception {
        FakeSessions sessions = new FakeSessions();

        login(credentials("right"), request(sessions, "198.51.100.1"));

        assertEquals(1, sessions.created);
        assertSame(stored, sessions.current().attributes.get(AuthFilter.sessionCredentials));
    }

    @Test
    public void settingsCarriedOverWithTwoFactorChangeNothingAtSignIn() throws Exception {
        // A database carried over from Headwind can say twoFactor; MDMesh has no second step, so the password signs in
        com.hmdm.persistence.domain.Settings carried = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue("{\"twoFactor\": true, \"idleLogout\": 600}", com.hmdm.persistence.domain.Settings.class);
        settings.answer("getSettings", a -> carried);
        FakeSessions sessions = new FakeSessions();

        Response response = login(credentials("right"), request(sessions, "198.51.100.1"));

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertEquals(Integer.valueOf(600), ((UserView) response.getData()).getIdleLogout());
        assertEquals("the browser is known", 1, setCookies.size());
        assertEquals("no two-factor mark on the session", java.util.Collections.emptySet(),
                sessions.current().attributes.keySet().stream()
                        .filter(k -> k.toLowerCase().contains("twofactor")).collect(java.util.stream.Collectors.toSet()));
        assertSame(stored, sessions.current().attributes.get(AuthFilter.sessionCredentials));
    }

    @Test
    public void aFailedSignInNeitherOpensNorEndsASession() throws Exception {
        FakeSessions none = new FakeSessions();
        login(credentials("wrong"), request(none, "198.51.100.1"));
        assertEquals("a wrong password opens no session", 0, none.created);

        FakeSessions unknown = new FakeSessions();
        UserCredentials nobody = credentials("right");
        nobody.setLogin("nobody");
        login(nobody, request(unknown, "198.51.100.1"));
        assertEquals("nor an unknown login", 0, unknown.created);

        FakeSessions signedIn = new FakeSessions();
        FakeSessions.Session mine = signedIn.existing("signed-in");
        mine.attributes.put(AuthFilter.sessionCredentials, stored);
        login(credentials("wrong"), request(signedIn, "198.51.100.1"));
        assertFalse("a wrong password leaves a signed-in session alone", mine.invalidated);
        assertSame(mine, signedIn.current());
        assertSame(stored, mine.attributes.get(AuthFilter.sessionCredentials));
    }

    @Test
    public void aRefusedSignInNeitherOpensNorEndsASession() throws Exception {
        for (int i = 0; i < 10; i++) {
            login(credentials("wrong"), request("203.0.113.7"));
        }
        FakeSessions sessions = new FakeSessions();
        FakeSessions.Session mine = sessions.existing("signed-in");

        Response refused = login(credentials("right"), request(sessions, "203.0.113.7"));

        assertEquals(AuthResource.TOO_MANY_ATTEMPTS, refused.getMessage());
        assertFalse(mine.invalidated);
        assertEquals(0, sessions.created);
    }

    @Test
    public void theLimitStillAppliesAcrossNewSessions() throws Exception {
        // The limit is per address and account, not per session: a new session per guess changes nothing.
        for (int i = 0; i < 10; i++) {
            FakeSessions sessions = new FakeSessions();
            sessions.existing("guess-" + i);
            login(credentials("wrong"), request(sessions, "203.0.113.7"));
        }
        assertEquals(AuthResource.TOO_MANY_ATTEMPTS,
                login(credentials("right"), request("203.0.113.7")).getMessage());
    }

    private final java.util.List<String> setCookies = new java.util.ArrayList<>();

    private Response login(UserCredentials c, HttpServletRequest r) {
        javax.servlet.http.HttpServletResponse response = (javax.servlet.http.HttpServletResponse) Proxy.newProxyInstance(
                AuthResourceTest.class.getClassLoader(), new Class<?>[]{javax.servlet.http.HttpServletResponse.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("addHeader") && "Set-Cookie".equals(args[0])) {
                        setCookies.add((String) args[1]);
                    }
                    return null;
                });
        return resource.login(c, r, response);
    }

    private static UserCredentials credentials(String password) {
        UserCredentials c = new UserCredentials();
        c.setLogin("admin");
        c.setPassword(password);
        return c;
    }

    private static HttpServletRequest request() {
        return request("127.0.0.1");
    }

    private static HttpServletRequest request(String peer, String... headers) {
        return request(new FakeSessions(), peer, headers);
    }

    private static HttpServletRequest request(FakeSessions sessions, String peer, String... headers) {
        java.util.Map<String, String> h = new java.util.HashMap<>();
        for (int i = 0; i < headers.length; i += 2) {
            h.put(headers[i], headers[i + 1]);
        }
        return (HttpServletRequest) Proxy.newProxyInstance(AuthResourceTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getCookies": {
                            java.util.List<javax.servlet.http.Cookie> cookies = new java.util.ArrayList<>();
                            h.forEach((k, v) -> {
                                if (k.startsWith("Cookie:")) {
                                    cookies.add(new javax.servlet.http.Cookie(k.substring(7), v));
                                }
                            });
                            return cookies.isEmpty() ? null : cookies.toArray(new javax.servlet.http.Cookie[0]);
                        }
                        case "getSession": return sessions.getSession(args);
                        case "getRemoteAddr": return peer;
                        case "getHeader": return h.get((String) args[0]);
                        case "getHeaders": return h.containsKey((String) args[0])
                                ? java.util.Collections.enumeration(java.util.Collections.singletonList(h.get((String) args[0])))
                                : java.util.Collections.emptyEnumeration();
                        default: return null;
                    }
                });
    }
}
