/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

import com.hmdm.persistence.domain.AgentRollout;
import com.hmdm.persistence.mapper.RolloutMapper;
import com.hmdm.testsupport.PgDatabase;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Compare-and-set stage transitions on {@code agentRollout} against real PostgreSQL:
 * {@link RolloutMapper#moveStage} only advances when {@code stage == from}, and
 * {@link RolloutMapper#cancelActive} only cancels active ({@code canary}/{@code fleet}) rollouts,
 * including under concurrent two-connection row-lock contention, while leaving terminal rows,
 * siblings, and other tenants' rollouts completely untouched across all columns.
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

        // Stale/wrong expected stage returns 0 and mutates no column on any row.
        String allBefore = rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), canaryB.getId());
        assertEquals(0, mapper.moveStage(canaryA.getId(), "fleet", "done", 2000L));
        assertEquals(allBefore, rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), canaryB.getId()));

        // Matching stage advances only the target rollout; sibling and foreign-tenant rows stay identical.
        String othersBefore = rolloutRowsSnapshot(doneA.getId(), canaryB.getId());
        assertEquals(1, mapper.moveStage(canaryA.getId(), "canary", "fleet", 2500L));
        assertStageAndUpdatedAt(mapper, canaryA.getId(), "fleet", 2500L);
        assertEquals(othersBefore, rolloutRowsSnapshot(doneA.getId(), canaryB.getId()));

        // Replaying the now-stale "canary" CAS fails via both mapper and DAO without mutating any row.
        String afterPromote = rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), canaryB.getId());
        assertEquals(0, mapper.moveStage(canaryA.getId(), "canary", "done", 3000L));
        assertFalse(dao.moveStage(canaryA.getId(), "canary", "done"));
        assertEquals(afterPromote, rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), canaryB.getId()));

        // Terminal sibling cannot be moved with an active expected stage.
        assertEquals(0, mapper.moveStage(doneA.getId(), "canary", "fleet", 3500L));
        assertEquals(afterPromote, rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), canaryB.getId()));

        // DAO succeeds when expected stage matches ("fleet" -> "done") and leaves other rows untouched.
        assertTrue(dao.moveStage(canaryA.getId(), "fleet", "done"));
        AgentRollout finishedA = mapper.findById(canaryA.getId());
        assertEquals("done", finishedA.getStage());
        assertTrue("updatedAt should advance", finishedA.getUpdatedAt() > 2500L);
        assertEquals(othersBefore, rolloutRowsSnapshot(doneA.getId(), canaryB.getId()));

        // Direct canary -> done transition (whole-fleet canary completion) updates only tenantB's row.
        String tenantABefore = rolloutRowsSnapshot(canaryA.getId(), doneA.getId());
        assertEquals(1, mapper.moveStage(canaryB.getId(), "canary", "done", 4000L));
        assertStageAndUpdatedAt(mapper, canaryB.getId(), "done", 4000L);
        assertEquals(tenantABefore, rolloutRowsSnapshot(canaryA.getId(), doneA.getId()));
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

        // Cancelling a canary rollout succeeds and leaves sibling and foreign-tenant rows untouched across all columns.
        String othersBefore = rolloutRowsSnapshot(doneA.getId(), cancelledA.getId(), canaryB.getId());
        assertEquals(1, mapper.cancelActive(canaryA.getId(), 2000L));
        assertStageAndUpdatedAt(mapper, canaryA.getId(), "cancelled", 2000L);
        assertEquals(othersBefore, rolloutRowsSnapshot(doneA.getId(), cancelledA.getId(), canaryB.getId()));

        // Re-cancelling an already-cancelled rollout and cancelling terminal stages mutate nothing.
        String allAfterFirstCancel = rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), cancelledA.getId(), canaryB.getId());
        assertEquals(0, mapper.cancelActive(canaryA.getId(), 2100L));
        assertEquals(0, mapper.cancelActive(doneA.getId(), 2200L));
        assertFalse(dao.cancelActive(doneA.getId()));
        assertEquals(0, mapper.cancelActive(cancelledA.getId(), 2300L));
        assertFalse(dao.cancelActive(cancelledA.getId()));
        assertEquals(allAfterFirstCancel,
                rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), cancelledA.getId(), canaryB.getId()));

        // A fleet rollout can be cancelled (tenantA has no active rollout now), without touching other rows.
        AgentRollout fleetA = insertRollout(dao, tenantA, "fleet", 1400L);
        String othersBeforeFleetCancel = rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), cancelledA.getId(), canaryB.getId());
        assertEquals(1, mapper.cancelActive(fleetA.getId(), 2500L));
        assertStageAndUpdatedAt(mapper, fleetA.getId(), "cancelled", 2500L);
        assertEquals(othersBeforeFleetCancel,
                rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), cancelledA.getId(), canaryB.getId()));

        // DAO cancelActive cancels tenantB's active canary once, leaves tenantA rows untouched, and returns false on repeat.
        String tenantARows = rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), cancelledA.getId(), fleetA.getId());
        assertTrue(dao.cancelActive(canaryB.getId()));
        AgentRollout cancelledB = mapper.findById(canaryB.getId());
        assertEquals("cancelled", cancelledB.getStage());
        assertTrue("updatedAt should advance", cancelledB.getUpdatedAt() > 1300L);
        assertEquals(tenantARows, rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), cancelledA.getId(), fleetA.getId()));

        String allFinal = rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), cancelledA.getId(), fleetA.getId(), canaryB.getId());
        assertFalse(dao.cancelActive(canaryB.getId()));
        assertEquals(allFinal,
                rolloutRowsSnapshot(canaryA.getId(), doneA.getId(), cancelledA.getId(), fleetA.getId(), canaryB.getId()));
    }

    @Test
    public void concurrentRowLockContentionReEvaluatesStagePredicateAndNeverOverwritesWinner() throws Exception {
        int tenantA = DB.customer();
        int tenantB = DB.customer();

        RolloutMapper mapper = DB.get(RolloutMapper.class);
        RolloutDAO dao = DB.get(RolloutDAO.class);

        AgentRollout canaryA = insertRollout(dao, tenantA, "canary", 1000L);
        AgentRollout fleetB = insertRollout(dao, tenantB, "fleet", 1000L);

        // Race 1: Connection 1 cancels canaryA inside an open transaction while Connection 2 blocks in moveStage.
        // After Connection 1 commits, Connection 2 must re-evaluate `stage = #{from}` on the committed tuple and update 0 rows.
        String tenantBBeforeRace1 = rolloutRowsSnapshot(fleetB.getId());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection tx1 = DB.connect()) {
            tx1.setAutoCommit(false);
            try (PreparedStatement ps = tx1.prepareStatement(
                    "UPDATE agentRollout SET stage = 'cancelled', updatedAt = ? WHERE id = ? AND stage IN ('canary','fleet')")) {
                ps.setLong(1, 2000L);
                ps.setInt(2, canaryA.getId());
                assertEquals(1, ps.executeUpdate());
            }

            Future<Integer> blockedMove = pool.submit(() -> mapper.moveStage(canaryA.getId(), "canary", "fleet", 3000L));
            DB.awaitLockWaits(1, blockedMove);
            assertFalse("blocked moveStage must wait on Connection 1's row lock", blockedMove.isDone());

            tx1.commit();
            assertEquals("losing moveStage must re-check stage after lock release and affect 0 rows",
                    Integer.valueOf(0), blockedMove.get(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertStageAndUpdatedAt(mapper, canaryA.getId(), "cancelled", 2000L);
        assertEquals(tenantBBeforeRace1, rolloutRowsSnapshot(fleetB.getId()));

        // Race 2: Connection 1 completes fleetB -> done inside an open transaction while Connection 2 blocks in cancelActive.
        // After Connection 1 commits, Connection 2 must re-evaluate `stage IN ('canary','fleet')` and update 0 rows.
        String tenantABeforeRace2 = rolloutRowsSnapshot(canaryA.getId());
        ExecutorService pool2 = Executors.newSingleThreadExecutor();
        try (Connection tx2 = DB.connect()) {
            tx2.setAutoCommit(false);
            try (PreparedStatement ps = tx2.prepareStatement(
                    "UPDATE agentRollout SET stage = 'done', updatedAt = ? WHERE id = ? AND stage = 'fleet'")) {
                ps.setLong(1, 2500L);
                ps.setInt(2, fleetB.getId());
                assertEquals(1, ps.executeUpdate());
            }

            Future<Integer> blockedCancel = pool2.submit(() -> mapper.cancelActive(fleetB.getId(), 3500L));
            DB.awaitLockWaits(1, blockedCancel);
            assertFalse("blocked cancelActive must wait on Connection 1's row lock", blockedCancel.isDone());

            tx2.commit();
            assertEquals("losing cancelActive must re-check active stage after lock release and affect 0 rows",
                    Integer.valueOf(0), blockedCancel.get(15, TimeUnit.SECONDS));
        } finally {
            pool2.shutdownNow();
        }
        assertStageAndUpdatedAt(mapper, fleetB.getId(), "done", 2500L);
        assertEquals(tenantABeforeRace2, rolloutRowsSnapshot(canaryA.getId()));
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

    private static String rolloutRowsSnapshot(int... ids) throws Exception {
        String idList = Arrays.stream(ids).mapToObj(String::valueOf).collect(Collectors.joining(", "));
        return DB.text("SELECT COALESCE(jsonb_agg(to_jsonb(t) ORDER BY t.id), '[]'::jsonb)::text "
                + "FROM agentRollout t WHERE t.id IN (" + idList + ")");
    }
}
