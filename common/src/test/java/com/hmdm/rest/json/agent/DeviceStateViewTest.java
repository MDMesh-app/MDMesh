/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.persistence.domain.DeviceState;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DeviceStateViewTest {

    private static DeviceState fullState() {
        DeviceState s = new DeviceState();
        s.setDeviceNumber("WH-1");
        s.setBattery(82);
        s.setCharging(true);
        s.setLocked(false);
        s.setKioskActive(true);
        s.setAndroidRelease("14");
        s.setLastBootAt(1000L);
        s.setUpdatedAt(2000L);
        s.setAgentVersion("0.7.0");
        s.setPowerMode("alwaysOn");
        s.setTelemetry("{\"cpu\":10}");
        s.setTelemetryAt(1900L);
        s.setReportedImeis(new String[]{"123456789012345"});
        s.setAppliedConfigRevision("rev-abc");
        s.setAppliedConfigAt(1800L);
        s.setKioskGeneration(3L);
        s.setKioskReturnGeneration(2L);
        s.setConfigAgentVersion("0.7.0");
        s.setAppsRevision("apps-1");
        s.setQuietFrom(3000L);
        s.setQuietUntil(9000L);
        return s;
    }

    @Test
    public void fromReturnsNullWhenStateIsNull() {
        assertNull(DeviceStateView.from(null, true));
        assertNull(DeviceStateView.from(null, false));
    }

    @Test
    public void serializesExplicitFlatFieldsWithWsConnectedTrueAndFalse() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        DeviceStateView online = DeviceStateView.from(fullState(), true);
        JsonNode onlineNode = mapper.readTree(mapper.writeValueAsString(online));
        assertTrue(onlineNode.get("wsConnected").asBoolean());
        assertEquals("WH-1", onlineNode.get("deviceNumber").asText());
        assertEquals(82, onlineNode.get("battery").asInt());
        assertTrue(onlineNode.get("charging").asBoolean());
        assertFalse(onlineNode.get("locked").asBoolean());
        assertTrue(onlineNode.get("kioskActive").asBoolean());
        assertEquals("14", onlineNode.get("androidRelease").asText());
        assertEquals(1000L, onlineNode.get("lastBootAt").asLong());
        assertEquals(2000L, onlineNode.get("updatedAt").asLong());
        assertEquals("0.7.0", onlineNode.get("agentVersion").asText());
        assertEquals("alwaysOn", onlineNode.get("powerMode").asText());
        assertEquals("{\"cpu\":10}", onlineNode.get("telemetry").asText());
        assertEquals(1900L, onlineNode.get("telemetryAt").asLong());
        assertEquals("123456789012345", onlineNode.get("reportedImeis").get(0).asText());
        assertEquals("rev-abc", onlineNode.get("appliedConfigRevision").asText());
        assertEquals(1800L, onlineNode.get("appliedConfigAt").asLong());
        assertEquals(3L, onlineNode.get("kioskGeneration").asLong());
        assertEquals(2L, onlineNode.get("kioskReturnGeneration").asLong());
        assertEquals("0.7.0", onlineNode.get("configAgentVersion").asText());
        assertEquals("apps-1", onlineNode.get("appsRevision").asText());
        assertEquals(3000L, onlineNode.get("quietFrom").asLong());
        assertEquals(9000L, onlineNode.get("quietUntil").asLong());

        // Sparse state: null fields omitted, wsConnected always explicitly present (even when false).
        DeviceState sparse = new DeviceState();
        sparse.setPowerMode("adaptive");
        sparse.setUpdatedAt(5000L);
        DeviceStateView offline = DeviceStateView.from(sparse, false);
        JsonNode offlineNode = mapper.readTree(mapper.writeValueAsString(offline));
        List<String> keys = new ArrayList<>();
        offlineNode.fieldNames().forEachRemaining(keys::add);
        Collections.sort(keys);
        assertEquals(Arrays.asList("powerMode", "updatedAt", "wsConnected"), keys);
        assertFalse(offlineNode.get("wsConnected").asBoolean());
    }
}
