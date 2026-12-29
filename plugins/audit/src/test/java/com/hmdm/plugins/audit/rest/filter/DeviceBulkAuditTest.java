/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.plugins.audit.rest.filter;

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
 * Deleting devices from the console, one device or many, gets an audit log record: who deleted which devices, and when.
 */
public class DeviceBulkAuditTest {

    private static final String DELETE = "/rest/private/devices/deleteBulk";

    @Test
    public void auditsDeletingDevices() {
        assertEquals(Optional.of(ResourceAuditInfo.REMOVE_DEVICES), ResourceAuditInfo.findAuditInfo("POST", DELETE));
        assertEquals(Optional.of(ResourceAuditInfo.REMOVE_DEVICES), ResourceAuditInfo.findAuditInfo("POST", DELETE + "/"));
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
