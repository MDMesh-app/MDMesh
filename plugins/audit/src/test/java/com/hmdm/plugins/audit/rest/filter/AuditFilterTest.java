/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.plugins.audit.rest.filter;

import com.hmdm.plugin.persistence.mapper.PluginMapper;
import com.hmdm.plugin.service.PluginStatusCache;
import com.hmdm.plugins.audit.AuditPluginConfigurationImpl;
import com.hmdm.plugins.audit.persistence.AuditDAO;
import com.hmdm.plugins.audit.persistence.domain.AuditLogRecord;
import com.hmdm.util.BackgroundTaskRunnerService;
import org.junit.Test;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies {@link AuditFilter} propagates downstream exceptions cleanly without swallowing them, records honest
 * failure audit entries, preserves committed responses, and never lets audit-recording failures mask the original
 * downstream exception.
 */
public class AuditFilterTest {

    private static final String AUDITED_URI = "/rest/private/users";
    private static final String AUDITED_JWT_LOGIN_URI = "/rest/public/jwt/login";
    private static final String UNMATCHED_URI = "/rest/private/not-audited";
    private static final byte[] BODY = "{\"login\":\"alice\",\"password\":\"s3cret\"}".getBytes(StandardCharsets.UTF_8);

    @Test
    public void matchedNonGetPropagatesServletIoRuntimeAndErrorWithFailureAuditRecord() throws Exception {
        Throwable[] failures = {
                new ServletException("downstream servlet boom"),
                new IOException("downstream io boom"),
                new IllegalStateException("downstream runtime boom"),
                new AssertionError("downstream error boom")
        };

        for (Throwable expected : failures) {
            List<AuditLogRecord> stored = new ArrayList<>();
            AuditFilter filter = filter(false, stored, null);
            AtomicInteger chainCalls = new AtomicInteger();
            ResponseRecorder response = new ResponseRecorder();

            FilterChain chain = (req, res) -> {
                chainCalls.incrementAndGet();
                rethrow(expected);
            };

            Throwable actual = catchThrowable(() ->
                    filter.doFilter(request("PUT", AUDITED_URI, BODY, null), response.proxy(), chain));

            assertSame(expected.getClass().getSimpleName() + " must propagate", expected, actual);
            assertEquals("chain must be invoked once", 1, chainCalls.get());
            assertEquals("one audit record recorded", 1, stored.size());
            assertEquals("plugin.audit.action.update.user", stored.get(0).getAction());
            assertEquals("failed request must not record success errorCode=0",
                    Integer.valueOf(2), stored.get(0).getErrorCode());
            assertEquals("must not manufacture sendError", 0, response.sendErrorCalls);
            assertEquals("must not reset response", 0, response.resetCalls);
        }
    }

    @Test
    public void matchedNonGetThrowingAfterStatus200RecordsFailureNotSuccess() throws Exception {
        // Covers both checkResponse=true (UPDATE_USER) and checkResponse=false (JWT_LOGIN)
        String[][] cases = {
                {"PUT", AUDITED_URI, "plugin.audit.action.update.user"},
                {"POST", AUDITED_JWT_LOGIN_URI, "plugin.audit.action.jwt.login"}
        };

        for (String[] testCase : cases) {
            List<AuditLogRecord> stored = new ArrayList<>();
            AuditFilter filter = filter(false, stored, null);
            AtomicInteger chainCalls = new AtomicInteger();
            RuntimeException expected = new IllegalStateException("post-200 failure");
            ResponseRecorder response = new ResponseRecorder();

            FilterChain chain = (req, res) -> {
                chainCalls.incrementAndGet();
                HttpServletResponse httpRes = (HttpServletResponse) res;
                httpRes.setStatus(200);
                httpRes.getOutputStream().write("{\"status\":\"OK\"}".getBytes(StandardCharsets.UTF_8));
                throw expected;
            };

            Throwable actual = catchThrowable(() ->
                    filter.doFilter(request(testCase[0], testCase[1], BODY, null), response.proxy(), chain));

            assertSame(expected, actual);
            assertEquals(1, chainCalls.get());
            assertEquals(1, stored.size());
            assertEquals(testCase[2], stored.get(0).getAction());
            assertEquals("exception after 200 OK must still record errorCode=2",
                    Integer.valueOf(2), stored.get(0).getErrorCode());
        }
    }

