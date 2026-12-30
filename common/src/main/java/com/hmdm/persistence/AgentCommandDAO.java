/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.DeviceEvent;
import com.hmdm.persistence.domain.DeviceState;
import com.hmdm.persistence.domain.DeviceSyncRow;
import com.hmdm.persistence.mapper.AgentCommandMapper;
import com.hmdm.persistence.mapper.AgentDeviceMapper;
import com.hmdm.persistence.mapper.DeviceEventMapper;
import com.hmdm.persistence.mapper.DeviceStateMapper;
import com.hmdm.security.Actor;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.mybatis.guice.transactional.Transactional;

/**
 * <p>DAO for the opaque agent v1 command queue and the device capability column. The server never
 * interprets command {@code type}/{@code payload}; this DAO only stores and forwards them.</p>
 */
@Singleton
public class AgentCommandDAO {

    /** The event type whose row comes with kiosk-return evidence (see {@link #recordKioskReturn}). */
    public static final String KIOSK_RETURN = "kioskReturn";

    private final AgentCommandMapper mapper;
    private final AgentDeviceMapper deviceMapper;
    private final DeviceStateMapper stateMapper;
    private final DeviceEventMapper eventMapper;

    @Inject
    public AgentCommandDAO(AgentCommandMapper mapper, AgentDeviceMapper deviceMapper,
                          DeviceStateMapper stateMapper, DeviceEventMapper eventMapper) {
        this.mapper = mapper;
        this.deviceMapper = deviceMapper;
        this.stateMapper = stateMapper;
        this.eventMapper = eventMapper;
    }

    /** Records who is acting ({@link Actor#current}) on {@code command}.
     *  @throws DeviceGoneException the device was deleted meanwhile (as for every history write here) */
    @Transactional
    public void insert(AgentCommand command) {
        command.recordActor(Actor.current());
        DeviceGoneException.guard(command.getDeviceNumber(), () -> mapper.insert(command));
    }

    /** The reason an open app.install ends with when a newer install of the same app replaces it. */
    public static final String SUPERSEDED_INSTALL = "superseded by a newer install of this app";
    static final Set<String> ONE_OPEN_INSTALL = Collections.singleton("agentcommand_one_open_app_install");

    /**
     * Queues {@code command}, a pending app.install a person asked for, as the device's one open install of its app:
     * the newest wins, so one still open there (an older version, or one whose result was lost) ends first as
     * {@link #SUPERSEDED_INSTALL}.
     *
     * @return false when a check-in, a rollout or another console install queued an install of the app in between
     * (of two sent at once, the one that commits first): that one is open instead
     * @throws DeviceGoneException the device was deleted meanwhile
     */
    public boolean insertNewestInstall(AgentCommand command) {
        try {
            replaceOpenInstall(command);
            return true;
        } catch (RuntimeException e) {
            if (!SqlErrors.violates(e, SqlErrors.UNIQUE_VIOLATION, ONE_OPEN_INSTALL)) throw e;
            return false;
        }
    }

    /** {@link #insertNewestInstall}'s writes, in one transaction so an insert that fails leaves the open install as
     *  it was. Callers use insertNewestInstall, which reads the refusal. Any active rollout for the device's customer
     *  is locked first (FOR SHARE OF agentRollout), then the device's row (FOR KEY SHARE, as the insert's foreign key
     *  check would), then the open install's: this matches the global {@code customers -> agentRollout -> devices ->
     *  agentCommand} lock order so neither device/customer deletion nor atomic rollout completion can deadlock or
     *  interleave. */
    @Transactional
    public void replaceOpenInstall(AgentCommand command) {
        mapper.lockActiveRolloutForDeviceShare(command.getDeviceNumber());
        if (deviceMapper.lockDeviceKeyShare(command.getDeviceNumber()) == null) {
            throw new DeviceGoneException(command.getDeviceNumber(), null);
        }
        mapper.supersedeOpenInstall(command.getDeviceNumber(), command.getPayload(), command.getCreatedAt(),
                SUPERSEDED_INSTALL);
        insert(command);
    }

    public List<AgentCommand> listPending(String deviceNumber) {
        return mapper.listPending(deviceNumber);
    }

    /** True if the device has any pending command: the same rows as {@link #listPending}, but only checks existence. */
    public boolean hasPending(String deviceNumber) {
        return mapper.hasPending(deviceNumber);
    }

