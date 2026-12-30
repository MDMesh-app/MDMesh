/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.AgentRollout;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.mapper.AgentCommandMapper;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.persistence.mapper.RolloutMapper;
import com.hmdm.rest.json.InstallPayloadBuilder;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.resource.RolloutResource;
import com.hmdm.rest.resource.support.RolloutRequeuer;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import com.hmdm.util.InstallIntegrity;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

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

    @Test
    public void cancelActiveRetiresOnlyThatRolloutsPendingInstallsAndPreservesEverythingElse() throws Exception {
        int tenantA = DB.customer();
        int tenantB = DB.customer();
        devices(tenantA, "rc-pending-1", "rc-pending-2", "rc-delivered", "rc-done",
                "rc-untagged", "rc-manual", "rc-config");
        devices(tenantB, "rc-tenant-b");

        RolloutDAO rolloutDAO = DB.get(RolloutDAO.class);
        AgentCommandDAO commandDAO = DB.get(AgentCommandDAO.class);
        AgentCommandMapper commandMapper = DB.get(AgentCommandMapper.class);
        RolloutRequeuer requeuer = new RolloutRequeuer(rolloutDAO);

        AgentRollout r1 = insertRollout(rolloutDAO, tenantA, "fleet", 1000L);
        AgentRollout rOtherTenant = insertRollout(rolloutDAO, tenantB, "fleet", 1000L);

        // Queue rollout-owned app.install commands via RolloutRequeuer.enqueue (used by create, promote, and requeue).
        assertTrue(requeuer.enqueue(r1, "rc-pending-1", 1100L));
        assertTrue(requeuer.enqueue(r1, "rc-pending-2", 1100L));
        assertTrue(requeuer.enqueue(r1, "rc-delivered", 1100L));
        assertTrue(requeuer.enqueue(r1, "rc-done", 1100L));
        assertTrue(requeuer.enqueue(rOtherTenant, "rc-tenant-b", 1100L));

        AgentCommand pending1 = commandDAO.listPending("rc-pending-1").get(0);
        AgentCommand pending2 = commandDAO.listPending("rc-pending-2").get(0);
        AgentCommand delivered = commandDAO.listPending("rc-delivered").get(0);
        AgentCommand done = commandDAO.listPending("rc-done").get(0);
        AgentCommand otherTenantCmd = commandDAO.listPending("rc-tenant-b").get(0);
        assertEquals(r1.getId(), pending1.getRolloutId());
        assertEquals(r1.getId(), pending2.getRolloutId());
        assertEquals(rOtherTenant.getId(), otherTenantCmd.getRolloutId());

        // Advance one rollout command to delivered and one to done before cancel.
        assertNotNull(commandDAO.claimForDelivery(delivered, 1200L));
        assertNotNull(commandDAO.claimForDelivery(done, 1200L));
        commandDAO.markResultWithTime("rc-done", done.getId(), "done", "installed", 1300L);

        // Pre-migration untagged pending command (rolloutId IS NULL) with the exact same payload as r1.
        int untaggedId = insertUntaggedInstall("rc-untagged", pending1.getPayload(), 1100L);

        // Unrelated manual app.install for the SAME package on another device and for a DIFFERENT package on rc-pending-1.
        AgentCommand manualSamePkg = appInstall("rc-manual", pending1.getPayload(), 1100L);
        assertTrue(commandDAO.insertNewestInstall(manualSamePkg));
        AgentCommand manualOtherPkg = appInstall("rc-pending-1", installPayload("com.example.pos", 1), 1100L);
        assertTrue(commandDAO.insertNewestInstall(manualOtherPkg));

        // Unrelated configuration app.install (AppReconciler calls RolloutDAO.insertIfNotInFlight with rolloutId == null).
        AgentCommand configInstall = appInstall("rc-config", installPayload("com.example.cfg", 2), 1100L);
        assertTrue(rolloutDAO.insertIfNotInFlight(configInstall));
        AgentCommand configStored = commandDAO.listPending("rc-config").get(0);
        assertNull(configStored.getRolloutId());

        // Cancel rollout r1 atomically.
        assertTrue(rolloutDAO.cancelActive(r1.getId()));
        assertEquals("cancelled", rolloutDAO.findById(r1.getId()).getStage());

        // r1's pending commands are retired with status='expired', completedAt set, detail='rollout cancelled'.
        assertEquals("expired|rollout cancelled", commandStatusAndDetail(pending1.getId()));
        assertEquals("expired|rollout cancelled", commandStatusAndDetail(pending2.getId()));
        assertEquals(1, DB.scalar("SELECT count(*) FROM agentCommand WHERE id = " + pending1.getId()
                + " AND completedAt IS NOT NULL AND deliveredAt IS NULL"));

        // A check-in on rc-pending-2 sees no pending commands, requeuer queues nothing, and stale claim returns null.
        Device device2 = new Device();
        device2.setNumber("rc-pending-2");
        device2.setCustomerId(tenantA);
        assertFalse(requeuer.requeue(device2, 2000L));
        assertFalse(commandDAO.hasPending("rc-pending-2"));
        assertTrue(commandDAO.listPending("rc-pending-2").isEmpty());
        assertNull("stale reference to retired command must not be claimed via DAO",
                commandDAO.claimForDelivery(pending2, 2000L));
        assertNull("stale id must not be claimed via mapper",
                commandMapper.claimForDelivery(pending2.getId(), 2000L));

        // rc-pending-1 still keeps its unrelated manual install, and only that.
        List<AgentCommand> pendingOn1 = commandDAO.listPending("rc-pending-1");
        assertEquals(1, pendingOn1.size());
        assertEquals(manualOtherPkg.getId(), pendingOn1.get(0).getId());

        // Delivered & done commands from r1, pre-migration untagged row, manual/config installs, and tenant B are untouched.
        assertEquals("delivered|-", commandStatusAndDetail(delivered.getId()));
        assertEquals("done|installed", commandStatusAndDetail(done.getId()));
        assertEquals("pending|-", commandStatusAndDetail(untaggedId));
        assertEquals("pending|-", commandStatusAndDetail(manualSamePkg.getId()));
        assertEquals("pending|-", commandStatusAndDetail(manualOtherPkg.getId()));
        assertEquals("pending|-", commandStatusAndDetail(configStored.getId()));
        assertEquals("pending|-", commandStatusAndDetail(otherTenantCmd.getId()));
        assertEquals("fleet", rolloutDAO.findById(rOtherTenant.getId()).getStage());

        // Pre-migration untagged command remains deliverable on its old TTL.
        AgentCommand untaggedCmd = commandDAO.listPending("rc-untagged").get(0);
        assertNull(untaggedCmd.getRolloutId());
        assertNotNull("pre-migration untagged command must remain claimable",
                commandDAO.claimForDelivery(untaggedCmd, 2100L));

        // FK ON DELETE SET NULL: deleting a rollout clears rolloutId without deleting command history.
        DB.sql("DELETE FROM agentRollout WHERE id = " + r1.getId());
        assertEquals(1, DB.scalar("SELECT count(*) FROM agentCommand WHERE id = " + pending1.getId()
                + " AND rolloutId IS NULL AND status = 'expired'"));
    }

    @Test
    public void stageCheckedEnqueueRefusesCancelledOrDoneRolloutsAndReplacementRolloutSucceeds() throws Exception {
        int tenant = DB.customer();
        devices(tenant, "rr-1");
        DB.sql("UPDATE devices SET agentCapabilities = '{\"appManagement\":[\"silentInstall\"]}' WHERE number = 'rr-1'");

        RolloutDAO rolloutDAO = DB.get(RolloutDAO.class);
        RolloutMapper rolloutMapper = DB.get(RolloutMapper.class);
        AgentCommandDAO commandDAO = DB.get(AgentCommandDAO.class);
        RolloutRequeuer requeuer = new RolloutRequeuer(rolloutDAO);

        AgentRollout r1 = insertRollout(rolloutDAO, tenant, "canary", 1000L, "1.2.3", 123);
        rolloutDAO.insertCanary(r1.getId(), "rr-1");
        assertTrue(requeuer.enqueue(r1, "rr-1", 1100L));
        assertTrue(rolloutDAO.listPendingInstallNumbers(tenant, "com.mdmesh.agent").contains("rr-1"));

        // Cancel r1: retires pending install and blocks further enqueues for r1 (via both DAO and direct mapper SQL).
        assertTrue(rolloutDAO.cancelActive(r1.getId()));
        assertFalse("requeuer.enqueue must refuse a cancelled rollout", requeuer.enqueue(r1, "rr-1", 1200L));
        AgentCommand directCmd = appInstall("rr-1", installPayload("com.mdmesh.agent", 123), 1200L);
        directCmd.setRolloutId(r1.getId());
        assertEquals("direct mapper insertIfNotInFlight must refuse a cancelled rollout",
                0, rolloutMapper.insertIfNotInFlight(directCmd));

        // Done rollout also refuses new inserts.
        AgentRollout doneRollout = insertRollout(rolloutDAO, tenant, "done", 1250L, "1.2.4", 124);
        assertFalse("requeuer.enqueue must refuse a done rollout", requeuer.enqueue(doneRollout, "rr-1", 1260L));

        // Starting a replacement rollout for a newer version of the same package is unblocked immediately.
        assertNull(rolloutDAO.findActiveByCustomer(tenant));
        Set<String> inFlightAfterCancel = rolloutDAO.listPendingInstallNumbers(tenant, "com.mdmesh.agent");
        assertFalse("cancelled rollout must no longer hold package in-flight", inFlightAfterCancel.contains("rr-1"));

        AgentRollout r2 = insertRollout(rolloutDAO, tenant, "canary", 1300L, "1.3.0", 130);
        rolloutDAO.insertCanary(r2.getId(), "rr-1");
        assertTrue("replacement rollout for newer version of same package must enqueue cleanly",
                requeuer.enqueue(r2, "rr-1", 1300L));

        List<AgentCommand> pending = commandDAO.listPending("rr-1");
        assertEquals(1, pending.size());
        assertEquals(r2.getId(), pending.get(0).getRolloutId());
        assertTrue(pending.get(0).getPayload().contains("\"versionCode\":130"));

        AgentCommand claimed = commandDAO.claimForDelivery(pending.get(0), 1400L);
        assertNotNull("replacement rollout command must be claimable", claimed);
        assertEquals("delivered", claimed.getStatus());
        assertEquals(r2.getId(), claimed.getRolloutId());
    }

    @Test
    public void concurrentCancelSerializesWithEnqueueAndClaimWithoutLeavingDeliverableRows() throws Exception {
        int tenant = DB.customer();
        devices(tenant, "race-enq-1", "race-enq-2", "race-claim-1", "race-claim-2a", "race-claim-2b");

        RolloutDAO rolloutDAO = DB.get(RolloutDAO.class);
        AgentCommandDAO commandDAO = DB.get(AgentCommandDAO.class);
        AgentCommandMapper commandMapper = DB.get(AgentCommandMapper.class);
        RolloutRequeuer requeuer = new RolloutRequeuer(rolloutDAO);

        // Race A: Cancel locks agentRollout first -> concurrent enqueue (promote/requeue) blocks and inserts nothing.
        AgentRollout rA = insertRollout(rolloutDAO, tenant, "fleet", 1000L);
        ExecutorService poolA = Executors.newSingleThreadExecutor();
        try (Connection tx = DB.connect()) {
            tx.setAutoCommit(false);
            try (PreparedStatement ps = tx.prepareStatement(
                    "UPDATE agentRollout SET stage = 'cancelled', updatedAt = ? WHERE id = ? AND stage IN ('canary','fleet')")) {
                ps.setLong(1, 2000L);
                ps.setInt(2, rA.getId());
                assertEquals(1, ps.executeUpdate());
            }

            Future<Boolean> blockedEnqueue = poolA.submit(() -> requeuer.enqueue(rA, "race-enq-1", 2100L));
            DB.awaitLockWaits(1, blockedEnqueue);
            assertFalse("enqueue must wait on cancel's agentRollout lock", blockedEnqueue.isDone());

            tx.commit();
            assertEquals("enqueue must insert nothing once cancel commits",
                    Boolean.FALSE, blockedEnqueue.get(15, TimeUnit.SECONDS));
        } finally {
            poolA.shutdownNow();
        }
        assertEquals(0, DB.scalar("SELECT count(*) FROM agentCommand WHERE rolloutId = " + rA.getId()));

        // Race B: Enqueue acquires FOR SHARE first and inserts a row -> concurrent cancelActive waits, then retires it.
        AgentRollout rB = insertRollout(rolloutDAO, tenant, "fleet", 1000L);
        ExecutorService poolB = Executors.newSingleThreadExecutor();
        int insertedByRaceB;
        try (Connection tx = DB.connect()) {
            tx.setAutoCommit(false);
            try (PreparedStatement lock = tx.prepareStatement(
                    "SELECT id FROM agentRollout WHERE id = ? AND stage IN ('canary','fleet') FOR SHARE")) {
                lock.setInt(1, rB.getId());
                assertTrue(lock.executeQuery().next());
            }
            try (PreparedStatement ins = tx.prepareStatement(
                    "INSERT INTO agentCommand (deviceNumber, type, payload, requiresCapability, status, createdAt, rolloutId) "
                            + "VALUES ('race-enq-2', 'app.install', ?, 'app.silentInstall', 'pending', 2100, ?) RETURNING id")) {
                ins.setString(1, installPayload("com.mdmesh.agent", 123));
                ins.setInt(2, rB.getId());
                try (java.sql.ResultSet rs = ins.executeQuery()) {
                    assertTrue(rs.next());
                    insertedByRaceB = rs.getInt(1);
                }
            }

            Future<Boolean> blockedCancel = poolB.submit(() -> rolloutDAO.cancelActive(rB.getId()));
            DB.awaitLockWaits(1, blockedCancel);
            assertFalse("cancelActive must wait for in-flight FOR SHARE enqueue", blockedCancel.isDone());

            tx.commit();
            assertEquals(Boolean.TRUE, blockedCancel.get(15, TimeUnit.SECONDS));
        } finally {
            poolB.shutdownNow();
        }
        assertEquals("cancelled", rolloutDAO.findById(rB.getId()).getStage());
        assertEquals("row inserted before cancel locked rollout must be retired by cancelActive",
                "expired|rollout cancelled", commandStatusAndDetail(insertedByRaceB));

        // Race C: Cancel locks agentRollout first -> concurrent claimForDelivery blocks and returns null.
        AgentRollout rC = insertRollout(rolloutDAO, tenant, "fleet", 1000L);
        assertTrue(requeuer.enqueue(rC, "race-claim-1", 1100L));
        AgentCommand cmdC = commandDAO.listPending("race-claim-1").get(0);
        ExecutorService poolC = Executors.newSingleThreadExecutor();
        try (Connection tx = DB.connect()) {
            tx.setAutoCommit(false);
            // Update only agentRollout (before retiring agentCommand) to prove claim serializes on agentRollout.
            try (PreparedStatement ps = tx.prepareStatement(
                    "UPDATE agentRollout SET stage = 'cancelled', updatedAt = ? WHERE id = ? AND stage IN ('canary','fleet')")) {
                ps.setLong(1, 2000L);
                ps.setInt(2, rC.getId());
                assertEquals(1, ps.executeUpdate());
            }

            Future<AgentCommand> blockedClaim = poolC.submit(() -> commandDAO.claimForDelivery(cmdC, 2200L));
            DB.awaitLockWaits(1, blockedClaim);
            assertFalse("claimForDelivery must wait on cancel's agentRollout lock", blockedClaim.isDone());

            tx.commit();
            assertNull("claimForDelivery must refuse a cancelled rollout's command",
                    blockedClaim.get(15, TimeUnit.SECONDS));
        } finally {
            poolC.shutdownNow();
        }
        // Even direct mapper.claimForDelivery(id, ts) refuses a pending row whose rollout is cancelled.
        assertNull("mapper.claimForDelivery must also check rollout stage in SQL",
                commandMapper.claimForDelivery(cmdC.getId(), 2300L));
        assertEquals("pending|-", commandStatusAndDetail(cmdC.getId()));

        // Race D: Claim holds FOR SHARE and marks one command delivered -> concurrent cancelActive waits,
        // leaves the delivered command intact, and retires the sibling still-pending command.
        AgentRollout rD = insertRollout(rolloutDAO, tenant, "fleet", 1000L);
        assertTrue(requeuer.enqueue(rD, "race-claim-2a", 1100L));
        assertTrue(requeuer.enqueue(rD, "race-claim-2b", 1100L));
        AgentCommand cmdDelivered = commandDAO.listPending("race-claim-2a").get(0);
        AgentCommand cmdStillPending = commandDAO.listPending("race-claim-2b").get(0);
        ExecutorService poolD = Executors.newSingleThreadExecutor();
        try (Connection tx = DB.connect()) {
            tx.setAutoCommit(false);
            try (PreparedStatement lock = tx.prepareStatement(
                    "SELECT id FROM agentRollout WHERE id = ? AND stage IN ('canary','fleet') FOR SHARE")) {
                lock.setInt(1, rD.getId());
                assertTrue(lock.executeQuery().next());
            }
            try (PreparedStatement claim = tx.prepareStatement(
                    "UPDATE agentCommand SET status = 'delivered', deliveredAt = 2400 WHERE id = ? AND status = 'pending'")) {
                claim.setInt(1, cmdDelivered.getId());
                assertEquals(1, claim.executeUpdate());
            }

            Future<Boolean> blockedCancel = poolD.submit(() -> rolloutDAO.cancelActive(rD.getId()));
            DB.awaitLockWaits(1, blockedCancel);
            assertFalse("cancelActive must wait for in-flight claim FOR SHARE", blockedCancel.isDone());

            tx.commit();
            assertEquals(Boolean.TRUE, blockedCancel.get(15, TimeUnit.SECONDS));
        } finally {
            poolD.shutdownNow();
        }
        assertEquals("cancelled", rolloutDAO.findById(rD.getId()).getStage());
        assertEquals("delivered|-", commandStatusAndDetail(cmdDelivered.getId()));
        assertEquals("expired|rollout cancelled", commandStatusAndDetail(cmdStillPending.getId()));
    }

    @Test
    public void rolloutEnqueueAndCanaryRejectCrossTenantDeviceNumberReuse() throws Exception {
        int tenantA = DB.customer();
        int tenantB = DB.customer();
        int configB = DB.configuration(tenantB, "rollout-reuse-b");
        devices(tenantA, "reuse-1", "reuse-gone", "reuse-race");
        DB.sql("UPDATE devices SET agentCapabilities = '{\"appManagement\":[\"silentInstall\"]}' "
                + "WHERE number IN ('reuse-1', 'reuse-gone', 'reuse-race')");

        RolloutDAO rolloutDAO = DB.get(RolloutDAO.class);
        RolloutMapper rolloutMapper = DB.get(RolloutMapper.class);
        AgentCommandDAO commandDAO = DB.get(AgentCommandDAO.class);
        RolloutRequeuer requeuer = new RolloutRequeuer(rolloutDAO);

        AgentRollout rA = insertRollout(rolloutDAO, tenantA, "canary", 1000L, "1.2.3", 123);

        // Tenant A selected "reuse-1", then it is deleted and recreated with the same number under tenant B.
        assertEquals(3, rolloutDAO.listCustomerDevices(tenantA).size());
        DB.sql("DELETE FROM devices WHERE number = 'reuse-1'");
        DB.sql("INSERT INTO devices (number, customerId, configurationId, agentCapabilities) "
                + "VALUES ('reuse-1', " + tenantB + ", " + configB + ", '{\"appManagement\":[\"silentInstall\"]}')");

        // Neither canary insertion nor rollout enqueue (via DAO or direct mapper SQL) may cross into tenant B.
        rolloutDAO.insertCanary(rA.getId(), "reuse-1");
        assertFalse("canary membership must reject cross-tenant reused device number",
                rolloutDAO.isCanary(rA.getId(), "reuse-1"));
        assertFalse("rollout enqueue must reject cross-tenant reused device number",
                requeuer.enqueue(rA, "reuse-1", 1200L));
        AgentCommand directCrossTenant = appInstall("reuse-1", installPayload("com.mdmesh.agent", 123), 1200L);
        directCrossTenant.setRolloutId(rA.getId());
        assertEquals("direct mapper insertIfNotInFlight must reject cross-tenant device",
                0, rolloutMapper.insertIfNotInFlight(directCrossTenant));
        assertTrue(commandDAO.listPending("reuse-1").isEmpty());

        // Tenant B queues its own rollout command on "reuse-1"; cancelling tenant A's rollout leaves tenant B untouched.
        AgentRollout rB = insertRollout(rolloutDAO, tenantB, "canary", 1250L, "1.2.3", 123);
        rolloutDAO.insertCanary(rB.getId(), "reuse-1");
        assertTrue(rolloutDAO.isCanary(rB.getId(), "reuse-1"));
        assertTrue(requeuer.enqueue(rB, "reuse-1", 1260L));
        AgentCommand cmdB = commandDAO.listPending("reuse-1").get(0);
        assertEquals(rB.getId(), cmdB.getRolloutId());

        assertTrue(rolloutDAO.cancelActive(rA.getId()));
        assertEquals("pending|-", commandStatusAndDetail(cmdB.getId()));

        // Deleting a device without recreating it still surfaces DeviceGoneException from rollout enqueue.
        AgentRollout rA2 = insertRollout(rolloutDAO, tenantA, "fleet", 1300L, "1.2.4", 124);
        DB.sql("DELETE FROM devices WHERE number = 'reuse-gone'");
        try {
            requeuer.enqueue(rA2, "reuse-gone", 1310L);
            fail("deleted device must throw DeviceGoneException");
        } catch (DeviceGoneException expected) {
            assertEquals("reuse-gone", expected.deviceNumber);
        }

        // Enqueue locks devices FOR KEY SHARE after agentRollout FOR SHARE, so a concurrent delete serializes cleanly.
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection tx = DB.connect()) {
            tx.setAutoCommit(false);
            try (PreparedStatement del = tx.prepareStatement("DELETE FROM devices WHERE number = 'reuse-race'")) {
                assertEquals(1, del.executeUpdate());
            }

            Future<Boolean> blockedEnqueue = pool.submit(() -> requeuer.enqueue(rA2, "reuse-race", 1320L));
            DB.awaitLockWaits(1, blockedEnqueue);
            assertFalse("enqueue must wait on uncommitted device delete", blockedEnqueue.isDone());

            tx.commit();
            try {
                blockedEnqueue.get(15, TimeUnit.SECONDS);
                fail("enqueue must fail with DeviceGoneException after device delete commits");
            } catch (ExecutionException e) {
                assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof DeviceGoneException);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(0, DB.scalar("SELECT count(*) FROM agentCommand WHERE deviceNumber = 'reuse-race'"));
    }

    @Test
    public void completingWholeFleetCanaryRetiresRemainingPendingInstallsAndPreservesDeliveredDoneFailed()
            throws Exception {
        int tenant = DB.customer();
        int adminId = DB.user(tenant, PgDatabase.ORG_ADMIN, true);
        devices(tenant, "done-updated", "done-updated-pending", "done-lost-cap", "done-delivered", "done-acked", "done-failed");
        DB.sql("UPDATE devices SET agentCapabilities = '{\"appManagement\":[\"silentInstall\"]}' "
                + "WHERE customerId = " + tenant);

        RolloutDAO rolloutDAO = DB.get(RolloutDAO.class);
        AgentCommandDAO commandDAO = DB.get(AgentCommandDAO.class);
        RolloutRequeuer requeuer = new RolloutRequeuer(rolloutDAO);
        RolloutResource resource = new RolloutResource(
                rolloutDAO, DB.get(DeviceDAO.class), requeuer, null, "https://mdm.example.test");

        AgentRollout r1 = insertRollout(rolloutDAO, tenant, "canary", 1000L, "1.2.3", 123);
        for (String number : new String[]{"done-updated", "done-updated-pending", "done-lost-cap", "done-delivered", "done-acked", "done-failed"}) {
            rolloutDAO.insertCanary(r1.getId(), number);
            assertTrue(requeuer.enqueue(r1, number, 1100L));
        }

        AgentCommand cmdUpdated = commandDAO.listPending("done-updated").get(0);
        AgentCommand cmdUpdatedPending = commandDAO.listPending("done-updated-pending").get(0);
        AgentCommand cmdLostCap = commandDAO.listPending("done-lost-cap").get(0);
        AgentCommand cmdDelivered = commandDAO.listPending("done-delivered").get(0);
        AgentCommand cmdAcked = commandDAO.listPending("done-acked").get(0);
        AgentCommand cmdFailed = commandDAO.listPending("done-failed").get(0);

        // Advance each canary device into its pre-completion state.
        assertNotNull(commandDAO.claimForDelivery(cmdUpdated, 1200L));
        DB.sql("INSERT INTO device_state (deviceNumber, updatedAt, agentVersion) VALUES ('done-updated', 1250, '1.2.3')");

        // "done-updated-pending" already reports targetVersion while its rollout command is still pending.
        DB.sql("INSERT INTO device_state (deviceNumber, updatedAt, agentVersion) VALUES ('done-updated-pending', 1250, '1.2.3')");

        assertNotNull(commandDAO.claimForDelivery(cmdDelivered, 1200L));
        DB.sql("UPDATE devices SET agentCapabilities = '{}' WHERE number = 'done-delivered'");

        assertNotNull(commandDAO.claimForDelivery(cmdAcked, 1200L));
        commandDAO.markResultWithTime("done-acked", cmdAcked.getId(), "done", "installed", 1250L);
        DB.sql("INSERT INTO device_state (deviceNumber, updatedAt, agentVersion) VALUES ('done-acked', 1260, '1.2.3')");

        assertNotNull(commandDAO.claimForDelivery(cmdFailed, 1200L));
        commandDAO.markResultWithTime("done-failed", cmdFailed.getId(), "failed", "checksum", 1250L);
        DB.sql("UPDATE devices SET agentCapabilities = '{}' WHERE number = 'done-failed'");

        // "done-lost-cap" still has its pending install, then loses install capability before pickup.
        DB.sql("UPDATE devices SET agentCapabilities = '{}' WHERE number = 'done-lost-cap'");

        // RolloutResource.active() auto-completes the whole-fleet canary to "done".
        SecurityContext.init(Fakes.user(adminId, tenant, "edit_devices", "devices"));
        try {
            Response activeResp = resource.active();
            assertEquals(Response.ResponseStatus.OK, activeResp.getStatus());
        } finally {
            SecurityContext.release();
        }

        assertEquals("done", rolloutDAO.findById(r1.getId()).getStage());
        // Undelivered pending command on the capability-lost device is retired atomically with stage='done'.
        assertEquals("expired|rollout completed", commandStatusAndDetail(cmdLostCap.getId()));
        assertEquals(1, DB.scalar("SELECT count(*) FROM agentCommand WHERE id = " + cmdLostCap.getId()
                + " AND completedAt IS NOT NULL AND deliveredAt IS NULL"));
        // Both updated devices (delivered AND still-pending) record version-confirmed completion evidence.
        assertEquals("done|agent reports version 1.2.3", commandStatusAndDetail(cmdUpdated.getId()));
        assertEquals("done|agent reports version 1.2.3", commandStatusAndDetail(cmdUpdatedPending.getId()));
        // Delivered/done/failed rows on other devices stay intact.
        assertEquals("delivered|-", commandStatusAndDetail(cmdDelivered.getId()));
        assertEquals("done|installed", commandStatusAndDetail(cmdAcked.getId()));
        assertEquals("failed|checksum", commandStatusAndDetail(cmdFailed.getId()));

        // Once "done-lost-cap" regains install capability, no stranded pending row blocks check-in or replacement rollout.
        DB.sql("UPDATE devices SET agentCapabilities = '{\"appManagement\":[\"silentInstall\"]}' "
                + "WHERE number = 'done-lost-cap'");
        assertFalse("hasPending must be false after rollout completion retires pending command",
                commandDAO.hasPending("done-lost-cap"));
        assertTrue(commandDAO.listPending("done-lost-cap").isEmpty());
        assertFalse(rolloutDAO.listPendingInstallNumbers(tenant, "com.mdmesh.agent").contains("done-lost-cap"));

        AgentRollout r2 = insertRollout(rolloutDAO, tenant, "canary", 2000L, "1.3.0", 130);
        rolloutDAO.insertCanary(r2.getId(), "done-lost-cap");
        assertTrue("replacement rollout must enqueue cleanly on device whose prior rollout completed",
                requeuer.enqueue(r2, "done-lost-cap", 2000L));
        List<AgentCommand> pendingR2 = commandDAO.listPending("done-lost-cap");
        assertEquals(1, pendingR2.size());
        assertEquals(r2.getId(), pendingR2.get(0).getRolloutId());
        AgentCommand claimedR2 = commandDAO.claimForDelivery(pendingR2.get(0), 2100L);
        assertNotNull(claimedR2);
        assertEquals("delivered", claimedR2.getStatus());
    }

    @Test
    public void delayedCompletionAfterCrossTenantReuseLeavesNewTenantsInstallUntouched() throws Exception {
        int tenantA = DB.customer();
        int tenantB = DB.customer();
        int configB = DB.configuration(tenantB, "rollout-delayed-b");
        devices(tenantA, "dc-1", "dc-2", "dc-same-tenant");
        DB.sql("UPDATE devices SET agentCapabilities = '{\"appManagement\":[\"silentInstall\"]}' "
                + "WHERE customerId = " + tenantA);

        RolloutDAO rolloutDAO = DB.get(RolloutDAO.class);
        RolloutMapper rolloutMapper = DB.get(RolloutMapper.class);
        AgentCommandDAO commandDAO = DB.get(AgentCommandDAO.class);
        RolloutRequeuer requeuer = new RolloutRequeuer(rolloutDAO);

        AgentRollout rA = insertRollout(rolloutDAO, tenantA, "canary", 1000L, "1.2.3", 123);
        rolloutDAO.insertCanary(rA.getId(), "dc-1");
        rolloutDAO.insertCanary(rA.getId(), "dc-2");
        assertTrue(requeuer.enqueue(rA, "dc-1", 1100L));
        assertTrue(requeuer.enqueue(rA, "dc-2", 1100L));
        assertTrue(rolloutDAO.moveStage(rA.getId(), "canary", "done"));

        // Delete "dc-1" and "dc-2" from tenant A and recreate them under tenant B.
        DB.sql("DELETE FROM devices WHERE number IN ('dc-1', 'dc-2')");
        DB.sql("INSERT INTO devices (number, customerId, configurationId, agentCapabilities) VALUES "
                + "('dc-1', " + tenantB + ", " + configB + ", '{\"appManagement\":[\"silentInstall\"]}'), "
                + "('dc-2', " + tenantB + ", " + configB + ", '{\"appManagement\":[\"silentInstall\"]}')");

        // Tenant B starts a rollout for the exact same APK (identical payload) on "dc-1",
        // and has an untagged command with the exact same payload on "dc-2".
        AgentRollout rB = insertRollout(rolloutDAO, tenantB, "canary", 1200L, "1.2.3", 123);
        rolloutDAO.insertCanary(rB.getId(), "dc-1");
        assertTrue(requeuer.enqueue(rB, "dc-1", 1250L));
        AgentCommand cmdB = commandDAO.listPending("dc-1").get(0);
        int untaggedB = insertUntaggedInstall("dc-2", cmdB.getPayload(), 1250L);

        // Tenant A starts a later rollout rA2 for the same APK on "dc-same-tenant".
        AgentRollout rA2 = insertRollout(rolloutDAO, tenantA, "canary", 1200L, "1.2.3", 123);
        rolloutDAO.insertCanary(rA2.getId(), "dc-same-tenant");
        assertTrue(requeuer.enqueue(rA2, "dc-same-tenant", 1250L));
        AgentCommand cmdA2 = commandDAO.listPending("dc-same-tenant").get(0);

        // Delayed completion from tenant A's finished rollout rA must not touch tenant B's tagged or untagged
        // commands, nor tenant A's newer rollout rA2.
        requeuer.completeInstalls(rA, "dc-1", "1.2.3", 2000L);
        requeuer.completeInstalls(rA, "dc-2", "1.2.3", 2000L);
        requeuer.completeInstalls(rA, "dc-same-tenant", "1.2.3", 2000L);
        assertEquals("direct mapper completeOpenInstalls must also reject cross-tenant device",
                0, rolloutMapper.completeOpenInstalls(rA.getId(), tenantA, "dc-1", cmdB.getPayload(),
                        1000L, 2000L, "agent reports version 1.2.3"));
        assertEquals("direct mapper completeOpenInstalls must reject another rollout's command",
                0, rolloutMapper.completeOpenInstalls(rA.getId(), tenantA, "dc-same-tenant", cmdA2.getPayload(),
                        1000L, 2000L, "agent reports version 1.2.3"));

        assertEquals("pending|-", commandStatusAndDetail(cmdB.getId()));
        assertEquals("pending|-", commandStatusAndDetail(untaggedB));
        assertEquals("pending|-", commandStatusAndDetail(cmdA2.getId()));
    }

    @Test
    public void concurrentCustomerDeleteDoesNotDeadlockWithCancelActiveOrMoveStageToDone() throws Exception {
        RolloutDAO rolloutDAO = DB.get(RolloutDAO.class);
        CustomerMapper customerMapper = DB.get(CustomerMapper.class);
        RolloutRequeuer requeuer = new RolloutRequeuer(rolloutDAO);

        // Test both terminal transitions (cancelActive and moveStage -> done) against concurrent customer deletion
        // with 3 devices whose commands are inserted in reverse device order (the exact deadlock trigger).
        for (boolean cancel : new boolean[]{true, false}) {
            // 1) Deterministic overlap: customer delete holds customers FOR UPDATE + cascades devices/commands
            //    while terminal rollout transition waits on customers FOR KEY SHARE (never deadlocking).
            int tenant1 = DB.customer();
            String prefix1 = (cancel ? "cd-c1-" : "cd-d1-");
            devices(tenant1, prefix1 + "1", prefix1 + "2", prefix1 + "3");
            AgentRollout r1 = insertRollout(rolloutDAO, tenant1, cancel ? "fleet" : "canary", 1000L, "1.2.3", 123);
            assertTrue(requeuer.enqueue(r1, prefix1 + "3", 1100L));
            assertTrue(requeuer.enqueue(r1, prefix1 + "2", 1100L));
            assertTrue(requeuer.enqueue(r1, prefix1 + "1", 1100L));

            ExecutorService pool1 = Executors.newSingleThreadExecutor();
            try (Connection tx = DB.connect()) {
                tx.setAutoCommit(false);
                try (PreparedStatement del = tx.prepareStatement("DELETE FROM customers WHERE id = ? AND master = FALSE")) {
                    del.setInt(1, tenant1);
                    assertEquals(1, del.executeUpdate());
                }

                Future<Boolean> blockedTransition = pool1.submit(() -> cancel
                        ? rolloutDAO.cancelActive(r1.getId())
                        : rolloutDAO.moveStage(r1.getId(), "canary", "done"));
                DB.awaitLockWaits(1, blockedTransition);
                assertFalse("terminal transition must wait on customers row lock", blockedTransition.isDone());

                tx.commit();
                assertEquals(Boolean.TRUE, blockedTransition.get(15, TimeUnit.SECONDS));
            } finally {
                pool1.shutdownNow();
            }
            assertEquals(cancel ? "cancelled" : "done", rolloutDAO.findById(r1.getId()).getStage());
            assertEquals(0, DB.scalar("SELECT count(*) FROM agentCommand WHERE rolloutId = " + r1.getId()));

            // 2) Opposite deterministic overlap: rollout transition locks customers FOR KEY SHARE + agentCommand
            //    first while customer delete waits on customers FOR UPDATE (never deadlocking).
            int tenant2 = DB.customer();
            String prefix2 = (cancel ? "cd-c2-" : "cd-d2-");
            devices(tenant2, prefix2 + "1", prefix2 + "2", prefix2 + "3");
            AgentRollout r2 = insertRollout(rolloutDAO, tenant2, cancel ? "fleet" : "canary", 1000L, "1.2.3", 123);
            assertTrue(requeuer.enqueue(r2, prefix2 + "3", 1100L));
            assertTrue(requeuer.enqueue(r2, prefix2 + "2", 1100L));
            assertTrue(requeuer.enqueue(r2, prefix2 + "1", 1100L));

            ExecutorService pool2 = Executors.newSingleThreadExecutor();
            try (Connection tx = DB.connect()) {
                tx.setAutoCommit(false);
                try (PreparedStatement lockCust = tx.prepareStatement(
                        "SELECT c.id FROM customers c JOIN agentRollout r ON r.customerId = c.id "
                                + "WHERE r.id = ? FOR KEY SHARE OF c")) {
                    lockCust.setInt(1, r2.getId());
                    assertTrue(lockCust.executeQuery().next());
                }
                try (PreparedStatement retire = tx.prepareStatement(
                        "WITH target AS (SELECT id FROM agentCommand WHERE rolloutId = ? AND status = 'pending' "
                                + "ORDER BY id FOR NO KEY UPDATE) "
                                + "UPDATE agentCommand SET status = 'expired', completedAt = 2000, detail = 'test' "
                                + "FROM target WHERE agentCommand.id = target.id")) {
                    retire.setInt(1, r2.getId());
                    assertEquals(3, retire.executeUpdate());
                }

                Future<?> blockedDelete = pool2.submit(() -> customerMapper.delete(tenant2));
                DB.awaitLockWaits(1, blockedDelete);
                assertFalse("customer delete must wait on customers FOR KEY SHARE", blockedDelete.isDone());

                tx.commit();
                blockedDelete.get(15, TimeUnit.SECONDS);
            } finally {
                pool2.shutdownNow();
            }
            assertEquals(0, DB.scalar("SELECT count(*) FROM customers WHERE id = " + tenant2));
            assertEquals(0, DB.scalar("SELECT count(*) FROM agentCommand WHERE rolloutId = " + r2.getId()));

            // 3) Uncoordinated barrier race across 6 iterations: neither side may deadlock (SQLState 40P01).
            for (int iter = 0; iter < 6; iter++) {
                int tenantR = DB.customer();
                String prefixR = (cancel ? "cd-cr-" : "cd-dr-") + iter + "-";
                devices(tenantR, prefixR + "1", prefixR + "2", prefixR + "3");
                AgentRollout rR = insertRollout(rolloutDAO, tenantR, cancel ? "fleet" : "canary", 1000L, "1.2.3", 123);
                assertTrue(requeuer.enqueue(rR, prefixR + "3", 1100L));
                assertTrue(requeuer.enqueue(rR, prefixR + "2", 1100L));
                assertTrue(requeuer.enqueue(rR, prefixR + "1", 1100L));

                CyclicBarrier barrier = new CyclicBarrier(2);
                ExecutorService racePool = Executors.newFixedThreadPool(2);
                try {
                    Future<Boolean> transitionFuture = racePool.submit(() -> {
                        barrier.await(10, TimeUnit.SECONDS);
                        return cancel
                                ? rolloutDAO.cancelActive(rR.getId())
                                : rolloutDAO.moveStage(rR.getId(), "canary", "done");
                    });
                    Future<Void> deleteFuture = racePool.submit(() -> {
                        barrier.await(10, TimeUnit.SECONDS);
                        customerMapper.delete(tenantR);
                        return null;
                    });
                    assertEquals(Boolean.TRUE, transitionFuture.get(15, TimeUnit.SECONDS));
                    deleteFuture.get(15, TimeUnit.SECONDS);
                } finally {
                    racePool.shutdownNow();
                }
                assertEquals(0, DB.scalar("SELECT count(*) FROM customers WHERE id = " + tenantR));
                assertEquals(0, DB.scalar("SELECT count(*) FROM agentCommand WHERE rolloutId = " + rR.getId()));
            }
        }
    }

    @Test
    public void delayedCompletionNeverMarksPostMigrationOrManualUntaggedInstallDone() throws Exception {
        int tenant = DB.customer();
        int zeroTenant = DB.customer();
        devices(tenant, "man-1");
        devices(zeroTenant, "man-zero-active");
        DB.sql("UPDATE devices SET agentCapabilities = '{\"appManagement\":[\"silentInstall\"]}' "
                + "WHERE customerId IN (" + tenant + ", " + zeroTenant + ")");

        RolloutDAO rolloutDAO = DB.get(RolloutDAO.class);
        RolloutMapper rolloutMapper = DB.get(RolloutMapper.class);
        AgentCommandDAO commandDAO = DB.get(AgentCommandDAO.class);
        RolloutRequeuer requeuer = new RolloutRequeuer(rolloutDAO);

        // 1) Post-migration rollout transitions to done, then a manual install (rolloutId IS NULL) with the exact
        //    same payload is queued via AgentCommandDAO.insertNewestInstall (as AgentAdminResource.queueCommand does).
        AgentRollout r1 = insertRollout(rolloutDAO, tenant, "canary", 1000L, "1.2.3", 123);
        rolloutDAO.insertCanary(r1.getId(), "man-1");
        assertTrue(requeuer.enqueue(r1, "man-1", 1100L));
        String samePayload = commandDAO.listPending("man-1").get(0).getPayload();
        assertTrue(requeuer.completeStage(r1, "canary", Collections.emptyMap(), 1200L));

        AgentCommand manualPending = appInstall("man-1", samePayload, System.currentTimeMillis());
        assertTrue(commandDAO.insertNewestInstall(manualPending));
        assertNull(manualPending.getRolloutId());

        requeuer.completeInstalls(r1, "man-1", "1.2.3", System.currentTimeMillis());
        assertEquals(0, rolloutMapper.completeOpenInstalls(r1.getId(), tenant, "man-1", samePayload,
                1000L, System.currentTimeMillis(), "agent reports version 1.2.3"));
        assertEquals("pending|-", commandStatusAndDetail(manualPending.getId()));

        // Even after the manual install is delivered, r1 must never touch it.
        assertNotNull(commandDAO.claimForDelivery(manualPending, System.currentTimeMillis()));
        requeuer.completeInstalls(r1, "man-1", "1.2.3", System.currentTimeMillis());
        assertEquals("delivered|-", commandStatusAndDetail(manualPending.getId()));

        // 2) Post-migration rollout with ZERO tagged commands (e.g. its enqueue was skipped/refused because a manual
        //    install was already open) + identical DELIVERED manual install: neither RolloutResource.active() nor
        //    completeInstalls may ever mark the manual command done!
        AgentCommand manualDeliveredZero = appInstall("man-zero-active", samePayload, 1050L);
        assertTrue(commandDAO.insertNewestInstall(manualDeliveredZero));
        assertNotNull(commandDAO.claimForDelivery(manualDeliveredZero, 1060L));
        assertNull(manualDeliveredZero.getRolloutId());

        AgentRollout rZero = insertRollout(rolloutDAO, zeroTenant, "canary", 1000L, "1.2.3", 123);
        rolloutDAO.insertCanary(rZero.getId(), "man-zero-active");
        // Enqueue is skipped by one-open-app-install, leaving rZero with 0 tagged rows.
        assertFalse(requeuer.enqueue(rZero, "man-zero-active", 1100L));
        assertEquals(0, DB.scalar("SELECT count(*) FROM agentCommand WHERE rolloutId = " + rZero.getId()));

        // Device reports target version and RolloutResource.active() auto-completes rZero -> manual stays delivered!
        int zeroAdminId = DB.user(zeroTenant, PgDatabase.ORG_ADMIN, true);
        DB.sql("INSERT INTO device_state (deviceNumber, agentVersion, updatedAt) "
                + "VALUES ('man-zero-active', '1.2.3', 1200)");
        RolloutResource resource = new RolloutResource(
                rolloutDAO, DB.get(DeviceDAO.class), requeuer, null, "https://mdm.example.test");
        SecurityContext.init(Fakes.user(zeroAdminId, zeroTenant, "edit_devices", "devices"));
        try {
            Response activeResp = resource.active();
            assertEquals(Response.ResponseStatus.OK, activeResp.getStatus());
        } finally {
            SecurityContext.release();
        }
        assertEquals("done", rolloutDAO.findById(rZero.getId()).getStage());
        assertEquals("delivered|-", commandStatusAndDetail(manualDeliveredZero.getId()));
        requeuer.completeInstalls(rZero, "man-zero-active", "1.2.3", 1300L);
        assertEquals("delivered|-", commandStatusAndDetail(manualDeliveredZero.getId()));
    }

    @Test
    public void migrationBackfillsActiveRolloutCommandsAndKeepsLegacyCompletionAfterNewEnqueues() throws Exception {
        String changeset = "26.12.29-agentCommand-rolloutId";
        int fromHere = DB.scalar("SELECT count(*) FROM databasechangelog WHERE orderexecuted >= "
                + "(SELECT orderexecuted FROM databasechangelog WHERE id = '" + changeset + "')");
        try {
            try (Connection c = DB.connect()) {
                new Liquibase("liquibase/db.changelog.xml", new ClassLoaderResourceAccessor(),
                        DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(c)))
                        .rollback(fromHere, "common,private");
            }

            int fleetTenant = DB.customer();
            int canaryTenant = DB.customer();
            int doneTenant = DB.customer();
            devices(fleetTenant, "mig-1", "mig-2", "mig-3", "mig-4", "mig-runafter", "mig-badjson", "mig-before",
                    "mig-config", "mig-manual-nocap", "mig-extra-key", "mig-expired-retried", "mig-expired-latest");
            devices(canaryTenant, "mig-c1", "mig-c2", "mig-c3");
            devices(doneTenant, "mig-done");

            String apkUrl = "https://mdm.example.test/update/agent.apk?v=500";
            String sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
            String exactPayload = "{\"url\":\"" + apkUrl + "\",\"packageName\":\"com.mdmesh.agent\","
                    + "\"versionCode\":500,\"sha256\":\"" + sha + "\",\"runAfterInstall\":false}";
            String nullMetaPayload = "{\"url\":\"" + apkUrl + "\",\"packageName\":\"com.mdmesh.agent\","
                    + "\"runAfterInstall\":false}";
            String runAfterTruePayload = "{\"url\":\"" + apkUrl + "\",\"packageName\":\"com.mdmesh.agent\","
                    + "\"versionCode\":500,\"sha256\":\"" + sha + "\",\"runAfterInstall\":true}";
            String extraKeyPayload = "{\"url\":\"" + apkUrl + "\",\"packageName\":\"com.mdmesh.agent\","
                    + "\"versionCode\":500,\"sha256\":\"" + sha + "\",\"runAfterInstall\":false,\"extra\":1}";
            // Exact configuration-install payload produced by ConfigAppInstaller / AppReconciler (no runAfterInstall).
            String configPayload = InstallIntegrity.ensureSha256(
                    InstallPayloadBuilder.build("com.mdmesh.agent", 500, apkUrl, null), u -> sha);

            int rFleetId = DB.scalar("INSERT INTO agentRollout (customerId, targetVersion, packageName, apkUrl, "
                    + "apkSha256, apkVersionCode, stage, createdAt, updatedAt) VALUES (" + fleetTenant
                    + ", '5.0.0', 'com.mdmesh.agent', '" + apkUrl + "', '" + sha + "', 500, 'fleet', 2000, 2000) RETURNING id");
            int rCanaryId = DB.scalar("INSERT INTO agentRollout (customerId, targetVersion, packageName, apkUrl, "
                    + "apkSha256, apkVersionCode, stage, createdAt, updatedAt) VALUES (" + canaryTenant
                    + ", '5.0.0', 'com.mdmesh.agent', '" + apkUrl + "', NULL, NULL, 'canary', 2000, 2000) RETURNING id");
            DB.sql("INSERT INTO agentRolloutCanary (rolloutId, deviceNumber) VALUES (" + rCanaryId + ", 'mig-c1'), ("
                    + rCanaryId + ", 'mig-c3')");
            int rDoneId = DB.scalar("INSERT INTO agentRollout (customerId, targetVersion, packageName, apkUrl, "
                    + "apkSha256, apkVersionCode, stage, createdAt, updatedAt) VALUES (" + doneTenant
                    + ", '5.0.0', 'com.mdmesh.agent', '" + apkUrl + "', '" + sha + "', 500, 'done', 2000, 2100) RETURNING id");

            // Seed pre-migration commands (no rolloutId column yet).
            int cmdLegacy1 = insertPreMigrationInstall("mig-1", exactPayload, "delivered", 2100L, 2110L);
            int cmdLegacy2 = insertPreMigrationInstall("mig-2", exactPayload, "delivered", 2100L, 2110L);
            int cmdLegacyPending = insertPreMigrationInstall("mig-4", exactPayload, "pending", 2100L, null);
            int cmdRunAfterTrue = insertPreMigrationInstall("mig-runafter", runAfterTruePayload, "delivered", 2100L, 2110L);
            int cmdBadJson = insertPreMigrationInstall("mig-badjson", "not-json{", "delivered", 2100L, 2110L);
            int cmdBeforeRollout = insertPreMigrationInstall("mig-before", exactPayload, "delivered", 1500L, 1510L);
            int cmdExtraKey = insertPreMigrationInstall("mig-extra-key", extraKeyPayload, "delivered", 2100L, 2110L);
            // Configuration install (real InstallPayloadBuilder + InstallIntegrity payload, requires app.silentInstall).
            int cmdConfigPending = insertPreMigrationInstall("mig-config", configPayload, "pending", 2100L, null);
            // Manual install queued via AgentCommandDAO.insertNewestInstall with requiresCapability = null, delivered.
            AgentCommand manualNoCap = appInstall("mig-manual-nocap", exactPayload, 2100L);
            manualNoCap.setRequiresCapability(null);
            assertTrue(DB.get(AgentCommandDAO.class).insertNewestInstall(manualNoCap));
            DB.sql("UPDATE agentCommand SET status = 'delivered', deliveredAt = 2110 WHERE id = " + manualNoCap.getId());
            // Expired-after-delivery attempt followed by a newer successful (done) retry with identical payload:
            // migration must NOT tag the superseded expired row.
            int cmdExpiredPrior = insertPreMigrationInstall("mig-expired-retried", exactPayload, "expired", 2100L, 2110L);
            int cmdDoneRetry = insertPreMigrationInstall("mig-expired-retried", exactPayload, "done", 2200L, 2210L);
            DB.sql("UPDATE agentCommand SET completedAt = 2150 WHERE id = " + cmdExpiredPrior,
                    "UPDATE agentCommand SET completedAt = 2250, detail = 'installed' WHERE id = " + cmdDoneRetry);
            // Standalone newest expired-after-delivery attempt (no newer retry): MUST be backfilled so it can complete.
            int cmdExpiredLatest = insertPreMigrationInstall("mig-expired-latest", exactPayload, "expired", 2100L, 2110L);
            DB.sql("UPDATE agentCommand SET completedAt = 2150 WHERE id = " + cmdExpiredLatest);

            int cmdCanaryMatch = insertPreMigrationInstall("mig-c1", nullMetaPayload, "delivered", 2100L, 2110L);
            int cmdCanaryNonMember = insertPreMigrationInstall("mig-c2", nullMetaPayload, "delivered", 2100L, 2110L);
            int cmdCanaryExtraSha = insertPreMigrationInstall("mig-c3", exactPayload, "delivered", 2100L, 2110L);
            int cmdDoneRollout = insertPreMigrationInstall("mig-done", exactPayload, "delivered", 2100L, 2110L);

            // Reapply migration: backfills active rollout commands cleanly.
            DB.migrate();

            assertEquals(rFleetId, DB.scalar("SELECT rolloutId FROM agentCommand WHERE id = " + cmdLegacy1));
            assertEquals(rFleetId, DB.scalar("SELECT rolloutId FROM agentCommand WHERE id = " + cmdLegacy2));
            assertEquals(rFleetId, DB.scalar("SELECT rolloutId FROM agentCommand WHERE id = " + cmdLegacyPending));
            assertEquals(rFleetId, DB.scalar("SELECT rolloutId FROM agentCommand WHERE id = " + cmdExpiredLatest));
            assertEquals(rCanaryId, DB.scalar("SELECT rolloutId FROM agentCommand WHERE id = " + cmdCanaryMatch));
            for (int untagged : new int[]{cmdRunAfterTrue, cmdBadJson, cmdBeforeRollout, cmdExtraKey,
                    cmdConfigPending, manualNoCap.getId(), cmdExpiredPrior, cmdDoneRetry,
                    cmdCanaryNonMember, cmdCanaryExtraSha, cmdDoneRollout}) {
                assertEquals("command " + untagged + " must remain untagged",
                        1, DB.scalar("SELECT count(*) FROM agentCommand WHERE id = " + untagged + " AND rolloutId IS NULL"));
            }

            // Now after upgrade: complete 1st legacy command, enqueue a NEW tagged command for a 3rd device,
            // and verify the 2nd legacy command + latest expired command STILL complete cleanly as done, while
            // the superseded expired attempt and manual install stay untouched!
            RolloutDAO rolloutDAO = DB.get(RolloutDAO.class);
            AgentCommandDAO commandDAO = DB.get(AgentCommandDAO.class);
            RolloutRequeuer requeuer = new RolloutRequeuer(rolloutDAO);
            AgentRollout rFleet = rolloutDAO.findById(rFleetId);
            assertNotNull(rFleet);

            requeuer.completeInstalls(rFleet, "mig-1", "5.0.0", 3000L);
            assertEquals("done|agent reports version 5.0.0", commandStatusAndDetail(cmdLegacy1));

            requeuer.completeInstalls(rFleet, "mig-expired-retried", "5.0.0", 3050L);
            assertEquals("superseded expired attempt must stay expired",
                    "expired|-", commandStatusAndDetail(cmdExpiredPrior));
            assertEquals("done|installed", commandStatusAndDetail(cmdDoneRetry));

            requeuer.completeInstalls(rFleet, "mig-expired-latest", "5.0.0", 3060L);
            assertEquals("done|agent reports version 5.0.0", commandStatusAndDetail(cmdExpiredLatest));

            requeuer.completeInstalls(rFleet, "mig-manual-nocap", "5.0.0", 3070L);
            assertEquals("manual install without requiresCapability must stay delivered",
                    "delivered|-", commandStatusAndDetail(manualNoCap.getId()));

            assertTrue(requeuer.enqueue(rFleet, "mig-3", 3100L));
            AgentCommand cmdNew3 = commandDAO.listPending("mig-3").get(0);
            assertEquals(Integer.valueOf(rFleetId), cmdNew3.getRolloutId());

            requeuer.completeInstalls(rFleet, "mig-2", "5.0.0", 3200L);
            assertEquals("done|agent reports version 5.0.0", commandStatusAndDetail(cmdLegacy2));

            // Cancelling the migrated rollout retires BOTH the backfilled pending command and the newly queued one,
            // while leaving the pending configuration install, manual install, and completed legacy installs untouched.
            assertTrue(rolloutDAO.cancelActive(rFleetId));
            assertEquals("expired|rollout cancelled", commandStatusAndDetail(cmdLegacyPending));
            assertEquals("expired|rollout cancelled", commandStatusAndDetail(cmdNew3.getId()));
            assertEquals("pending configuration install must stay pending after rollout cancel",
                    "pending|-", commandStatusAndDetail(cmdConfigPending));
            assertEquals("delivered|-", commandStatusAndDetail(manualNoCap.getId()));
            assertEquals("done|agent reports version 5.0.0", commandStatusAndDetail(cmdLegacy1));
            assertEquals("done|agent reports version 5.0.0", commandStatusAndDetail(cmdLegacy2));
            assertEquals(rDoneId, DB.scalar("SELECT id FROM agentRollout WHERE id = " + rDoneId));
        } finally {
            DB.migrate();
        }
    }

    @Test
    public void concurrentReplacementRolloutAndManualInstallSerializeWithAtomicCompletion()
            throws Exception {
        int tenant = DB.customer();
        devices(tenant, "rep-updated-pending", "rep-lost-cap", "rep-expired");
        DB.sql("UPDATE devices SET agentCapabilities = '{\"appManagement\":[\"silentInstall\"]}' "
                + "WHERE customerId = " + tenant);

        RolloutDAO rolloutDAO = DB.get(RolloutDAO.class);
        AgentCommandDAO commandDAO = DB.get(AgentCommandDAO.class);
        RolloutRequeuer requeuer = new RolloutRequeuer(rolloutDAO);

        AgentRollout r1 = insertRollout(rolloutDAO, tenant, "canary", 1000L, "1.2.3", 123);
        rolloutDAO.insertCanary(r1.getId(), "rep-updated-pending");
        rolloutDAO.insertCanary(r1.getId(), "rep-lost-cap");
        assertTrue(requeuer.enqueue(r1, "rep-updated-pending", 1100L));
        assertTrue(requeuer.enqueue(r1, "rep-lost-cap", 1100L));
        AgentCommand cmdUpdatedPending = commandDAO.listPending("rep-updated-pending").get(0);
        AgentCommand cmdLostCap = commandDAO.listPending("rep-lost-cap").get(0);
        String samePayload = cmdUpdatedPending.getPayload();
        String manualNewerPayload = installPayload("com.mdmesh.agent", 999);

        // Part A: Pause completeStage right after UPDATE agentRollout SET stage='done' and before locking devices /
        // recording version evidence / retiring pending rows. Simultaneously launch:
        //  1) a replacement rollout insert (blocked by uq_agentRollout_active until commit), AND
        //  2) a manual AgentCommandDAO.insertNewestInstall for rep-updated-pending (blocked by FOR SHARE OF agentRollout
        //     until commit so it cannot supersede r1's pending command before version evidence is recorded!).
        CountDownLatch insideCallback = new CountDownLatch(1);
        CountDownLatch releaseCallback = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Map<String, String> updatedDetails = Collections.singletonMap(
                    "rep-updated-pending", "agent reports version 1.2.3");
            Future<Boolean> completeFuture = pool.submit(() -> rolloutDAO.completeStage(
                    r1.getId(), tenant, "canary", samePayload, 1000L, 1500L, updatedDetails, () -> {
                        insideCallback.countDown();
                        try {
                            assertTrue(releaseCallback.await(15, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(e);
                        }
                    }));
            assertTrue("completeStage must enter pause point after stage='done'",
                    insideCallback.await(15, TimeUnit.SECONDS));

            Future<AgentRollout> replacementFuture = pool.submit(() ->
                    insertRollout(rolloutDAO, tenant, "canary", 1600L, "1.2.3", 123));
            DB.awaitLockWaits(1, replacementFuture);
            assertFalse("replacement rollout insert must wait for atomic completeStage commit",
                    replacementFuture.isDone());

            AgentCommand manualCmd = appInstall("rep-updated-pending", manualNewerPayload, 1650L);
            Future<Boolean> manualFuture = pool.submit(() -> commandDAO.insertNewestInstall(manualCmd));
            DB.awaitLockWaits(2, manualFuture);
            assertFalse("manual insertNewestInstall must wait for atomic completeStage commit",
                    manualFuture.isDone());

            releaseCallback.countDown();
            assertEquals(Boolean.TRUE, completeFuture.get(15, TimeUnit.SECONDS));
            assertEquals(Boolean.TRUE, manualFuture.get(15, TimeUnit.SECONDS));

            AgentRollout r2 = replacementFuture.get(15, TimeUnit.SECONDS);

            // Original rollout recorded version evidence (NOT superseded by manualCmd!) and retired its
            // capability-lost row; the manual command is queued cleanly as pending with rolloutId IS NULL.
            assertEquals("done|agent reports version 1.2.3", commandStatusAndDetail(cmdUpdatedPending.getId()));
            assertEquals("expired|rollout completed", commandStatusAndDetail(cmdLostCap.getId()));
            assertEquals("pending|-", commandStatusAndDetail(manualCmd.getId()));
            assertNull(manualCmd.getRolloutId());

            // Replacement rollout can enqueue for rep-lost-cap (whose pending row was retired).
            assertTrue(requeuer.enqueue(r2, "rep-lost-cap", 1700L));
            AgentCommand cmdR2 = commandDAO.listPending("rep-lost-cap").get(0);
            assertEquals(r2.getId(), cmdR2.getRolloutId());

            // Part B: Even when r2 already queued a newer command with the exact same payload on "rep-expired",
            // r2's row must not suppress version-confirmed completion for r1's own expired-after-delivery attempt.
            int r1Expired = DB.scalar("INSERT INTO agentCommand (deviceNumber, type, payload, requiresCapability, "
                    + "status, createdAt, deliveredAt, completedAt, rolloutId) VALUES ('rep-expired', 'app.install', '"
                    + samePayload + "', 'app.silentInstall', 'expired', 1100, 1150, 1200, " + r1.getId()
                    + ") RETURNING id");
            assertTrue(requeuer.enqueue(r2, "rep-expired", 1800L));
            AgentCommand r2Pending = commandDAO.listPending("rep-expired").get(0);
            assertTrue("r2 command must have higher id than r1's expired attempt", r2Pending.getId() > r1Expired);

            requeuer.completeInstalls(r1, "rep-expired", "1.2.3", 1900L);
            assertEquals("done|agent reports version 1.2.3", commandStatusAndDetail(r1Expired));
            assertEquals("pending|-", commandStatusAndDetail(r2Pending.getId()));
        } finally {
            releaseCallback.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    public void cancelActiveAndMoveStageToDoneRollBackAtomicallyWhenRetireFails() throws Exception {
        int tenantA = DB.customer();
        int tenantB = DB.customer();
        devices(tenantA, "atom-cancel");
        devices(tenantB, "atom-done-updated", "atom-done-pending");

        RolloutDAO rolloutDAO = DB.get(RolloutDAO.class);
        AgentCommandDAO commandDAO = DB.get(AgentCommandDAO.class);
        RolloutRequeuer requeuer = new RolloutRequeuer(rolloutDAO);

        AgentRollout rCancel = insertRollout(rolloutDAO, tenantA, "fleet", 1000L, "1.2.3", 123);
        AgentRollout rDone = insertRollout(rolloutDAO, tenantB, "canary", 1000L, "1.2.3", 123);
        assertTrue(requeuer.enqueue(rCancel, "atom-cancel", 1100L));
        assertTrue(requeuer.enqueue(rDone, "atom-done-updated", 1100L));
        assertTrue(requeuer.enqueue(rDone, "atom-done-pending", 1100L));
        AgentCommand cmdCancel = commandDAO.listPending("atom-cancel").get(0);
        AgentCommand cmdDoneUpdated = commandDAO.listPending("atom-done-updated").get(0);
        AgentCommand cmdDonePending = commandDAO.listPending("atom-done-pending").get(0);

        // Force retirePendingByRollout to fail on cmdCancel and cmdDonePending via a temporary CHECK constraint
        // (leaving cmdDoneUpdated free to transition to 'done' inside completeStage so we verify that write rolls back too).
        DB.sql("ALTER TABLE agentCommand ADD CONSTRAINT chk_test_fail_retire "
                + "CHECK (id NOT IN (" + cmdCancel.getId() + ", " + cmdDonePending.getId() + ") OR status <> 'expired')");
        try {
            try {
                rolloutDAO.cancelActive(rCancel.getId());
                fail("cancelActive must fail when retiring pending commands fails");
            } catch (RuntimeException expected) {
                // rolled back
            }
            assertStageAndUpdatedAt(DB.get(RolloutMapper.class), rCancel.getId(), "fleet", 1000L);
            assertEquals("pending|-", commandStatusAndDetail(cmdCancel.getId()));
            assertEquals(1, DB.scalar("SELECT count(*) FROM agentCommand WHERE id = " + cmdCancel.getId()
                    + " AND completedAt IS NULL"));

            try {
                requeuer.completeStage(rDone, "canary", Collections.singletonMap("atom-done-updated", "1.2.3"), 1500L);
                fail("completeStage must fail when retiring remaining pending commands fails");
            } catch (RuntimeException expected) {
                // rolled back
            }
            assertStageAndUpdatedAt(DB.get(RolloutMapper.class), rDone.getId(), "canary", 1000L);
            assertEquals("completed install must roll back together with stage='done'",
                    "pending|-", commandStatusAndDetail(cmdDoneUpdated.getId()));
            assertEquals("pending|-", commandStatusAndDetail(cmdDonePending.getId()));
            assertEquals(2, DB.scalar("SELECT count(*) FROM agentCommand WHERE id IN ("
                    + cmdDoneUpdated.getId() + ", " + cmdDonePending.getId() + ") AND completedAt IS NULL"));
        } finally {
            DB.sql("ALTER TABLE agentCommand DROP CONSTRAINT IF EXISTS chk_test_fail_retire");
        }

        // Once the fault is removed, both transitions succeed atomically.
        assertTrue(rolloutDAO.cancelActive(rCancel.getId()));
        assertEquals("cancelled", rolloutDAO.findById(rCancel.getId()).getStage());
        assertEquals("expired|rollout cancelled", commandStatusAndDetail(cmdCancel.getId()));

        assertTrue(requeuer.completeStage(rDone, "canary",
                Collections.singletonMap("atom-done-updated", "1.2.3"), 1500L));
        assertEquals("done", rolloutDAO.findById(rDone.getId()).getStage());
        assertEquals("done|agent reports version 1.2.3", commandStatusAndDetail(cmdDoneUpdated.getId()));
        assertEquals("expired|rollout completed", commandStatusAndDetail(cmdDonePending.getId()));
    }

    private static AgentRollout insertRollout(RolloutDAO dao, int customerId, String stage, long timestamp) {
        return insertRollout(dao, customerId, stage, timestamp, "1.2.3", 123);
    }

    private static AgentRollout insertRollout(RolloutDAO dao, int customerId, String stage, long timestamp,
                                              String targetVersion, int versionCode) {
        AgentRollout rollout = new AgentRollout();
        rollout.setCustomerId(customerId);
        rollout.setTargetVersion(targetVersion);
        rollout.setPackageName("com.mdmesh.agent");
        rollout.setApkUrl("https://mdm.example.test/update/agent.apk?v=" + versionCode);
        rollout.setApkSha256("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        rollout.setApkVersionCode(versionCode);
        rollout.setStage(stage);
        rollout.setCreatedAt(timestamp);
        rollout.setUpdatedAt(timestamp);
        dao.insertRollout(rollout);
        assertNotNull(rollout.getId());
        return rollout;
    }

    private static void devices(int customer, String... numbers) throws SQLException {
        int configuration = DB.configuration(customer, "rollout-cancel");
        for (String number : numbers) {
            DB.sql("INSERT INTO devices (number, customerId, configurationId) VALUES ('" + number + "', " + customer
                    + ", " + configuration + ")");
        }
    }

    private static int insertUntaggedInstall(String deviceNumber, String payload, long createdAt) throws SQLException {
        return insertPreMigrationInstall(deviceNumber, payload, "pending", createdAt, null);
    }

    private static int insertPreMigrationInstall(String deviceNumber, String payload, String status,
                                                 long createdAt, Long deliveredAt) throws SQLException {
        try (Connection c = DB.connect(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO agentCommand (deviceNumber, type, payload, requiresCapability, status, createdAt, deliveredAt) "
                        + "VALUES (?, 'app.install', ?, 'app.silentInstall', ?, ?, ?) RETURNING id")) {
            ps.setString(1, deviceNumber);
            ps.setString(2, payload);
            ps.setString(3, status);
            ps.setLong(4, createdAt);
            if (deliveredAt == null) {
                ps.setNull(5, java.sql.Types.BIGINT);
            } else {
                ps.setLong(5, deliveredAt);
            }
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }

    private static AgentCommand appInstall(String deviceNumber, String payload, long createdAt) {
        AgentCommand cmd = new AgentCommand();
        cmd.setDeviceNumber(deviceNumber);
        cmd.setType("app.install");
        cmd.setPayload(payload);
        cmd.setRequiresCapability("app.silentInstall");
        cmd.setStatus("pending");
        cmd.setCreatedAt(createdAt);
        return cmd;
    }

    private static String installPayload(String packageName, int versionCode) {
        return "{\"url\":\"https://mdm.example.test/files/" + packageName + "-" + versionCode + ".apk\","
                + "\"packageName\":\"" + packageName + "\",\"versionCode\":" + versionCode
                + ",\"sha256\":\"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef\","
                + "\"runAfterInstall\":false}";
    }

    private static String commandStatusAndDetail(int id) throws SQLException {
        return DB.text("SELECT status || '|' || COALESCE(detail, '-') FROM agentCommand WHERE id = " + id);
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
