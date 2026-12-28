/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.plugins.audit.rest.filter;

import com.fasterxml.jackson.databind.JsonNode;
import com.hmdm.plugins.audit.persistence.domain.AuditLogRecord;
import org.junit.Test;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

/**
 * Deleting devices and changing their groups from the console (one device or many) each get an audit log record: who
 * deleted or regrouped which devices, and when.
 */
public class DeviceBulkAuditTest {

    private static final String DELETE = "/rest/private/devices/deleteBulk";

    private static final String GROUP = "/rest/private/devices/groupBulk";

    @Test
    public void auditsDeletingAndRegroupingDevices() {
        assertEquals(Optional.of(ResourceAuditInfo.REMOVE_DEVICES), ResourceAuditInfo.findAuditInfo("POST", DELETE));
        assertEquals(Optional.of(ResourceAuditInfo.REMOVE_DEVICES), ResourceAuditInfo.findAuditInfo("POST", DELETE + "/"));
        assertEquals(Optional.of(ResourceAuditInfo.GROUP_DEVICES), ResourceAuditInfo.findAuditInfo("POST", GROUP));
    }

    @Test
    public void doesNotAuditSearchingDevices() {
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/search").isPresent());
        assertFalse(ResourceAuditInfo.findAuditInfo("POST", "/rest/private/devices/autocomplete").isPresent());
    }

    @Test
    public void auditRecordForDeletingDevicesNamesTheDevices() throws IOException, ServletException {
        AuditLogRecord record = DeviceCommandAuditTest.audit("POST", DELETE, "{\"ids\":[4,7]}", null);

        assertEquals("plugin.audit.action.remove.device", record.getAction());
        assertEquals("[4,7]", AuditBodyMaskingTest.storedBody(record).get("ids").toString());
    }

    @Test
    public void auditRecordForRegroupingDevicesNamesTheDevicesAndTheGroups() throws IOException, ServletException {
        String body = "{\"ids\":[4,7],\"groups\":[{\"id\":2,\"name\":\"Warehouse\"}],\"action\":\"set\"}";
        AuditLogRecord record = DeviceCommandAuditTest.audit("POST", GROUP, body, null);

        assertEquals("plugin.audit.action.update.device", record.getAction());
        JsonNode stored = AuditBodyMaskingTest.storedBody(record);
        assertEquals("[4,7]", stored.get("ids").toString());
        assertEquals(2, stored.get("groups").get(0).get("id").asInt());
        assertEquals("set", stored.get("action").asText());
    }

    @Test
    public void aRefusedOrPartialDeleteIsRecordedAsFailed() throws IOException, ServletException {
        // Not every device reachable, or some not deleted: the resource answers 200 with ERROR.
        for (String answer : new String[]{
                "{\"status\":\"ERROR\",\"message\":\"error.permission.denied\"}",
                "{\"status\":\"ERROR\",\"message\":\"error.device.delete.partial\",\"data\":{\"deleted\":[4],\"notDeleted\":[7]}}"}) {
            ResourceAuditInfo info = ResourceAuditInfo.findAuditInfo("POST", DELETE).get();
            FilterChain refused = (req, res) -> {
                ((HttpServletResponse) res).setStatus(200);
                res.getOutputStream().write(answer.getBytes(StandardCharsets.UTF_8));
            };
            ResourceAuditor auditor = info.getResourceAuditor(DeviceCommandAuditTest.request("POST", DELETE,
                    "{\"ids\":[4,7]}".getBytes(StandardCharsets.UTF_8), null), DeviceCommandAuditTest.response(),
                    refused, "", "X-Real-IP");
            auditor.doProcess();
            AuditLogRecord record = auditor.getAuditLogRecord();

            assertEquals(answer, "plugin.audit.action.remove.device", record.getAction());
            assertEquals(answer, Integer.valueOf(1), record.getErrorCode());
        }
    }
}
