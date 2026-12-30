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

import java.util.List;
import java.util.Set;

/** DAO for staged agent-APK rollouts. Thin wrapper over {@link RolloutMapper}. */
@Singleton
public class RolloutDAO {

    /** The detail a rollout's undelivered app.install gets when the rollout is cancelled before pickup. */
    public static final String ROLLOUT_CANCELLED = "rollout cancelled";

    private final RolloutMapper mapper;

    @Inject
    public RolloutDAO(RolloutMapper mapper) {
        this.mapper = mapper;
    }

    public void insertRollout(AgentRollout rollout) {
        mapper.insertRollout(rollout);
    }

    /** @throws DeviceGoneException the device was deleted meanwhile (after the statement's EXISTS check) */
    public void insertCanary(int rolloutId, String deviceNumber) {
        DeviceGoneException.guard(deviceNumber, () -> mapper.insertCanary(rolloutId, deviceNumber));
    }

    public AgentRollout findActiveByCustomer(int customerId) {
        return mapper.findActiveByCustomer(customerId);
    }

    public AgentRollout findById(int id) {
        return mapper.findById(id);
    }

    /** @return false when the rollout was no longer in {@code from} (another request moved it first). */
    public boolean moveStage(int id, String from, String to) {
        return mapper.moveStage(id, from, to, System.currentTimeMillis()) > 0;
    }

    /** Cancels the rollout while it is still running and atomically retires its still-pending commands in one
     *  transaction. Already-delivered installs, pre-migration untagged rows ({@code rolloutId IS NULL}) and unrelated
     *  manual/configuration installs stay untouched.
     *  @return false when the rollout had already finished or been cancelled. */
    @Transactional
    public boolean cancelActive(int id) {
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
     *  ({@link Actor#current}). When {@code cmd.getRolloutId()} is set, locks the rollout row in SHARE mode first so
     *  a concurrent {@link #cancelActive} either waits for this insert (and then retires it) or cancels first (and this
     *  insert inserts nothing). @return true when queued.
     *  @throws DeviceGoneException the device was deleted meanwhile */
    @Transactional
    public boolean insertIfNotInFlight(AgentCommand cmd) {
        cmd.recordActor(Actor.current());
        if (cmd.getRolloutId() != null && mapper.lockActiveRolloutShare(cmd.getRolloutId()) == null) {
            return false;
        }
        return DeviceGoneException.guard(cmd.getDeviceNumber(), () -> mapper.insertIfNotInFlight(cmd)) > 0;
    }

    /** The device's app.install commands created at or after {@code since}, newest first. */
    public List<AgentCommand> listInstallsSince(String deviceNumber, long since) {
        return mapper.listInstallsSince(deviceNumber, since);
    }

    /** Ends the device's open {@code app.install} with this {@code payload} created at or after {@code since} as 'done'
     *  with {@code detail}, and the newest one if it expired after delivery without a reason
     *  ({@link RolloutMapper#completeOpenInstalls}). @return how many were ended. */
    public int completeOpenInstalls(String deviceNumber, String payload, long since, long now, String detail) {
        return mapper.completeOpenInstalls(deviceNumber, payload, since, now, detail);
    }
}
