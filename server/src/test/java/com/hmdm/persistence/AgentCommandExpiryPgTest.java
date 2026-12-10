/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.mapper.AgentCommandMapper;
import com.hmdm.testsupport.PgDatabase;
import org.junit.ClassRule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class AgentCommandExpiryPgTest {
    @ClassRule public static final PgDatabase database = new PgDatabase("agent_command_expiry_");
    private static final long MINUTE = 60_000L;
    private static final long NOW = 8 * 60 * MINUTE;

    @Test
    public void aSlowInstallLeavesTheNextApkPendingWithoutExtendingOtherCommands() throws Exception {
        int customer = database.customer();
        int configuration = database.configuration(customer, "Install window");
        database.sql("INSERT INTO devices (number, customerId, configurationId) VALUES ('test-device', "
                + customer + ", " + configuration + ")");
        AgentCommandMapper mapper = database.get(AgentCommandMapper.class);
        int nextApk = queue(mapper, "app.install", 70, null);
        int oldApk = queue(mapper, "app.install", 361, null);
        int reboot = queue(mapper, "device.reboot", 70, null);
        int justDelivered = queue(mapper, "app.install", 365, NOW - 30 * MINUTE);
        int oldDelivered = queue(mapper, "app.install", 365, NOW - 361 * MINUTE);

        mapper.expireStale("test-device", NOW - 60 * MINUTE, NOW - 360 * MINUTE, NOW);

        assertEquals("pending", mapper.findByDeviceAndId("test-device", nextApk).getStatus());
        assertEquals("expired", mapper.findByDeviceAndId("test-device", oldApk).getStatus());
        assertEquals("expired", mapper.findByDeviceAndId("test-device", reboot).getStatus());
        assertEquals("delivered", mapper.findByDeviceAndId("test-device", justDelivered).getStatus());
        assertEquals("expired", mapper.findByDeviceAndId("test-device", oldDelivered).getStatus());
    }

    private int queue(AgentCommandMapper mapper, String type, int ageMinutes, Long deliveredAt) {
        AgentCommand command = new AgentCommand();
        command.setDeviceNumber("test-device");
        command.setType(type);
        command.setCreatedAt(NOW - ageMinutes * MINUTE);
        command.setDeliveredAt(deliveredAt);
        command.setStatus(deliveredAt == null ? "pending" : "delivered");
        mapper.insert(command);
        return command.getId();
    }
}
