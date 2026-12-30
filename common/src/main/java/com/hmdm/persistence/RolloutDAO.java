/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.AgentRollout;
import com.hmdm.persistence.domain.RolloutDeviceRow;
import com.hmdm.persistence.mapper.RolloutMapper;
import com.hmdm.security.Actor;
import com.hmdm.util.RolloutProgress;
import org.mybatis.guice.transactional.Transactional;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** DAO for staged agent-APK rollouts. Thin wrapper over {@link RolloutMapper}. */
@Singleton
public class RolloutDAO {

    /** The detail a rollout's undelivered app.install gets when the rollout is cancelled before pickup. */
    public static final String ROLLOUT_CANCELLED = "rollout cancelled";

    /** The detail a rollout's undelivered app.install gets when the rollout finishes before pickup. */
    public static final String ROLLOUT_COMPLETED = "rollout completed";

    private final RolloutMapper mapper;

    @Inject
    public RolloutDAO(RolloutMapper mapper) {
        this.mapper = mapper;
    }

    public void insertRollout(AgentRollout rollout) {
        mapper.insertRollout(rollout);
    }

    /** Locks {@code agentRollout} (FOR SHARE) then {@code devices} (FOR KEY SHARE) in the same order as
     *  {@link #insertIfNotInFlight} and skips numbers deleted or recreated under another customer meanwhile.
     *  @throws DeviceGoneException the device was deleted meanwhile (after the lock check) */
    @Transactional
    public void insertCanary(int rolloutId, String deviceNumber) {
        Integer rolloutCustomerId = mapper.lockRolloutCustomerShare(rolloutId);
        if (rolloutCustomerId == null) {
            return;
        }
        Integer deviceCustomerId = mapper.lockDeviceCustomerKeyShare(deviceNumber);
        if (!rolloutCustomerId.equals(deviceCustomerId)) {
            return;
        }
        DeviceGoneException.guard(deviceNumber, () -> mapper.insertCanary(rolloutId, deviceNumber));
    }

    public AgentRollout findActiveByCustomer(int customerId) {
        return mapper.findActiveByCustomer(customerId);
    }

    public AgentRollout findById(int id) {
        return mapper.findById(id);
    }

    /** Moves the rollout from {@code from} to {@code done}, locks all updated devices belonging to {@code customerId}
     *  upfront in deterministic {@code ORDER BY number} order, records version-confirmed completion for those devices
     *  before retiring remaining pending rows, and then atomically retires any still-pending commands owned by the
     *  rollout as {@link #ROLLOUT_COMPLETED}. Holding the {@code customers} (FOR KEY SHARE) and {@code agentRollout}
     *  (FOR NO KEY UPDATE) locks until all steps commit prevents any replacement rollout or manual install from
     *  interleaving between completion evidence and pending-row retirement, while strictly preserving the
     *  {@code customers -> agentRollout -> devices -> agentCommand} lock order with zero lock alternation.
     *  @return false when the rollout was no longer in {@code from} (another request moved or cancelled it first). */
    @Transactional
    public boolean completeStage(int id, int customerId, String from, String installPayload, long since,
                                 long now, Map<String, String> updatedDetails) {
        return completeStage(id, Integer.valueOf(customerId), from, installPayload, since, now, updatedDetails, null);
    }

    @Transactional
    boolean completeStage(int id, Integer expectedCustomerId, String from, String installPayload, long since,
                          long now, Map<String, String> updatedDetails, Runnable afterStageMove) {
        Integer customerId = mapper.lockRolloutCustomerKeyShare(id);
        if (expectedCustomerId != null && customerId != null && !expectedCustomerId.equals(customerId)) {
            return false;
        }
        if (mapper.moveStage(id, from, "done", now) == 0) {
            return false;
        }
        if (afterStageMove != null) {
            afterStageMove.run();
        }
        if (customerId != null && updatedDetails != null && !updatedDetails.isEmpty()) {
            String[] numbers = updatedDetails.keySet().toArray(new String[0]);
            List<String> locked = mapper.lockCustomerDevicesKeyShare(customerId, numbers);
            for (String deviceNumber : locked) {
                String detail = updatedDetails.get(deviceNumber);
                if (detail != null) {
                    mapper.completeOpenInstalls(id, customerId, deviceNumber, installPayload, since, now, detail);
                }
            }
        }
        mapper.retirePendingByRollout(id, now, ROLLOUT_COMPLETED);
        return true;
    }

