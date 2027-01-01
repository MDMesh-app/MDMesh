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
                Fakes.sqlOf(AgentCommandMapper.class, "insertConfigManagedInstallIfNotInFlight"),
                Fakes.sqlOf(AgentCommandMapper.class, "insertAndClaimConfigManagedInstallIfNotInFlight"),
                Fakes.sqlOf(RolloutMapper.class, "insertIfNotInFlight"),
                Fakes.sqlOf(RolloutMapper.class, "insertConfigManagedInstallIfNotInFlight"),
                Fakes.sqlOf(AgentEnrollmentTokenMapper.class, "insert"),
        };
        for (String sql : statements) {
            for (String field : new String[]{"origin", "createdBy", "createdByLogin", "createdAs"}) {
                assertTrue(field + " in " + sql, sql.contains("#{" + field + "}"));
            }
        }
    }

    @Test
    public void genericInsertsAlwaysPersistConfigManagedFalseAndAgentCommandHasNoSetter() {
        for (java.lang.reflect.Method m : AgentCommand.class.getDeclaredMethods()) {
            if ("setConfigManaged".equals(m.getName())) {
                throw new AssertionError("AgentCommand must not expose setConfigManaged");
            }
        }
        String genericCmdInsert = Fakes.sqlOf(AgentCommandMapper.class, "insert");
        assertTrue("generic insert must not bind #{configManaged}", !genericCmdInsert.contains("#{configManaged}"));
        assertTrue("generic insert must hardcode FALSE for configManaged",
                genericCmdInsert.replaceAll("\\s+", " ").contains("#{pendingExpiresAt}, FALSE)"));

        String genericRolloutInsert = Fakes.sqlOf(RolloutMapper.class, "insertIfNotInFlight");
        assertTrue("generic rollout insert must not bind #{configManaged}", !genericRolloutInsert.contains("#{configManaged}"));
        assertTrue("generic rollout insert must hardcode FALSE for configManaged",
                genericRolloutInsert.replaceAll("\\s+", " ").contains("#{pendingExpiresAt}, FALSE "));

        String managedRolloutInsert = Fakes.sqlOf(RolloutMapper.class, "insertConfigManagedInstallIfNotInFlight");
        assertTrue("config-managed rollout insert must hardcode TRUE",
                managedRolloutInsert.replaceAll("\\s+", " ").contains("NULL, #{pendingExpiresAt}, TRUE "));

        String managedCmdInsert = Fakes.sqlOf(AgentCommandMapper.class, "insertConfigManagedInstallIfNotInFlight");
        assertTrue("config-managed command insert must hardcode TRUE",
                managedCmdInsert.replaceAll("\\s+", " ").contains("NULL, #{pendingExpiresAt}, TRUE "));

        String managedCmdInsertClaim = Fakes.sqlOf(AgentCommandMapper.class, "insertAndClaimConfigManagedInstallIfNotInFlight");
        assertTrue("config-managed command insert-and-claim must hardcode TRUE",
                managedCmdInsertClaim.replaceAll("\\s+", " ").contains("NULL, #{pendingExpiresAt}, TRUE "));
    }

    @Test
    public void onlyAppReconcilerCallsConfigManagedInsertDaoMethods() throws Exception {
        java.nio.file.Path root = java.nio.file.Paths.get("..").toAbsolutePath().normalize();
        if (!java.nio.file.Files.isDirectory(root.resolve("server"))) {
            root = java.nio.file.Paths.get(".").toAbsolutePath().normalize();
        }
        java.util.List<String> callers = new java.util.ArrayList<>();
        for (String module : new String[]{"common/src/main/java", "server/src/main/java"}) {
            java.nio.file.Path dir = root.resolve(module);
            if (!java.nio.file.Files.isDirectory(dir)) continue;
            try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(dir)) {
                java.util.List<java.nio.file.Path> files = walk
                        .filter(f -> f.toString().endsWith(".java"))
                        .collect(java.util.stream.Collectors.toList());
                for (java.nio.file.Path p : files) {
                    String name = p.getFileName().toString();
                    if ("AgentCommandDAO.java".equals(name) || "RolloutDAO.java".equals(name)
                            || "AgentCommandMapper.java".equals(name) || "RolloutMapper.java".equals(name)) {
                        continue;
                    }
                    String src = new String(java.nio.file.Files.readAllBytes(p),
                            java.nio.charset.StandardCharsets.UTF_8);
                    if (src.contains("insertConfigManagedInstallIfNotInFlight")
                            || src.contains("insertAndClaimConfigManagedInstallIfNotInFlight")
                            || src.contains("replacePendingConfigManagedInstall")) {
                        callers.add(name);
                    }
                }
            }
        }
        assertEquals(java.util.Collections.singletonList("AppReconciler.java"), callers);
    }

    private static AgentCommand forged(AgentCommand c) {
        c.setDeviceNumber("dev-1");
        c.recordActor(FORGED);
        return c;
    }
}