    @Test
    public void unmatchedNonGetPropagatesExceptionsWithoutAuditing() throws Exception {
        Throwable[] failures = {
                new ServletException("unmatched servlet boom"),
                new IOException("unmatched io boom"),
                new RuntimeException("unmatched runtime boom")
        };

        for (Throwable expected : failures) {
            List<AuditLogRecord> stored = new ArrayList<>();
            AuditFilter filter = filter(false, stored, null);
            AtomicInteger chainCalls = new AtomicInteger();
            ResponseRecorder response = new ResponseRecorder();

            FilterChain chain = (req, res) -> {
                chainCalls.incrementAndGet();
                rethrow(expected);
            };

            Throwable actual = catchThrowable(() ->
                    filter.doFilter(request("POST", UNMATCHED_URI, BODY, null), response.proxy(), chain));

            assertSame(expected, actual);
            assertEquals(1, chainCalls.get());
            assertTrue("unmatched request must not create audit record", stored.isEmpty());
        }
    }

    @Test
    public void getAndDisabledAuditPluginBypassAuditingCleanly() throws Exception {
        // GET request bypasses auditing and propagates normally
        List<AuditLogRecord> storedOnGet = new ArrayList<>();
        AuditFilter enabledFilter = filter(false, storedOnGet, null);
        AtomicInteger getCalls = new AtomicInteger();
        ResponseRecorder getResponse = new ResponseRecorder();
        enabledFilter.doFilter(request("GET", AUDITED_URI, new byte[0], null), getResponse.proxy(), (req, res) -> {
            getCalls.incrementAndGet();
            ((HttpServletResponse) res).setStatus(200);
        });
        assertEquals(1, getCalls.get());
        assertTrue(storedOnGet.isEmpty());

        // GET request still propagates downstream exceptions
        IOException getBoom = new IOException("get failed");
        Throwable actualGetBoom = catchThrowable(() ->
                enabledFilter.doFilter(request("GET", AUDITED_URI, new byte[0], null), new ResponseRecorder().proxy(),
                        (req, res) -> {
                            throw getBoom;
                        }));
        assertSame(getBoom, actualGetBoom);

        // Disabled plugin bypasses auditing for matched non-GET and passes through cleanly
        List<AuditLogRecord> storedWhenDisabled = new ArrayList<>();
        AuditFilter disabledFilter = filter(true, storedWhenDisabled, null);
        AtomicInteger disabledCalls = new AtomicInteger();
        disabledFilter.doFilter(request("PUT", AUDITED_URI, BODY, null), new ResponseRecorder().proxy(), (req, res) -> {
            disabledCalls.incrementAndGet();
            ((HttpServletResponse) res).setStatus(200);
        });
        assertEquals(1, disabledCalls.get());
        assertTrue(storedWhenDisabled.isEmpty());

        // Disabled plugin still propagates downstream exceptions
        ServletException disabledBoom = new ServletException("disabled plugin downstream failed");
        Throwable actualDisabledBoom = catchThrowable(() ->
                disabledFilter.doFilter(request("PUT", AUDITED_URI, BODY, null), new ResponseRecorder().proxy(),
                        (req, res) -> {
                            throw disabledBoom;
                        }));
        assertSame(disabledBoom, actualDisabledBoom);
        assertTrue(storedWhenDisabled.isEmpty());
    }

