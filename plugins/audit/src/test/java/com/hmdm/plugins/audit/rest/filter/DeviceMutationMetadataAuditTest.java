/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.plugins.audit.rest.filter;

import com.hmdm.persistence.domain.User;
import com.hmdm.plugin.persistence.mapper.PluginMapper;
import com.hmdm.plugin.service.PluginStatusCache;
import com.hmdm.plugins.audit.persistence.AuditDAO;
import com.hmdm.plugins.audit.persistence.domain.AuditLogRecord;
import com.hmdm.security.ConsoleSession;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.jwt.JWTFilter;
import com.hmdm.util.BackgroundTaskRunnerService;
import org.junit.After;
import org.junit.Test;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies metadata-only audit coverage for device and bulk/sync mutation routes: ordered action selection without
 * shadowing, actor identity capture across session/API/impersonation modes, strict metadata-only body policy (request
 * stream never wrapped or stored), response error codes, and StoredPayloads scrub compatibility.
 */
public class DeviceMutationMetadataAuditTest {

    private static final Map<ResourceAuditInfo, String> SAMPLE_URIS = new LinkedHashMap<>();

    static {
        SAMPLE_URIS.put(ResourceAuditInfo.GROUP_DEVICES, "/rest/private/devices/groupBulk");
        SAMPLE_URIS.put(ResourceAuditInfo.NOTIFY_DEVICE_APP_SETTINGS, "/rest/private/devices/42/applicationSettings/notify");
        SAMPLE_URIS.put(ResourceAuditInfo.UPDATE_DEVICE_APP_SETTINGS, "/rest/private/devices/42/applicationSettings");
        SAMPLE_URIS.put(ResourceAuditInfo.UPDATE_DEVICE_DESCRIPTION, "/rest/private/devices/42/description");
        SAMPLE_URIS.put(ResourceAuditInfo.SYNC_DEVICE, "/rest/private/agent/v1/devices/h0001/sync");
        SAMPLE_URIS.put(ResourceAuditInfo.BULK_SYNC_DEVICES, "/rest/private/agent/v1/bulk/sync");
    }

    @After
    public void releaseContext() {
        SecurityContext.release();
    }