    /** Moves the rollout from {@code from} to {@code to}. When entering a terminal stage ({@code done} or
     *  {@code cancelled}), locks the rollout's {@code customers} row (FOR KEY SHARE) first — matching the global
     *  {@code customers -> agentRollout -> devices -> agentCommand} lock order so bulk retirement never deadlocks with
     *  {@code DELETE FROM customers} — and atomically retires any still-pending commands owned by the rollout in the
     *  same transaction. Already-delivered, done, failed, untagged and unrelated commands stay untouched.
     *  @return false when the rollout was no longer in {@code from} (another request moved it first). */
    @Transactional
    public boolean moveStage(int id, String from, String to) {
        if ("done".equals(to)) {
            return completeStage(id, null, from, null, 0L, System.currentTimeMillis(), Collections.emptyMap(), null);
        }
        String retiredDetail = retiredDetailForStage(to);
        if (retiredDetail != null) {
            mapper.lockRolloutCustomerKeyShare(id);
        }
        long now = System.currentTimeMillis();
        if (mapper.moveStage(id, from, to, now) == 0) {
            return false;
        }
        if (retiredDetail != null) {
            mapper.retirePendingByRollout(id, now, retiredDetail);
        }
        return true;
    }

    private static String retiredDetailForStage(String stage) {
        if ("done".equals(stage)) {
            return ROLLOUT_COMPLETED;
        }
        if ("cancelled".equals(stage)) {
            return ROLLOUT_CANCELLED;
        }
        return null;
    }

    /** Cancels the rollout while it is still running and atomically retires its still-pending commands in one
     *  transaction. Locks the rollout's {@code customers} row (FOR KEY SHARE) first so bulk retirement serializes with
     *  {@code DELETE FROM customers} without deadlocking. Already-delivered installs, pre-migration untagged rows
     *  ({@code rolloutId IS NULL}) and unrelated manual/configuration installs stay untouched.
     *  @return false when the rollout had already finished or been cancelled. */
    @Transactional
    public boolean cancelActive(int id) {
        mapper.lockRolloutCustomerKeyShare(id);
        long now = System.currentTimeMillis();
        if (mapper.cancelActive(id, now) == 0) {
            return false;
        }
        mapper.retirePendingByRollout(id, now, ROLLOUT_CANCELLED);
        return true;
    }

    public List<String> listCanaryNumbers(int rolloutId) {
        return mapper.listCanaryNumbers(rolloutId);
    }

    public List<RolloutDeviceRow> listCustomerDevices(int customerId) {
        return mapper.listCustomerDevices(customerId);
    }

    /** Device numbers in this customer with an in-flight (pending/delivered) app.install of {@code packageName}. */
    public Set<String> listPendingInstallNumbers(int customerId, String packageName) {
        return RolloutProgress.inFlightFor(packageName, mapper.listInFlightInstalls(customerId));
    }

    public RolloutDeviceRow findDeviceRow(String deviceNumber) {
        return mapper.findDeviceRow(deviceNumber);
    }

    public boolean isCanary(int rolloutId, String deviceNumber) {
        return mapper.isCanary(rolloutId, deviceNumber);
    }

    /** Queues {@code cmd} unless the same command, or an install of the same app, is already in flight for the
     *  device ({@link com.hmdm.persistence.mapper.RolloutMapper#insertIfNotInFlight}), recording who is acting
     *  ({@link Actor#current}). Locks {@code devices} (FOR SHARE) — after {@code agentRollout} (FOR SHARE) when
     *  {@code cmd.getRolloutId()} is set, strictly matching the global {@code agentRollout -> devices -> agentCommand}
     *  lock order — so concurrent rollout cancellation/completion AND concurrent schedule activation serialize cleanly
     *  with this insert, and a device number deleted and reused under another customer is rejected rather than
     *  receiving a cross-tenant command. @return true when queued.
     *  @throws DeviceGoneException the device was deleted meanwhile */
    @Transactional
    public boolean insertIfNotInFlight(AgentCommand cmd) {
        cmd.recordActor(Actor.current());
        if (cmd.getRolloutId() != null) {
            Integer rolloutCustomerId = mapper.lockActiveRolloutCustomerShare(cmd.getRolloutId());
            if (rolloutCustomerId == null) {
                return false;
            }
            Integer deviceCustomerId = mapper.lockDeviceCustomerShare(cmd.getDeviceNumber());
            if (deviceCustomerId == null) {
                throw new DeviceGoneException(cmd.getDeviceNumber(), null);
            }
            if (!rolloutCustomerId.equals(deviceCustomerId)) {
                return false;
            }
        } else if (cmd.getDeviceNumber() != null) {
            if (mapper.lockDeviceCustomerShare(cmd.getDeviceNumber()) == null) {
                throw new DeviceGoneException(cmd.getDeviceNumber(), null);
            }
        }
        assignPendingExpiresAt(cmd);
        return DeviceGoneException.guard(cmd.getDeviceNumber(), () -> mapper.insertIfNotInFlight(cmd)) > 0;
    }