    /**
     * Record a result status + detail + the completion timestamp (epoch millis). Ownership-scoped:
     * the row is only touched when it belongs to {@code deviceNumber}, and a genuinely terminal
     * done/failed/unsupported is never overwritten (device-reported results DO overwrite 'expired').
     */
    public void markResultWithTime(String deviceNumber, Integer commandId, String status,
                                   String detail, Long completedAt) {
        mapper.markResultWithTime(deviceNumber, commandId, status, detail, completedAt);
    }

    /**
     * The server refuses a command it has not handed out: 'failed' with {@code reason}. True when it was still pending
     * and is now failed; false when a concurrent check-in delivered it (or something else ended it) first.
     */
    public boolean failPending(String deviceNumber, Integer commandId, String reason, Long completedAt) {
        return mapper.failPending(deviceNumber, commandId, reason, completedAt) == 1;
    }

    /**
     * Atomically claim a pending command for delivery. Returns the row as this caller claimed it (its payload as stored
     * at the claim), or null when another caller claimed it first.
     */
    public AgentCommand claimForDelivery(Integer commandId, Long deliveredAt) {
        return mapper.claimForDelivery(commandId, deliveredAt);
    }

    /**
     * Atomically claim a command for delivery and advance kiosk ordering only once the command is handed to the
     * device. A queued command has not changed device state yet: a buffered on-device kioskReturn sent in the same
     * check-in must remain evidence for the prior generation.
     *
     * <p>A command that moves the kiosk generation locks its device's row first (FOR KEY SHARE, as the state row's
     * foreign key check would), then the command's row: a device delete takes them in the same order (the device, then
     * its commands by cascade), so the two can't deadlock. A delete in progress is waited for.</p>
     *
     * @return the row as claimed (see {@link #claimForDelivery(Integer, Long)}), or null when another caller claimed it
     * @throws DeviceGoneException the device was deleted meanwhile
     */
    @Transactional
    public AgentCommand claimForDelivery(AgentCommand command, Long deliveredAt) {
        if (command.getRolloutId() != null && mapper.lockActiveRolloutShare(command.getRolloutId()) == null) {
            return null;
        }
        if (changesKiosk(command.getType()) && deviceMapper.lockDeviceKeyShare(command.getDeviceNumber()) == null) {
            throw new DeviceGoneException(command.getDeviceNumber(), null);
        }
        AgentCommand claimed = claimForDelivery(command.getId(), deliveredAt);
        if (claimed != null && changesKiosk(command.getType())) {
            DeviceGoneException.guard(command.getDeviceNumber(),
                    () -> stateMapper.advanceKioskGeneration(command.getDeviceNumber(), deliveredAt, command.getId()));
        }
        return claimed;
    }

    /**
     * Lazy TTL expiry. Pending commands age out {@code pendingTtlMillis} after creation;
     * delivered ones get their own {@code deliveredTtlMillis} leash from delivery time (the
     * device already holds them — see the mapper note). One the agent never reported the capability for
     * ({@code deviceTokens}, as the delivery gate reads them) says which capability that was.
     */
    public void expireStale(String deviceNumber, long pendingTtlMillis, long deliveredTtlMillis,
                            Set<String> deviceTokens) {
        long now = System.currentTimeMillis();
        mapper.expireStale(deviceNumber, now - pendingTtlMillis, now - deliveredTtlMillis, now,
                deviceTokens.toArray(new String[0]), MISSING_CAPABILITY_DETAIL);
    }

    /** Default lazy expiry for undelivered pending commands (60 min). */
    public static final long DEFAULT_PENDING_TTL_MS = 60L * 60L * 1000L;

    /** Default lazy expiry for delivered commands still awaiting a device result (6 h). */
    public static final long DEFAULT_DELIVERED_TTL_MS = 6L * 60L * 60L * 1000L;

    /** The detail of a command that expired because the device's agent doesn't report what it requires. */
    public static final String MISSING_CAPABILITY_DETAIL = "not delivered: the device's agent doesn't report ";

    /**
     * End the device's delivered commands of {@code type} handed out before {@code deliveredBefore} as 'expired' with
     * {@code detail}. Returns how many were ended.
     */
    public int abandonDelivered(String deviceNumber, String type, long deliveredBefore, long now, String detail) {
        return mapper.abandonDelivered(deviceNumber, type, deliveredBefore, now, detail);
    }