    @Test
    public void committedResponsePlusDownstreamThrowPropagatesWithoutResetOrSecondError() throws Exception {
        List<AuditLogRecord> stored = new ArrayList<>();
        AuditFilter filter = filter(false, stored, null);
        AtomicInteger chainCalls = new AtomicInteger();
        ResponseRecorder response = new ResponseRecorder();
        IOException expected = new IOException("stream aborted after commit");

        FilterChain chain = (req, res) -> {
            chainCalls.incrementAndGet();
            HttpServletResponse httpRes = (HttpServletResponse) res;
            httpRes.setStatus(200);
            httpRes.getOutputStream().write("{\"status\":\"OK\"}".getBytes(StandardCharsets.UTF_8));
            httpRes.flushBuffer();
            response.committed = true;
            throw expected;
        };

        Throwable actual = catchThrowable(() ->
                filter.doFilter(request("PUT", AUDITED_URI, BODY, null), response.proxy(), chain));

        assertSame(expected, actual);
        assertEquals(1, chainCalls.get());
        assertTrue("response remains committed", response.committed);
        assertEquals("must not reset committed response", 0, response.resetCalls);
        assertEquals("must not resetBuffer on committed response", 0, response.resetBufferCalls);
        assertEquals("must not call sendError on committed response", 0, response.sendErrorCalls);
        assertEquals("already-written body stays intact", "{\"status\":\"OK\"}", response.bodyAsString());
        assertEquals(1, stored.size());
        assertEquals("committed 200 followed by exception must record errorCode=2",
                Integer.valueOf(2), stored.get(0).getErrorCode());
    }

    @Test
    public void auditRecordConstructionFailureInFinallyDoesNotMaskDownstreamException() throws Exception {
        List<AuditLogRecord> stored = new ArrayList<>();
        AuditFilter filter = filter(false, stored, null);
        ServletException expected = new ServletException("downstream failed first");
        IllegalStateException sessionError = new IllegalStateException("Session already invalidated");

        HttpSession invalidatedSession = (HttpSession) Proxy.newProxyInstance(
                AuditFilterTest.class.getClassLoader(), new Class<?>[]{HttpSession.class},
                (p, m, a) -> {
                    if ("getAttribute".equals(m.getName()) && "credentials".equals(a[0])) {
                        throw sessionError;
                    }
                    return null;
                });

        Throwable actual = catchThrowable(() ->
                filter.doFilter(request("PUT", AUDITED_URI, BODY, invalidatedSession), new ResponseRecorder().proxy(),
                        (req, res) -> {
                            throw expected;
                        }));

        assertSame("original downstream exception must propagate", expected, actual);
        assertEquals("audit failure must be attached as suppressed", 1, actual.getSuppressed().length);
        assertSame(sessionError, actual.getSuppressed()[0]);
        assertTrue(stored.isEmpty());
    }

    @Test
    public void submitTaskFailureInFinallyDoesNotMaskDownstreamException() throws Exception {
        RejectedExecutionException submitError = new RejectedExecutionException("executor saturated");
        List<AuditLogRecord> stored = new ArrayList<>();
        AuditFilter filter = filter(false, stored, submitError);
        IOException expected = new IOException("downstream io failure");

        Throwable actual = catchThrowable(() ->
                filter.doFilter(request("PUT", AUDITED_URI, BODY, null), new ResponseRecorder().proxy(),
                        (req, res) -> {
                            throw expected;
                        }));

        assertSame("original downstream exception must propagate", expected, actual);
        assertEquals("submitTask failure must be attached as suppressed", 1, actual.getSuppressed().length);
        assertSame(submitError, actual.getSuppressed()[0]);
        assertTrue(stored.isEmpty());
    }

