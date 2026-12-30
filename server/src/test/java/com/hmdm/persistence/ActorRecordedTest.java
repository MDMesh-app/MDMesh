/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.AgentEnrollmentToken;
import com.hmdm.persistence.mapper.AgentCommandMapper;
import com.hmdm.persistence.mapper.AgentEnrollmentTokenMapper;
import com.hmdm.persistence.mapper.RolloutMapper;
import com.hmdm.security.Actor;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Who created a command or an enrollment token is set where they are inserted, and nothing else can set it. */
public class ActorRecordedTest {

    private static final Actor FORGED = new Actor("server", 99, "mallory", "alice");
    private static final Actor SIGNED_IN = new Actor("user", 5, "user5", null);

    @Before
    public void signIn() {
        SecurityContext.init(Fakes.user(5, 7));
    }

    @After
    public void releaseContext() {
        SecurityContext.release();
    }

    @Test
    public void aQueueRequestBodyCannotSayWhoSentIt() throws Exception {
        AgentCommand body = new ObjectMapper().readValue("{\"type\":\"device.lock\",\"origin\":\"server\","
                + "\"createdBy\":1,\"createdByLogin\":\"x\",\"createdAs\":\"y\",\"rolloutId\":42,"
                + "\"pendingExpiresAt\":9999999999999,\"configManaged\":true}", AgentCommand.class);
        assertEquals("device.lock", body.getType());
        assertEquals(new Actor(null, null, null, null), body.actor());
        assertNull(body.getRolloutId());
        assertNull(body.getPendingExpiresAt());
        assertTrue(!body.isConfigManaged());
    }

    @Test
    public void agentCommandDaoRecordsWhoIsActingOverWhatTheCallerSet() {
        FakeMapper<AgentCommandMapper> mapper = new FakeMapper<>(AgentCommandMapper.class);
        AgentCommand cmd = forged(new AgentCommand());
        new AgentCommandDAO(mapper.mapper, null, null, null).insert(cmd);
        assertSame(cmd, mapper.callsTo("insert").get(0).args[0]);
        assertEquals(SIGNED_IN, cmd.actor());
    }

    @Test
    public void rolloutDaoRecordsWhoIsActingOverWhatTheCallerSet() {
        // AppReconciler queues installs here directly, without RolloutRequeuer: a check-in has no context
        SecurityContext.release();
        FakeMapper<RolloutMapper> mapper = new FakeMapper<>(RolloutMapper.class)
                .answer("lockDeviceCustomerShare", a -> 1)
                .answer("insertIfNotInFlight", a -> 1);
        AgentCommand cmd = forged(new AgentCommand());
        assertTrue(new RolloutDAO(mapper.mapper).insertIfNotInFlight(cmd));
        assertEquals(new Actor("server", null, null, null), cmd.actor());
    }

    @Test
    public void enrollmentTokenDaoRecordsWhoIsActingOverWhatTheCallerSet() {
        FakeMapper<AgentEnrollmentTokenMapper> mapper = new FakeMapper<>(AgentEnrollmentTokenMapper.class);
        AgentEnrollmentToken token = new AgentEnrollmentToken();
        token.setToken("abc");
        token.recordActor(FORGED);
        new AgentEnrollmentTokenDAO(mapper.mapper).insert(token);
        assertEquals(1, mapper.callsTo("insert").size());
        assertEquals(SIGNED_IN, token.actor());
    }

    @Test
    public void everyInsertWritesWhoCreatedTheRow() {
        String[] statements = {
                Fakes.sqlOf(AgentCommandMapper.class, "insert"),
                Fakes.sqlOf(RolloutMapper.class, "insertIfNotInFlight"),
                Fakes.sqlOf(AgentEnrollmentTokenMapper.class, "insert"),
        };
        for (String sql : statements) {
            for (String field : new String[]{"origin", "createdBy", "createdByLogin", "createdAs"}) {
                assertTrue(field + " in " + sql, sql.contains("#{" + field + "}"));
            }
        }
    }

    private static AgentCommand forged(AgentCommand c) {
        c.setDeviceNumber("dev-1");
        c.recordActor(FORGED);
        return c;
    }
}