    @Test
    public void orderedActionSelectionCoversDeviceAndBulkSyncMutationsWithoutShadowing() {
        // Every new rule resolves cleanly with and without trailing slash and uses metadata-only capture.
        for (Map.Entry<ResourceAuditInfo, String> entry : SAMPLE_URIS.entrySet()) {
            ResourceAuditInfo rule = entry.getKey();
            String uri = entry.getValue();
            assertEquals(Optional.of(rule), ResourceAuditInfo.findAuditInfo("POST", uri));
            assertEquals(Optional.of(rule), ResourceAuditInfo.findAuditInfo("POST", uri + "/"));
            assertTrue(rule.name() + " must be metadata-only", rule.isMetadataOnly());
            assertTrue(rule.name() + " must store metadata", rule.storesMetadata());
            assertFalse(rule.name() + " must not store request body", rule.storesBody());
        }

        // Existing sibling device & agent routes remain unshadowed.
        assertEquals(Optional.of(ResourceAuditInfo.UPDATE_DEVICE),
                ResourceAuditInfo.findAuditInfo("PUT", "/rest/private/devices"));
        assertEquals(Optional.of(ResourceAuditInfo.REMOVE_DEVICE),
                ResourceAuditInfo.findAuditInfo("DELETE", "/rest/private/devices/42"));
        assertEquals(Optional.of(ResourceAuditInfo.REMOVE_DEVICES),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/deleteBulk"));
        assertEquals(Optional.of(ResourceAuditInfo.SYNC_DEVICE_APPS),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/syncApps"));
        assertEquals(Optional.of(ResourceAuditInfo.RETRY_DEVICE_CONFIG),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/retryConfig"));
        assertEquals(Optional.of(ResourceAuditInfo.DEVICE_COMMAND),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/commands"));
        assertEquals(Optional.of(ResourceAuditInfo.CANCEL_DEVICE_COMMAND),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/commands/9/cancel"));
        assertEquals(Optional.of(ResourceAuditInfo.BULK_DEVICE_COMMAND),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/bulk/commands"));

        // Signed and Unicode-digit Integer spellings accepted by Jersey @PathParam("id") Integer must also match.
        String[] numericIdSpellings = {"+42", "%2B42", "%2b42", "-42", "%2D42", "%EF%BC%94%EF%BC%92", "+%EF%BC%94%EF%BC%92"};
        for (String id : numericIdSpellings) {
            assertEquals(id, Optional.of(ResourceAuditInfo.NOTIFY_DEVICE_APP_SETTINGS),
                    ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/" + id + "/applicationSettings/notify"));
            assertEquals(id, Optional.of(ResourceAuditInfo.UPDATE_DEVICE_APP_SETTINGS),
                    ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/" + id + "/applicationSettings"));
            assertEquals(id, Optional.of(ResourceAuditInfo.UPDATE_DEVICE_DESCRIPTION),
                    ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/" + id + "/description"));
        }

        // Non-mutating reads, malformed paths, and device-facing agent endpoints stay unaudited.
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/search").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/autocomplete").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("GET", "/rest/private/devices/42/applicationSettings").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("GET", "/rest/private/agent/v1/devices/h0001/sync").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/abc/applicationSettings").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/abc/applicationSettings/notify").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/abc/description").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/+/applicationSettings").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/-/description").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/++42/description").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/42/applicationSettings/other").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/a/b/sync").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/bulk/sync/extra").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/agent/v1/enroll").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/agent/v1/checkin").isPresent());
    }

    @Test
    public void auditFilterCapturesActorIdentityAcrossSessionApiAndImpersonationModes() throws Exception {
        for (Map.Entry<ResourceAuditInfo, String> entry : SAMPLE_URIS.entrySet()) {
            ResourceAuditInfo rule = entry.getKey();
            String uri = entry.getValue();

            // 1. Console session user
            List<AuditLogRecord> sessionRecords = new ArrayList<>();
            AuditFilter filter = auditFilter(sessionRecords);
            User consoleUser = user(12, "alice", 3);
            HttpServletRequest sessionReq = request("POST", uri, "{}".getBytes(StandardCharsets.UTF_8),
                    consoleUser, null, null, "MDMesh-Console/1.0");
            filter.doFilter(sessionReq, okResponse(), okChain());

            assertEquals(1, sessionRecords.size());
            AuditLogRecord sessionRec = sessionRecords.get(0);
            assertEquals(rule.getAuditLogAction(), sessionRec.getAction());
            assertEquals(3, sessionRec.getCustomerId());
            assertEquals(Integer.valueOf(12), sessionRec.getUserId());
            assertEquals("alice", sessionRec.getLogin());
            assertEquals("192.0.2.10", sessionRec.getIpAddress());
            assertNull(sessionRec.getImpersonatedBy());
            assertEquals(Integer.valueOf(0), sessionRec.getErrorCode());
            assertEquals("Method: POST\nURI: " + uri + "\nUser-Agent: MDMesh-Console/1.0", sessionRec.getPayload());

            // 2. API bearer-token user (SecurityContext)
            List<AuditLogRecord> apiRecords = new ArrayList<>();
            User apiUser = user(41, "api-bot", 7);
            SecurityContext.init(apiUser);
            try {
                HttpServletRequest apiReq = request("POST", uri, "{}".getBytes(StandardCharsets.UTF_8),
                        null, null, null, "curl/8.5");
                auditFilter(apiRecords).doFilter(apiReq, okResponse(), okChain());
            } finally {
                SecurityContext.release();
            }
            assertEquals(1, apiRecords.size());
            assertEquals(7, apiRecords.get(0).getCustomerId());
            assertEquals(Integer.valueOf(41), apiRecords.get(0).getUserId());
            assertEquals("api-bot", apiRecords.get(0).getLogin());

            // 3. Impersonated session user (impersonatedBy captured)
            List<AuditLogRecord> impRecords = new ArrayList<>();
            User targetUser = user(19, "tenant-op", 5);
            HttpServletRequest impReq = request("POST", uri, "{}".getBytes(StandardCharsets.UTF_8),
                    targetUser, null, 99, "MDMesh-Console/1.0");
            auditFilter(impRecords).doFilter(impReq, okResponse(), okChain());
            assertEquals(1, impRecords.size());
            assertEquals("tenant-op", impRecords.get(0).getLogin());
            assertEquals(Integer.valueOf(99), impRecords.get(0).getImpersonatedBy());
        }
    }

    @Test
    public void auditFilterNeverWrapsOrLeaksRequestBodiesOnMetadataOnlyRoutes() throws Exception {
        String[] payloads = {
                "[{\"applicationId\":7,\"name\":\"api_key\",\"value\":\"app-secret-value-1\"}]",
                "{\"ids\":[4,7],\"action\":\"set\",\"groups\":[{\"id\":1}],\"password\":\"regroup-secret-2\"}",
                "{\"deviceIds\":[4,7],\"mode\":\"interactive\",\"passwordResetToken\":\"reset-secret-3\"}",
                "Lobby tablet with door-pin=99887766554433",
                "--multipart-boundary\r\nContent-Disposition: form-data; name=\"upload\"\r\nmultipart-blob-secret-4"
        };
        String[] secrets = {
                "app-secret-value-1", "regroup-secret-2", "reset-secret-3", "99887766554433", "multipart-blob-secret-4"
        };

        for (Map.Entry<ResourceAuditInfo, String> entry : SAMPLE_URIS.entrySet()) {
            ResourceAuditInfo rule = entry.getKey();
            String uri = entry.getValue();
            for (String body : payloads) {
                byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
                List<AuditLogRecord> records = new ArrayList<>();
                HttpServletRequest originalReq = request("POST", uri, bodyBytes,
                        user(5, "alice", 3), null, null, "TestAgent/1.0");
                AtomicBoolean sawSameRequest = new AtomicBoolean();
                FilterChain chain = (req, res) -> {
                    // Metadata-only rules must never wrap the request in ServletRequestAuditWrapper.
                    assertSame(originalReq, req);
                    sawSameRequest.set(true);
                    assertArrayEquals(bodyBytes, readAll(req.getInputStream()));
                    ((HttpServletResponse) res).setStatus(200);
                    res.getOutputStream().write("{\"status\":\"OK\"}".getBytes(StandardCharsets.UTF_8));
                };

                auditFilter(records).doFilter(originalReq, okResponse(), chain);

                assertTrue(sawSameRequest.get());
                assertEquals(1, records.size());
                AuditLogRecord record = records.get(0);
                assertEquals(rule.getAuditLogAction(), record.getAction());
                assertEquals("Method: POST\nURI: " + uri + "\nUser-Agent: TestAgent/1.0", record.getPayload());
                assertFalse(record.getPayload(), record.getPayload().contains("\nBody:"));
                for (String secret : secrets) {
                    assertFalse(secret + " leaked in payload", record.getPayload().contains(secret));
                    assertFalse(secret + " leaked in log line", record.toLogString().contains(secret));
                }
            }
        }
    }

    @Test
    public void auditFilterNeverTouchesBodyQueryOrParametersBeforeOrAfterChain() throws Exception {
        byte[] secretBody = "{\"password\":\"never-touch-me\"}".getBytes(StandardCharsets.UTF_8);

        for (Map.Entry<ResourceAuditInfo, String> entry : SAMPLE_URIS.entrySet()) {
            ResourceAuditInfo rule = entry.getKey();
            String uri = entry.getValue();

            // 1. Normal return where downstream chain does not read the request body or parameters.
            List<String> normalForbiddenCalls = new ArrayList<>();
            List<AuditLogRecord> normalRecords = new ArrayList<>();
            HttpServletRequest normalReq = request("POST", uri, secretBody,
                    user(5, "alice", 3), null, null, "TestAgent/1.0", normalForbiddenCalls);
            auditFilter(normalRecords).doFilter(normalReq, okResponse(), okChain());

            assertEquals(rule.name() + " (normal) must not touch body/query/parameters",
                    Collections.emptyList(), normalForbiddenCalls);
            assertEquals(1, normalRecords.size());
            assertEquals(rule.getAuditLogAction(), normalRecords.get(0).getAction());
            assertEquals(Integer.valueOf(0), normalRecords.get(0).getErrorCode());
            assertEquals("Method: POST\nURI: " + uri + "\nUser-Agent: TestAgent/1.0",
                    normalRecords.get(0).getPayload());

            // 2. Downstream chain throws an exception without reading the request body or parameters.
            List<String> failureForbiddenCalls = new ArrayList<>();
            List<AuditLogRecord> failureRecords = new ArrayList<>();
            HttpServletRequest failureReq = request("POST", uri, secretBody,
                    user(5, "alice", 3), null, null, "TestAgent/1.0", failureForbiddenCalls);
            ServletException expected = new ServletException("downstream failure");
            try {
                auditFilter(failureRecords).doFilter(failureReq, okResponse(), (req, res) -> {
                    throw expected;
                });
                fail("expected downstream exception to propagate for " + rule.name());
            } catch (ServletException caught) {
                assertSame(expected, caught);
                assertEquals(0, caught.getSuppressed().length);
            }

            assertEquals(rule.name() + " (downstream failure) must not touch body/query/parameters",
                    Collections.emptyList(), failureForbiddenCalls);
            assertEquals(1, failureRecords.size());
            assertEquals(rule.getAuditLogAction(), failureRecords.get(0).getAction());
            assertEquals(Integer.valueOf(2), failureRecords.get(0).getErrorCode());
            assertEquals("Method: POST\nURI: " + uri + "\nUser-Agent: TestAgent/1.0",
                    failureRecords.get(0).getPayload());
        }
    }

    @Test
    public void refusedAndHttpErrorResponsesAreRecordedWithExpectedErrorCodes() throws Exception {
        for (Map.Entry<ResourceAuditInfo, String> entry : SAMPLE_URIS.entrySet()) {
            ResourceAuditInfo rule = entry.getKey();
            String uri = entry.getValue();

            // Application-level ERROR (HTTP 200 with {"status":"ERROR"}) -> errorCode 1
            List<AuditLogRecord> appErrors = new ArrayList<>();
            auditFilter(appErrors).doFilter(
                    request("POST", uri, "{}".getBytes(StandardCharsets.UTF_8), user(5, "alice", 3), null, null, "UA"),
                    okResponse(),
                    (req, res) -> {
                        ((HttpServletResponse) res).setStatus(200);
                        res.getOutputStream().write("{\"status\":\"ERROR\",\"message\":\"error.permission.denied\"}"
                                .getBytes(StandardCharsets.UTF_8));
                    });
            assertEquals(1, appErrors.size());
            assertEquals(rule.getAuditLogAction(), appErrors.get(0).getAction());
            assertEquals(Integer.valueOf(1), appErrors.get(0).getErrorCode());

            // HTTP-level error (e.g., 400 Bad Request on invalid sync mode) -> errorCode 2
            List<AuditLogRecord> httpErrors = new ArrayList<>();
            auditFilter(httpErrors).doFilter(
                    request("POST", uri, "{}".getBytes(StandardCharsets.UTF_8), user(5, "alice", 3), null, null, "UA"),
                    okResponse(),
                    (req, res) -> {
                        ((HttpServletResponse) res).setStatus(400);
                        res.getOutputStream().write("{\"status\":\"ERROR\",\"message\":\"error.agent.sync.invalidMode\"}"
                                .getBytes(StandardCharsets.UTF_8));
                    });
            assertEquals(1, httpErrors.size());
            assertEquals(rule.getAuditLogAction(), httpErrors.get(0).getAction());
            assertEquals(Integer.valueOf(2), httpErrors.get(0).getErrorCode());
        }
    }

    @Test
    public void storedPayloadsScrubPreservesMetadataOnlyRecordsAndDropsAnyBody() {
        for (Map.Entry<ResourceAuditInfo, String> entry : SAMPLE_URIS.entrySet()) {
            String action = entry.getKey().getAuditLogAction();
            String uri = entry.getValue();

            String metadataOnly = "Method: POST\nURI: " + uri + "\nUser-Agent: Mozilla/5.0";
            assertEquals(metadataOnly, StoredPayloads.scrub(action, metadataOnly));

            String withBody = "Method: POST\nURI: " + uri
                    + "\nBody: {\"value\":\"leaked-app-secret\"}\nUser-Agent: Mozilla/5.0";
            String scrubbed = StoredPayloads.scrub(action, withBody);
            assertEquals("Method: POST\nURI: " + uri
                    + "\nBody: (not valid JSON, not stored)\nUser-Agent: Mozilla/5.0", scrubbed);
            assertFalse(scrubbed.contains("leaked-app-secret"));
        }
    }

    // ---- helpers ----------------------------------------------------------------------------------------------------

    private static AuditFilter auditFilter(List<AuditLogRecord> stored) {
        PluginStatusCache plugins = new PluginStatusCache((PluginMapper) Proxy.newProxyInstance(
                PluginMapper.class.getClassLoader(), new Class<?>[]{PluginMapper.class},
                (p, m, a) -> Collections.emptyList())) {
            @Override
            public boolean isPluginDisabled(String pluginIdentifier) {
                return false;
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
                task.run();
            }
        };
        return new AuditFilter(auditDAO, runner, plugins, "", "", false);
    }

    private static FilterChain okChain() {
        return (req, res) -> {
            ((HttpServletResponse) res).setStatus(200);
            res.getOutputStream().write("{\"status\":\"OK\"}".getBytes(StandardCharsets.UTF_8));
        };
    }

    private static User user(int id, String login, int customerId) {
        User u = new User();
        u.setId(id);
        u.setLogin(login);
        u.setCustomerId(customerId);
        return u;
    }

    private static HttpServletRequest request(String httpMethod, String uri, byte[] body, User sessionUser,
                                              User tokenUser, Integer impersonatedBy, String userAgent) {
        return request(httpMethod, uri, body, sessionUser, tokenUser, impersonatedBy, userAgent, null);
    }

    private static HttpServletRequest request(String httpMethod, String uri, byte[] body, User sessionUser,
                                              User tokenUser, Integer impersonatedBy, String userAgent,
                                              List<String> forbiddenCalls) {
        ByteArrayInputStream in = new ByteArrayInputStream(body);
        ServletInputStream input = new ServletInputStream() {
            @Override
            public int read() {
                return in.read();
            }
        };
        Map<String, Object> attributes = new HashMap<>();
        if (tokenUser != null) {
            attributes.put(JWTFilter.REQUEST_USER, tokenUser);
        }
        HttpSession session = sessionUser == null ? null : (HttpSession) Proxy.newProxyInstance(
                DeviceMutationMetadataAuditTest.class.getClassLoader(), new Class<?>[]{HttpSession.class},
                (p, m, a) -> {
                    if (!"getAttribute".equals(m.getName())) {
                        return null;
                    }
                    if ("credentials".equals(a[0])) {
                        return sessionUser;
                    }
                    if ("impersonatedBy".equals(a[0])) {
                        return impersonatedBy;
                    }
                    if ("impersonatorToken".equals(a[0]) && impersonatedBy != null) {
                        return "token";
                    }
                    return null;
                });
        if (session != null && impersonatedBy != null) {
            attributes.put(ConsoleSession.MARKERS, ConsoleSession.markers(session));
        }
        return (HttpServletRequest) Proxy.newProxyInstance(
                DeviceMutationMetadataAuditTest.class.getClassLoader(), new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getMethod":
                            return httpMethod;
                        case "getRequestURI":
                            return uri;
                        case "getContextPath":
                            return "";
                        case "getInputStream":
                            if (forbiddenCalls != null) {
                                forbiddenCalls.add("getInputStream");
                            }
                            return input;
                        case "getReader":
                            if (forbiddenCalls != null) {
                                forbiddenCalls.add("getReader");
                            }
                            return new BufferedReader(new StringReader(new String(body, StandardCharsets.UTF_8)));
                        case "getQueryString":
                            if (forbiddenCalls != null) {
                                forbiddenCalls.add("getQueryString");
                            }
                            return "secret=query-value";
                        case "getParameter":
                            if (forbiddenCalls != null) {
                                forbiddenCalls.add("getParameter");
                            }
                            return null;
                        case "getParameterMap":
                            if (forbiddenCalls != null) {
                                forbiddenCalls.add("getParameterMap");
                            }
                            return Collections.emptyMap();
                        case "getParameterNames":
                            if (forbiddenCalls != null) {
                                forbiddenCalls.add("getParameterNames");
                            }
                            return Collections.emptyEnumeration();
                        case "getParameterValues":
                            if (forbiddenCalls != null) {
                                forbiddenCalls.add("getParameterValues");
                            }
                            return null;
                        case "getRemoteAddr":
                            return "192.0.2.10";
                        case "getLocalAddr":
                            return "192.0.2.1";
                        case "getHeader":
                            return "User-Agent".equals(args[0]) ? userAgent : null;
                        case "getHeaders":
                            return Collections.emptyEnumeration();
                        case "getSession":
                            return session;
                        case "getAttribute":
                            return attributes.get(args[0]);
                        case "setAttribute":
                            attributes.put((String) args[0], args[1]);
                            return null;
                        default:
                            return null;
                    }
                });
    }

    private static HttpServletResponse okResponse() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ServletOutputStream output = new ServletOutputStream() {
            @Override
            public void write(int b) {
                out.write(b);
            }
        };
        int[] status = {200};
        return (HttpServletResponse) Proxy.newProxyInstance(
                DeviceMutationMetadataAuditTest.class.getClassLoader(), new Class<?>[]{HttpServletResponse.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getOutputStream":
                            return output;
                        case "setStatus":
                            status[0] = (Integer) args[0];
                            return null;
                        case "getStatus":
                            return status[0];
                        default:
                            return null;
                    }
                });
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            out.write(b);
        }
        return out.toByteArray();
    }
}