    @Test
    public void submitTaskFailureOnSuccessfulRequestIsLoggedWithoutBreakingResponse() throws Exception {
        RejectedExecutionException submitError = new RejectedExecutionException("executor saturated");
        List<AuditLogRecord> stored = new ArrayList<>();
        AuditFilter filter = filter(false, stored, submitError);
        AtomicInteger chainCalls = new AtomicInteger();
        ResponseRecorder response = new ResponseRecorder();

        filter.doFilter(request("PUT", AUDITED_URI, BODY, null), response.proxy(), (req, res) -> {
            chainCalls.incrementAndGet();
            HttpServletResponse httpRes = (HttpServletResponse) res;
            httpRes.setStatus(200);
            httpRes.getOutputStream().write("{\"status\":\"OK\"}".getBytes(StandardCharsets.UTF_8));
        });

        assertEquals(1, chainCalls.get());
        assertEquals("{\"status\":\"OK\"}", response.bodyAsString());
        assertTrue(stored.isEmpty());
    }

    @Test
    public void normalAuditedNonGetSubmitsAuditRecordWithExpectedErrorCodes() throws Exception {
        // 200 OK -> errorCode 0
        List<AuditLogRecord> storedOk = new ArrayList<>();
        AuditFilter filterOk = filter(false, storedOk, null);
        AtomicInteger okCalls = new AtomicInteger();
        ResponseRecorder okResponse = new ResponseRecorder();

        filterOk.doFilter(request("PUT", AUDITED_URI, BODY, null), okResponse.proxy(), (req, res) -> {
            okCalls.incrementAndGet();
            HttpServletResponse httpRes = (HttpServletResponse) res;
            httpRes.setStatus(200);
            httpRes.getOutputStream().write("{\"status\":\"OK\"}".getBytes(StandardCharsets.UTF_8));
        });

        assertEquals(1, okCalls.get());
        assertEquals(1, storedOk.size());
        assertEquals("plugin.audit.action.update.user", storedOk.get(0).getAction());
        assertEquals(Integer.valueOf(0), storedOk.get(0).getErrorCode());
        assertFalse(storedOk.get(0).toLogString(), storedOk.get(0).toLogString().contains("s3cret"));

        // 200 with {"status":"ERROR"} -> errorCode 1
        List<AuditLogRecord> storedAppError = new ArrayList<>();
        AuditFilter filterAppError = filter(false, storedAppError, null);
        filterAppError.doFilter(request("PUT", AUDITED_URI, BODY, null), new ResponseRecorder().proxy(), (req, res) -> {
            HttpServletResponse httpRes = (HttpServletResponse) res;
            httpRes.setStatus(200);
            httpRes.getOutputStream().write("{\"status\":\"ERROR\"}".getBytes(StandardCharsets.UTF_8));
        });
        assertEquals(1, storedAppError.size());
        assertEquals(Integer.valueOf(1), storedAppError.get(0).getErrorCode());

        // 400 sendError without throw -> errorCode 2
        List<AuditLogRecord> storedHttpError = new ArrayList<>();
        AuditFilter filterHttpError = filter(false, storedHttpError, null);
        filterHttpError.doFilter(request("PUT", AUDITED_URI, BODY, null), new ResponseRecorder().proxy(), (req, res) ->
                ((HttpServletResponse) res).sendError(400));
        assertEquals(1, storedHttpError.size());
        assertEquals(Integer.valueOf(2), storedHttpError.get(0).getErrorCode());
    }