    /** Command lifecycle history for a device, newest first, created at/after {@code since}. */
    public List<AgentCommand> listHistory(String deviceNumber, long since, int limit) {
        return mapper.listHistory(deviceNumber, since, limit);
    }

    /** Upsert the latest device-state snapshot. */
    public void upsertState(DeviceState state) {
        DeviceGoneException.guard(state.getDeviceNumber(), () -> stateMapper.upsert(state));
    }

    /** Current device-state snapshot, or null if none reported yet. */
    public DeviceState getState(String deviceNumber) {
        return stateMapper.findByDeviceNumber(deviceNumber);
    }

    /** Baseline the agent version for config resync (see ConfigReconciler). */
    public void updateConfigAgentVersion(String deviceNumber, String version) {
        stateMapper.updateConfigAgentVersion(deviceNumber, version);
    }

    /** Record the configuration install set the device's apps were reconciled to (see AppReconciler). */
    public void updateAppsRevision(String deviceNumber, String revision) {
        stateMapper.updateAppsRevision(deviceNumber, revision);
    }

    /** A command was acked done: a config.apply records the agent version; a configured kiosk.enter, the return. */
    public void recordDone(String deviceNumber, Integer commandId) {
        stateMapper.recordConfigApplyDone(deviceNumber, commandId);
        stateMapper.recordConfiguredKioskDone(deviceNumber, commandId);
    }

    /** Insert one agent lifecycle event. */
    public void insertEvent(String deviceNumber, String type, Long ts, String detail) {
        DeviceEvent e = new DeviceEvent();
        e.setDeviceNumber(deviceNumber);
        e.setType(type);
        e.setTs(ts);
        e.setDetail(detail);
        DeviceGoneException.guard(deviceNumber, () -> eventMapper.insert(e));
    }

    /**
     * Stores a check-in's events, in order, all or none: one multi-row INSERT and, when a {@code kioskReturn} is among
     * them, its kiosk-return evidence ({@link #recordKioskReturn}'s second statement, which only depends on the
     * current kiosk generation, so once covers any number of them). One transaction, so one commit for the batch, not
     * one per event. On any error nothing is stored.
     *
     * @throws DeviceGoneException the device was deleted meanwhile
     */
    @Transactional
    public void insertEvents(String deviceNumber, List<DeviceEvent> events) {
        if (events.isEmpty()) {
            return;
        }
        DeviceGoneException.guard(deviceNumber, () -> eventMapper.insertAll(deviceNumber, events));
        if (events.stream().anyMatch(e -> KIOSK_RETURN.equals(e.getType()))) {
            DeviceGoneException.guard(deviceNumber,
                    () -> stateMapper.recordKioskReturn(deviceNumber, System.currentTimeMillis()));
        }
    }

    /** Store the audit event and durable current-generation evidence together. */
    @Transactional
    public void recordKioskReturn(String deviceNumber, Long deviceTs, String detail) {
        insertEvent(deviceNumber, KIOSK_RETURN, deviceTs, detail);
        DeviceGoneException.guard(deviceNumber,
                () -> stateMapper.recordKioskReturn(deviceNumber, System.currentTimeMillis()));
    }

    private static boolean changesKiosk(String type) {
        return "kiosk.enter".equals(type) || "kiosk.exit".equals(type) || "config.apply".equals(type);
    }

    /** Event timeline for a device, newest first, at/after {@code since}. */
    public List<DeviceEvent> listEvents(String deviceNumber, long since, int limit) {
        return eventMapper.list(deviceNumber, since, limit);
    }

    public AgentCommand findByDeviceAndId(String deviceNumber, Integer commandId) {
        return mapper.findByDeviceAndId(deviceNumber, commandId);
    }

    public void updateDeviceCapabilities(String deviceNumber, String capabilitiesJson) {
        deviceMapper.updateDeviceCapabilities(deviceNumber, capabilitiesJson);
    }

    public String getDeviceCapabilities(String deviceNumber) {
        return deviceMapper.getDeviceCapabilities(deviceNumber);
    }

    public void updateHardwareId(String deviceNumber, String hardwareId) {
        deviceMapper.updateHardwareId(deviceNumber, hardwareId);
    }