    /**
     * Queues a configuration-reconciler {@code app.install} command with hardcoded {@code configManaged = TRUE} and
     * {@code rolloutId = NULL}, deduplicated by the one-open-install index. Locks {@code devices} (FOR SHARE) so
     * concurrent schedule activation serializes cleanly with {@code pendingExpiresAt} computation. Exclusively for
     * {@code AppReconciler}.
     */
    @Transactional
    public boolean insertConfigManagedInstallIfNotInFlight(AgentCommand cmd) {
        if (mapper == null) {
            return insertIfNotInFlight(cmd);
        }
        if (!"app.install".equals(cmd.getType()) || cmd.getRolloutId() != null) {
            throw new IllegalArgumentException("config-managed install requires type=app.install and rolloutId=null");
        }
        cmd.recordActor(Actor.current());
        if (cmd.getDeviceNumber() != null && mapper.lockDeviceCustomerShare(cmd.getDeviceNumber()) == null) {
            throw new DeviceGoneException(cmd.getDeviceNumber(), null);
        }
        assignPendingExpiresAt(cmd);
        return DeviceGoneException.guard(cmd.getDeviceNumber(),
                () -> mapper.insertConfigManagedInstallIfNotInFlight(cmd)) > 0;
    }

    private void assignPendingExpiresAt(AgentCommand cmd) {
        if (!"pending".equals(cmd.getStatus())
                || cmd.getCreatedAt() == null
                || cmd.getPendingExpiresAt() != null) {
            return;
        }
        boolean scheduled = false;
        if (!AgentCommandDAO.isShortLivedPendingType(cmd.getType()) && mapper != null && cmd.getDeviceNumber() != null) {
            RolloutDeviceRow row = mapper.findDeviceRow(cmd.getDeviceNumber());
            if (row != null) {
                scheduled = AgentCommandDAO.hasConfirmedSchedule(
                        row.getQuietFrom(), row.getQuietUntil(), row.getCapabilitiesJson(),
                        row.getStateUpdatedAt(), row.getScheduleRevokedAt());
            }
        }
        cmd.setPendingExpiresAt(cmd.getCreatedAt() + AgentCommandDAO.pendingTtlMillis(cmd.getType(), scheduled));
    }

    /** The device's app.install commands created at or after {@code since}, newest first. */
    public List<AgentCommand> listInstallsSince(String deviceNumber, long since) {
        return mapper.listInstallsSince(deviceNumber, since);
    }

    /** Ends the device's open {@code app.install} tagged with {@code rolloutId} and this {@code payload}, created at
     *  or after {@code since}, as 'done' with {@code detail} ({@link RolloutMapper#completeOpenInstalls}). Untagged
     *  pre-migration rows ({@code rolloutId IS NULL}) and unrelated manual/configuration installs are never touched.
     *  Locks {@code devices} (FOR KEY SHARE) first and verifies {@code devices.customerId == customerId} so a delayed
     *  completion after device-number deletion and cross-tenant reuse never touches another tenant's command.
     *  @return how many were ended. */
    @Transactional
    public int completeOpenInstalls(int rolloutId, int customerId, String deviceNumber, String payload,
                                    long since, long now, String detail) {
        Integer deviceCustomerId = mapper.lockDeviceCustomerKeyShare(deviceNumber);
        if (!Integer.valueOf(customerId).equals(deviceCustomerId)) {
            return 0;
        }
        return mapper.completeOpenInstalls(rolloutId, customerId, deviceNumber, payload, since, now, detail);
    }
}