    @Test
    public void requestBodyReadFailurePropagatesWithoutCallingChain() throws Exception {
        List<AuditLogRecord> stored = new ArrayList<>();
        AuditFilter filter = filter(false, stored, null);
        AtomicInteger chainCalls = new AtomicInteger();
        IOException readFailure = new IOException("client disconnected");

        HttpServletRequest failingBodyRequest = (HttpServletRequest) Proxy.newProxyInstance(
                AuditFilterTest.class.getClassLoader(), new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getMethod":
                            return "PUT";
                        case "getRequestURI":
                            return AUDITED_URI;
                        case "getContextPath":
                            return "";
                        case "getInputStream":
                            throw readFailure;
                        default:
                            return null;
                    }
                });

        Throwable actual = catchThrowable(() ->
                filter.doFilter(failingBodyRequest, new ResponseRecorder().proxy(), (req, res) -> chainCalls.incrementAndGet()));

        assertSame(readFailure, actual);
        assertEquals(0, chainCalls.get());
        assertTrue(stored.isEmpty());
    }

    // ---- helpers ----------------------------------------------------------------------------------------------------

    private static AuditFilter filter(boolean disabled, List<AuditLogRecord> stored, RuntimeException submitFailure) {
        PluginStatusCache plugins = new PluginStatusCache((PluginMapper) Proxy.newProxyInstance(
                PluginMapper.class.getClassLoader(), new Class<?>[]{PluginMapper.class},
                (p, m, a) -> Collections.emptyList())) {
            @Override
            public boolean isPluginDisabled(String pluginIdentifier) {
                return disabled && AuditPluginConfigurationImpl.PLUGIN_ID.equals(pluginIdentifier);
            }
        };
        AuditDAO auditDAO = new AuditDAO(null) {
            @Override
            public void insertAuditLogRecord(AuditLogRecord logRecord) {
                stored.add(logRecord);
            }
        };
        BackgroundTaskRunnerService runner = new BackgroundTaskRunnerService() {
            @Override
            public void submitTask(Runnable task) {
                if (submitFailure != null) {
                    throw submitFailure;
                }
                task.run();
            }
        };
        return new AuditFilter(auditDAO, runner, plugins, "", "", false);
    }

    private static HttpServletRequest request(String httpMethod, String uri, byte[] body, HttpSession session) {
        ByteArrayInputStream in = new ByteArrayInputStream(body);
        ServletInputStream input = new ServletInputStream() {
            @Override
            public int read() {
                return in.read();
            }
        };
        return (HttpServletRequest) Proxy.newProxyInstance(
                AuditFilterTest.class.getClassLoader(), new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getMethod":
                            return httpMethod;
                        case "getRequestURI":
                            return uri;
                        case "getContextPath":
                            return "";
                        case "getInputStream":
                            return input;
                        case "getRemoteAddr":
                            return "192.0.2.10";
                        case "getLocalAddr":
                            return "192.0.2.1";
                        case "getHeaders":
                            return Collections.emptyEnumeration();
                        case "getSession":
                            return session;
                        default:
                            return null;
                    }
                });
    }

    private static final class ResponseRecorder {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        int status;
        boolean committed;
        int sendErrorCalls;
        int resetCalls;
        int resetBufferCalls;

        HttpServletResponse proxy() {
            ServletOutputStream stream = new ServletOutputStream() {
                @Override
                public void write(int b) {
                    out.write(b);
                }
            };
            return (HttpServletResponse) Proxy.newProxyInstance(
                    AuditFilterTest.class.getClassLoader(), new Class<?>[]{HttpServletResponse.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getOutputStream":
                                return stream;
                            case "setStatus":
                                status = (Integer) args[0];
                                return null;
                            case "getStatus":
                                return status;
                            case "sendError":
                                sendErrorCalls++;
                                status = (Integer) args[0];
                                return null;
                            case "isCommitted":
                                return committed;
                            case "reset":
                                resetCalls++;
                                return null;
                            case "resetBuffer":
                                resetBufferCalls++;
                                return null;
                            default:
                                return null;
                        }
                    });
        }

        String bodyAsString() {
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private interface ThrowingAction {
        void run() throws Exception;
    }

    private static Throwable catchThrowable(ThrowingAction action) {
        try {
            action.run();
        } catch (Throwable t) {
            return t;
        }
        fail("Expected an exception to propagate, but doFilter returned normally");
        return null;
    }

    private static void rethrow(Throwable t) throws IOException, ServletException {
        if (t instanceof IOException) {
            throw (IOException) t;
        }
        if (t instanceof ServletException) {
            throw (ServletException) t;
        }
        if (t instanceof RuntimeException) {
            throw (RuntimeException) t;
        }
        if (t instanceof Error) {
            throw (Error) t;
        }
        throw new AssertionError(t);
    }
}
