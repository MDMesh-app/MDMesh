/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.plugins.audit.rest.filter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.plugins.audit.persistence.domain.AuditLogRecord;
import org.json.JSONObject;
import org.junit.Test;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Device commands sent from the console get an audit log record, and the record never holds the command payload. */
public class DeviceCommandAuditTest {

    @Test
    public void auditsACommandForOneDevice() {
        assertEquals(Optional.of(ResourceAuditInfo.DEVICE_COMMAND),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/commands"));
        assertEquals(Optional.of(ResourceAuditInfo.DEVICE_COMMAND),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/commands/"));
    }

    @Test
    public void auditsACommandForManyDevices() {
        assertEquals(Optional.of(ResourceAuditInfo.BULK_DEVICE_COMMAND),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/bulk/commands"));
    }

    @Test
    public void auditsInstallingTheConfigurationAppsOnADevice() {
        assertEquals(Optional.of(ResourceAuditInfo.SYNC_DEVICE_APPS),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/syncApps"));
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/a/b/syncApps").isPresent());
    }

    @Test
    public void auditRecordForInstallingTheConfigurationAppsNamesTheDevice() throws IOException, ServletException {
        AuditLogRecord record = audit("/rest/private/agent/v1/devices/h0001/syncApps", "{}");

        assertEquals("plugin.audit.action.device.sync.apps", record.getAction());
        assertTrue(record.getPayload(), record.getPayload().contains("URI: /rest/private/agent/v1/devices/h0001/syncApps"));
    }

    @Test
    public void auditsRetryApplyOnADevice() throws IOException, ServletException {
        assertEquals(Optional.of(ResourceAuditInfo.RETRY_DEVICE_CONFIG),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/retryConfig"));
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/a/b/retryConfig").isPresent());
        AuditLogRecord record = audit("/rest/private/agent/v1/devices/h0001/retryConfig", "{}");
        assertEquals("plugin.audit.action.device.retry.config", record.getAction());
    }

    @Test
    public void auditsCancellingAPendingCommandForOneDevice() throws IOException, ServletException {
        assertEquals(Optional.of(ResourceAuditInfo.CANCEL_DEVICE_COMMAND),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/commands/42/cancel"));
        assertEquals(Optional.of(ResourceAuditInfo.CANCEL_DEVICE_COMMAND),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/commands/42/cancel/"));
        assertFalse(ResourceAuditInfo.findAuditInfo("GET", "/rest/private/agent/v1/devices/h0001/commands/42/cancel").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/commands/abc/cancel").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/a/b/commands/42/cancel").isPresent());

        AuditLogRecord record = audit("/rest/private/agent/v1/devices/h0001/commands/42/cancel", "{}");
        assertEquals("plugin.audit.action.device.command.cancel", record.getAction());
        assertTrue(ResourceAuditInfo.CANCEL_DEVICE_COMMAND.storesBody());
        assertTrue(record.getPayload(),
                record.getPayload().contains("URI: /rest/private/agent/v1/devices/h0001/commands/42/cancel"));
    }

    @Test
    public void doesNotAuditOtherRoutes() {
        // Reading the command history is not an action.
        assertFalse(ResourceAuditInfo.findAuditInfo("GET", "/rest/private/agent/v1/devices/h0001/commands").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/commands").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/a/b/commands").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/agent/v1/devices/h0001/commands/1").isPresent());
    }

    @Test
    public void masksThePayloadOfACommandForOneDevice() {
        String body = "{\"type\":\"device.passcodereset\",\"payload\":\"{\\\"newPassword\\\":\\\"4711\\\"}\","
                + "\"requiresCapability\":\"device.passcodereset\"}";
        String stored = ResourceAuditor.stripCommandPayload(body.getBytes(StandardCharsets.UTF_8));
        assertFalse(stored, stored.contains("4711"));
        JSONObject json = new JSONObject(stored);
        assertEquals("device.passcodereset", json.getString("type"));
        assertEquals("device.passcodereset", json.getString("requiresCapability"));
        assertEquals("******", json.getString("payload"));
    }

    @Test
    public void masksThePayloadOfACommandForManyDevices() {
        String body = "{\"deviceIds\":[3,5],\"command\":{\"type\":\"kiosk.enter\","
                + "\"payload\":\"{\\\"password\\\":\\\"s3cret\\\"}\"}}";
        String stored = ResourceAuditor.stripCommandPayload(body.getBytes(StandardCharsets.UTF_8));
        assertFalse(stored, stored.contains("s3cret"));
        JSONObject json = new JSONObject(stored);
        assertEquals(2, json.getJSONArray("deviceIds").length());
        assertEquals("kiosk.enter", json.getJSONObject("command").getString("type"));
        assertEquals("******", json.getJSONObject("command").getString("payload"));
    }

    @Test
    public void keepsACommandWithoutPayload() {
        String body = "{\"type\":\"device.wipe\"}";
        JSONObject json = new JSONObject(ResourceAuditor.stripCommandPayload(body.getBytes(StandardCharsets.UTF_8)));
        assertEquals("device.wipe", json.getString("type"));
        assertFalse(json.has("payload"));
    }

    @Test
    public void doesNotStoreABodyThatIsNotAJsonObject() {
        for (String body : new String[]{"type=kiosk.enter&payload=s3cret", "[\"s3cret\"]", "\"s3cret\""}) {
            String stored = ResourceAuditor.stripCommandPayload(body.getBytes(StandardCharsets.UTF_8));
            assertFalse(stored, stored.contains("s3cret"));
            assertTrue(stored, stored.startsWith("("));
        }
    }

    @Test
    public void auditRecordForOneDeviceHoldsNoSecret() throws IOException, ServletException {
        // Longer than the 13-digit createTime in toLogString(), so the password can't turn up in it by chance.
        String body = "{\"type\":\"device.passcodereset\",\"payload\":\"{\\\"newPassword\\\":\\\"47114711471147\\\"}\"}";
        AuditLogRecord record = audit("/rest/private/agent/v1/devices/h0001/commands", body);

        assertEquals("plugin.audit.action.device.command", record.getAction());
        assertTrue(record.getPayload(), record.getPayload().contains("device.passcodereset"));
        assertFalse(record.getPayload(), record.getPayload().contains("47114711471147"));
        assertFalse(record.toLogString(), record.toLogString().contains("47114711471147"));
    }

    @Test
    public void auditRecordForManyDevicesHoldsNoSecret() throws IOException, ServletException {
        String body = "{\"deviceIds\":[3,5],\"command\":{\"type\":\"kiosk.enter\","
                + "\"payload\":\"{\\\"password\\\":\\\"s3cret\\\"}\"}}";
        AuditLogRecord record = audit("/rest/private/agent/v1/bulk/commands", body);

        assertEquals("plugin.audit.action.device.bulk.command", record.getAction());
        assertTrue(record.getPayload(), record.getPayload().contains("kiosk.enter"));
        assertFalse(record.getPayload(), record.getPayload().contains("s3cret"));
        assertFalse(record.toLogString(), record.toLogString().contains("s3cret"));
    }

    @Test
    public void auditRecordForADuplicateKeyHoldsTheTypeThatRuns() throws IOException, ServletException {
        // The resource keeps the last of duplicate keys, so the record must name that type too
        String body = "{\"type\":\"device.alert\",\"type\":\"device.lock\","
                + "\"payload\":\"{\\\"password\\\":\\\"s3cret\\\"}\"}";
        AuditLogRecord record = audit("/rest/private/agent/v1/devices/h0001/commands", body);

        JsonNode stored = storedBody(record);
        assertEquals("device.lock", stored.get("type").asText());
        assertEquals("******", stored.get("payload").asText());
        assertFalse(record.toLogString(), record.toLogString().contains("s3cret"));
    }

    @Test
    public void auditRecordForManyDevicesWithADuplicateKeyKeepsTheDevices() throws IOException, ServletException {
        String body = "{\"deviceIds\":[3,5],\"command\":{\"type\":\"kiosk.enter\",\"type\":\"kiosk.enter\","
                + "\"payload\":\"{\\\"password\\\":\\\"s3cret\\\"}\"}}";
        AuditLogRecord record = audit("/rest/private/agent/v1/bulk/commands", body);

        JsonNode stored = storedBody(record);
        assertEquals("[3,5]", stored.get("deviceIds").toString());
        assertEquals("kiosk.enter", stored.get("command").get("type").asText());
        assertFalse(record.toLogString(), record.toLogString().contains("s3cret"));
    }

    @Test
    public void auditRecordReadsTheBodyBytesWhateverCharsetIsDeclared() throws IOException, ServletException {
        // The resource reads JSON in the encoding its bytes are in, not the declared one
        String body = "{\"type\":\"device.lock\",\"payload\":\"{\\\"text\\\":\\\"gęślą s3cret\\\"}\"}";
        AuditLogRecord record = audit("/rest/private/agent/v1/devices/h0001/commands", body, "UTF-16");

        assertEquals("device.lock", storedBody(record).get("type").asText());
        assertFalse(record.toLogString(), record.toLogString().contains("s3cret"));
    }

    /**
     * Runs a POST through the audit rule that matches the URI, as AuditFilter does, with a resource that checks it
     * got the body unchanged (secret included) and answers OK.
     */
    private static AuditLogRecord audit(String uri, String body) throws IOException, ServletException {
        return audit(uri, body, null);
    }

    private static AuditLogRecord audit(String uri, String body, String characterEncoding)
            throws IOException, ServletException {
        return audit("POST", uri, body, characterEncoding);
    }

    static AuditLogRecord audit(String method, String uri, String body, String characterEncoding)
            throws IOException, ServletException {
        return audit(method, uri, body.getBytes(StandardCharsets.UTF_8), characterEncoding);
    }

    static AuditLogRecord audit(String method, String uri, byte[] sent, String characterEncoding)
            throws IOException, ServletException {
        ResourceAuditInfo info = ResourceAuditInfo.findAuditInfo(method, uri).get();
        FilterChain resource = (req, res) -> {
            assertArrayEquals(sent, readAll(req.getInputStream()));
            ((HttpServletResponse) res).setStatus(200);
            res.getOutputStream().write("{\"status\":\"OK\"}".getBytes(StandardCharsets.UTF_8));
        };
        ResourceAuditor auditor = info.getResourceAuditor(request(method, uri, sent, characterEncoding), response(), resource, "", "X-Real-IP");
        auditor.doProcess();
        AuditLogRecord record = auditor.getAuditLogRecord();
        assertEquals(Integer.valueOf(0), record.getErrorCode());
        return record;
    }

    /** The request body as the record stores it. */
    private static JsonNode storedBody(AuditLogRecord record) throws IOException {
        String payload = record.getPayload();
        int start = payload.indexOf("\nBody: ") + "\nBody: ".length();
        int end = payload.indexOf("\nUser-Agent: ");
        return new ObjectMapper().readTree(payload.substring(start, end));
    }

    static HttpServletRequest request(String httpMethod, String uri, byte[] body, String characterEncoding) {
        ByteArrayInputStream in = new ByteArrayInputStream(body);
        ServletInputStream servletInputStream = new ServletInputStream() {
            @Override
            public int read() {
                return in.read();
            }
        };
        return (HttpServletRequest) Proxy.newProxyInstance(
                DeviceCommandAuditTest.class.getClassLoader(), new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getMethod":
                            return httpMethod;
                        case "getRequestURI":
                            return uri;
                        case "getInputStream":
                            return servletInputStream;
                        case "getRemoteAddr":
                            return "192.0.2.10";
                        case "getLocalAddr":
                            return "192.0.2.1";
                        case "getCharacterEncoding":
                            return characterEncoding;
                        default:
                            // No session (no signed-in user), no headers
                            return null;
                    }
                });
    }

    static HttpServletResponse response() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ServletOutputStream servletOutputStream = new ServletOutputStream() {
            @Override
            public void write(int b) {
                out.write(b);
            }
        };
        return (HttpServletResponse) Proxy.newProxyInstance(
                DeviceCommandAuditTest.class.getClassLoader(), new Class<?>[]{HttpServletResponse.class},
                (proxy, method, args) -> "getOutputStream".equals(method.getName()) ? servletOutputStream : null);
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
