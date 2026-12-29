/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

import com.hmdm.persistence.domain.AgentRollout;
import com.hmdm.persistence.mapper.RolloutMapper;
import com.hmdm.testsupport.PgDatabase;
import org.junit.ClassRule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Compare-and-set stage transitions on {@code agentRollout} against real PostgreSQL:
 * {@link RolloutMapper#moveStage} only advances when {@code stage == from}, and
 * {@link RolloutMapper#cancelActive} only cancels active ({@code canary}/{@code fleet}) rollouts,
 * leaving terminal rows, siblings, and other tenants' rollouts untouched.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class RolloutStagePgTest {

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("rollout_stage_it_");

    @Test
    public void moveStageUpdatesOnlyMatchingIdAndExpectedStage() throws Exception {
        int tenantA = DB.customer();
        int tenantB = DB.customer();

        RolloutMapper mapper = DB.get(RolloutMapper.class);
        RolloutDAO dao = DB.get(RolloutDAO.class);

        AgentRollout canaryA = insertRollout(dao, tenantA, "canary", 1000L);
        AgentRollout doneA = insertRollout(dao, tenantA, "done", 1100L);
        AgentRollout canaryB = insertRollout(dao, tenantB, "canary", 1200L);

        // Stale/wrong expected stage returns 0 and mutates nothing.
        assertEquals(0, mapper.moveStage(canaryA.getId(), "fleet", "done", 2000L));
        assertStageAndUpdatedAt(mapper, canaryA.getId(), "canary", 1000L);
        assertStageAndUpdatedAt(mapper, doneA.getId(), "done", 1100L);
        assertStageAndUpdatedAt(mapper, canaryB.getId(), "canary", 1200L);

        // Matching stage advances only the target rollout.
        assertEquals(1, mapper.moveStage(canaryA.getId(), "canary", "fleet", 2500L));
        assertStageAndUpdatedAt(mapper, canaryA.getId(), "fleet", 2500L);
        assertStageAndUpdatedAt(mapper, doneA.getId(), "done", 1100L);
        assertStageAndUpdatedAt(mapper, canaryB.getId(), "canary", 1200L);

        // Replaying the now-stale "canary" CAS fails via both mapper and DAO without touching updatedAt.
        assertEquals(0, mapper.moveStage(canaryA.getId(), "canary", "done", 3000L));
        assertFalse(dao.moveStage(canaryA.getId(), "canary", "done"));
        assertStageAndUpdatedAt(mapper, canaryA.getId(), "fleet", 2500L);

        // Terminal sibling cannot be moved with an active expected stage.
        assertEquals(0, mapper.moveStage(doneA.getId(), "canary", "fleet", 3500L));
        assertStageAndUpdatedAt(mapper, doneA.getId(), "done", 1100L);

        // DAO succeeds when expected stage matches ("fleet" -> "done") and leaves other rows untouched.
        assertTrue(dao.moveStage(canaryA.getId(), "fleet", "done"));
        AgentRollout finishedA = mapper.findById(canaryA.getId());
        assertEquals("done", finishedA.getStage());
        assertTrue("updatedAt should advance", finishedA.getUpdatedAt() > 2500L);
        assertStageAndUpdatedAt(mapper, doneA.getId(), "done", 1100L);
        assertStageAndUpdatedAt(mapper, canaryB.getId(), "canary", 1200L);

        // Direct canary -> done transition (whole-fleet canary completion) updates only tenantB's row.
        assertEquals(1, mapper.moveStage(canaryB.getId(), "canary", "done", 4000L));
        assertStageAndUpdatedAt(mapper, canaryB.getId(), "done", 4000L);
        assertStageAndUpdatedAt(mapper, canaryA.getId(), "done", finishedA.getUpdatedAt());
        assertStageAndUpdatedAt(mapper, doneA.getId(), "done", 1100L);
    }

    @Test
    public void cancelActiveCancelsOnlyCanaryAndFleetRollouts() throws Exception {
        int tenantA = DB.customer();
        int tenantB = DB.customer();

        RolloutMapper mapper = DB.get(RolloutMapper.class);
        RolloutDAO dao = DB.get(RolloutDAO.class);

        AgentRollout canaryA = insertRollout(dao, tenantA, "canary", 1000L);
        AgentRollout doneA = insertRollout(dao, tenantA, "done", 1100L);
        AgentRollout cancelledA = insertRollout(dao, tenantA, "cancelled", 1200L);
        AgentRollout canaryB = insertRollout(dao, tenantB, "canary", 1300L);

        // Cancelling a canary rollout succeeds and leaves sibling and foreign-tenant rollouts untouched.
        assertEquals(1, mapper.cancelActive(canaryA.getId(), 2000L));
        assertStageAndUpdatedAt(mapper, canaryA.getId(), "cancelled", 2000L);
        assertStageAndUpdatedAt(mapper, doneA.getId(), "done", 1100L);
        assertStageAndUpdatedAt(mapper, cancelledA.getId(), "cancelled", 1200L);
        assertStageAndUpdatedAt(mapper, canaryB.getId(), "canary", 1300L);

        // Re-cancelling an already-cancelled rollout is a no-op (returns 0 and preserves updatedAt).
        assertEquals(0, mapper.cancelActive(canaryA.getId(), 2100L));
        assertStageAndUpdatedAt(mapper, canaryA.getId(), "cancelled", 2000L);

        // Terminal stages ("done" and "cancelled") refuse cancelActive via both mapper and DAO.
        assertEquals(0, mapper.cancelActive(doneA.getId(), 2200L));
        assertFalse(dao.cancelActive(doneA.getId()));
        assertStageAndUpdatedAt(mapper, doneA.getId(), "done", 1100L);

        assertEquals(0, mapper.cancelActive(cancelledA.getId(), 2300L));
        assertFalse(dao.cancelActive(cancelledA.getId()));
        assertStageAndUpdatedAt(mapper, cancelledA.getId(), "cancelled", 1200L);

        // A fleet rollout can be cancelled (tenantA has no active rollout now), without touching tenantB's active one.
        AgentRollout fleetA = insertRollout(dao, tenantA, "fleet", 1400L);
        assertEquals(1, mapper.cancelActive(fleetA.getId(), 2500L));
        assertStageAndUpdatedAt(mapper, fleetA.getId(), "cancelled", 2500L);
        assertStageAndUpdatedAt(mapper, canaryB.getId(), "canary", 1300L);
        assertStageAndUpdatedAt(mapper, doneA.getId(), "done", 1100L);

        // DAO cancelActive cancels tenantB's active canary once and returns false on repeat.
        assertTrue(dao.cancelActive(canaryB.getId()));
        AgentRollout cancelledB = mapper.findById(canaryB.getId());
        assertEquals("cancelled", cancelledB.getStage());
        assertTrue("updatedAt should advance", cancelledB.getUpdatedAt() > 1300L);

        assertFalse(dao.cancelActive(canaryB.getId()));
        assertStageAndUpdatedAt(mapper, canaryB.getId(), "cancelled", cancelledB.getUpdatedAt());
    }

    @Test
    public void concurrentCancelAndCompletionNeverOverwriteEachOther() throws Exception {
        int tenantA = DB.customer();
        int tenantB = DB.customer();

        RolloutMapper mapper = DB.get(RolloutMapper.class);
        RolloutDAO dao = DB.get(RolloutDAO.class);

        AgentRollout canaryA = insertRollout(dao, tenantA, "canary", 1000L);
        AgentRollout canaryB = insertRollout(dao, tenantB, "canary", 1000L);

        // Cancel wins on tenantA: late promote and late canary completion both lose CAS.
        assertTrue(dao.cancelActive(canaryA.getId()));
        long cancelledAtA = mapper.findById(canaryA.getId()).getUpdatedAt();
        assertFalse(dao.moveStage(canaryA.getId(), "canary", "fleet"));
        assertFalse(dao.moveStage(canaryA.getId(), "canary", "done"));
        assertStageAndUpdatedAt(mapper, canaryA.getId(), "cancelled", cancelledAtA);

        // Completion wins on tenantB: late cancel and late promote both lose CAS.
        assertTrue(dao.moveStage(canaryB.getId(), "canary", "done"));
        long completedAtB = mapper.findById(canaryB.getId()).getUpdatedAt();
        assertFalse(dao.cancelActive(canaryB.getId()));
        assertFalse(dao.moveStage(canaryB.getId(), "canary", "fleet"));
        assertStageAndUpdatedAt(mapper, canaryB.getId(), "done", completedAtB);
    }

    private static AgentRollout insertRollout(RolloutDAO dao, int customerId, String stage, long timestamp) {
        AgentRollout rollout = new AgentRollout();
        rollout.setCustomerId(customerId);
        rollout.setTargetVersion("1.2.3");
        rollout.setPackageName("com.mdmesh.agent");
        rollout.setApkUrl("https://mdm.example.test/update/agent.apk?v=123");
        rollout.setApkSha256("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        rollout.setApkVersionCode(123);
        rollout.setStage(stage);
        rollout.setCreatedAt(timestamp);
        rollout.setUpdatedAt(timestamp);
        dao.insertRollout(rollout);
        assertNotNull(rollout.getId());
        return rollout;
    }

    private static void assertStageAndUpdatedAt(RolloutMapper mapper, int id, String expectedStage, long expectedUpdatedAt) {
        AgentRollout row = mapper.findById(id);
        assertNotNull("rollout " + id + " must exist", row);
        assertEquals("stage of rollout " + id, expectedStage, row.getStage());
        assertEquals("updatedAt of rollout " + id, Long.valueOf(expectedUpdatedAt), row.getUpdatedAt());
    }
}