    /** The customer's devices the user may see, enrolled since {@code since}, newest first, at most {@code limit}. */
    public List<com.hmdm.persistence.domain.Device> listEnrolledSince(int customerId, int userId, boolean superAdmin,
                                                                      long since, int limit) {
        return deviceMapper.listEnrolledSince(customerId, userId, superAdmin, since, limit);
    }

    public String getDeviceSecretHash(String deviceNumber) {
        return deviceMapper.getDeviceSecretHash(deviceNumber);
    }

    /**
     * Stamp the device's last-seen time at an authenticated check-in (drives the admin UI's online/offline state). The
     * device has its credentials then, so this also closes its enrollment's retry window.
     */
    public void touchLastUpdate(String deviceNumber) {
        deviceMapper.markCheckedIn(deviceNumber, System.currentTimeMillis());
    }

    /** Mark the device wiped (the console's "Wiped") at {@code at}: the delivery time of the wipe just sent. */
    public void markWiped(String deviceNumber, long at) {
        deviceMapper.markWiped(deviceNumber, at);
    }

    /** Unmark a wiped device whose device.wipe {@code commandId} just came back failed or unsupported. */
    public boolean clearWipedForCommand(String deviceNumber, Integer commandId) {
        return deviceMapper.clearWipedForCommand(deviceNumber, commandId) > 0;
    }

    /** Unmark a device marked wiped before {@code cutoff}: it is still checking in. */
    public boolean clearWipedBefore(String deviceNumber, long cutoff) {
        return deviceMapper.clearWipedBefore(deviceNumber, cutoff) > 0;
    }

    /** Persist the reported Android version into infojson so the device list can show it. */
    public void updateAndroidVersion(String deviceNumber, String androidVersion) {
        deviceMapper.updateAndroidVersion(deviceNumber, androidVersion);
    }

    /**
     * Append a location fix to the device's trail, skipping it if it isn't newer than the last
     * stored fix — passive last-known reporting returns the same fix until the OS refreshes it, so
     * de-duping on capturedAt keeps the trail meaningful without a distance calc. The dedupe lives
     * inside the INSERT itself (single statement), so concurrent check-ins can't double-insert.
     */
    public void recordLocation(com.hmdm.persistence.domain.DeviceLocation location) {
        location.setRecordedAt(System.currentTimeMillis());
        DeviceGoneException.guard(location.getDeviceNumber(), () -> deviceMapper.insertLocation(location));
    }

    public java.util.List<com.hmdm.persistence.domain.DeviceLocation> listLocations(
            String deviceNumber, long since, int limit) {
        return deviceMapper.listLocations(deviceNumber, since, limit);
    }

    /** True if a pending or delivered command of {@code type} is already queued for the device. */
    public boolean hasOpenOfType(String deviceNumber, String type) {
        return mapper.countOpenOfType(deviceNumber, type) > 0;
    }

    /**
     * Give the device's command of {@code type} that is still pending (not yet delivered) this {@code payload}. True
     * when one had another payload and now has this one.
     */
    public boolean refreshPending(String deviceNumber, String type, String payload) {
        return mapper.refreshPending(deviceNumber, type, payload) > 0;
    }

    /** The most recently created command of {@code type} for the device, or null if none exists. */
    public AgentCommand findLatestOfType(String deviceNumber, String type) {
        return mapper.findLatestOfType(deviceNumber, type);
    }

    /** The device's {@code limit} most recently created commands of {@code type}, newest first. */
    public List<AgentCommand> listLatestOfType(String deviceNumber, String type, int limit) {
        return mapper.listLatestOfType(deviceNumber, type, limit);
    }

    /** The device's {@code limit} most recently created app.install and app.uninstall commands, newest first. */
    public List<AgentCommand> listLatestAppCommands(String deviceNumber, int limit) {
        return mapper.listLatestAppCommands(deviceNumber, limit);
    }

    /** Device numbers currently assigned to a configuration. */
    public List<String> listDeviceNumbersByConfigurationId(int configurationId) {
        return deviceMapper.listDeviceNumbersByConfigurationId(configurationId);
    }

    /** One row per device of the customer with its configuration + last applied revision. */
    public List<DeviceSyncRow> listDevicesForSync(int customerId) {
        return deviceMapper.listDevicesForSync(customerId);
    }
}
