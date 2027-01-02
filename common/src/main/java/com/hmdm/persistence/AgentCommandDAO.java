/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceEvent;
import com.hmdm.persistence.domain.DeviceLocation;
import com.hmdm.persistence.domain.DeviceState;
import com.hmdm.persistence.domain.DeviceSyncRow;
import com.hmdm.persistence.mapper.AgentCommandMapper;
import com.hmdm.persistence.mapper.AgentDeviceMapper;
import com.hmdm.persistence.mapper.DeviceEventMapper;
import com.hmdm.persistence.mapper.DeviceStateMapper;
import com.hmdm.security.Actor;
import com.hmdm.util.AgentCapabilityTokens;
import com.hmdm.util.AgentTelemetrySanitizer;
import com.hmdm.util.DesiredConfigBuilder;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import org.mybatis.guice.transactional.Transactional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * <p>DAO for the opaque agent v1 command queue and the device capability column. The server never
 * interprets command {@code type}/{@code payload}; this DAO only stores and forwards them.</p>
 */
@Singleton
public class AgentCommandDAO {

    private static final Logger log = LoggerFactory.getLogger(AgentCommandDAO.class);

    /** How far ahead of the server's clock a stored report may be stamped and still order the next ones. */
    static final long CLOCK_SKEW_TOLERANCE_MS = 60_000L;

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

    /** Outcome of {@link #applyCheckInSnapshot}: effective capability tokens and validated schedule state. */
    public static final class CheckInSnapshotResult {
        private final Set<String> deviceTokens;
        private final boolean scheduleCapable;
        private final boolean applied;
        private final boolean olderReport;
        private final boolean closedWindowCheckIn;
        private final boolean scheduleActivated;
        private final boolean quietAccepted;

        public CheckInSnapshotResult(Set<String> deviceTokens, boolean scheduleCapable, boolean applied,
                                     boolean olderReport, boolean closedWindowCheckIn, boolean scheduleActivated,
                                     boolean quietAccepted) {
            this.deviceTokens = deviceTokens == null ? Collections.emptySet() : deviceTokens;
            this.scheduleCapable = scheduleCapable;
            this.applied = applied;
            this.olderReport = olderReport;
            this.closedWindowCheckIn = closedWindowCheckIn;
            this.scheduleActivated = scheduleActivated;
            this.quietAccepted = quietAccepted;
        }

        public Set<String> getDeviceTokens() { return deviceTokens; }
        public boolean isScheduleCapable() { return scheduleCapable; }
        public boolean isApplied() { return applied; }
        public boolean isOlderReport() { return olderReport; }
        public boolean isClosedWindowCheckIn() { return closedWindowCheckIn; }
        public boolean isScheduleActivated() { return scheduleActivated; }
        public boolean isQuietAccepted() { return quietAccepted; }
    }

    /** Decision returned by a locked {@code config.apply} delivery-time validator. */
    public static final class FreshConfigDecision {
        public enum Action { CLAIM, RETIRE, HOLD }
        public final Action action;
        public final String payload;
        public final String agentVersion;
        public final String retireDetail;

        private FreshConfigDecision(Action action, String payload, String agentVersion, String retireDetail) {
            this.action = action;
            this.payload = payload;
            this.agentVersion = agentVersion;
            this.retireDetail = retireDetail;
        }

        public static FreshConfigDecision claim(String payload, String agentVersion) {
            return new FreshConfigDecision(Action.CLAIM, payload, agentVersion, null);
        }

        public static FreshConfigDecision retire(String detail) {
            return new FreshConfigDecision(Action.RETIRE, null, null, detail);
        }

        public static FreshConfigDecision hold() {
            return new FreshConfigDecision(Action.HOLD, null, null, null);
        }
    }

    /** Decision returned by a locked managed {@code app.install} delivery-time validator. */
    public static final class ManagedInstallDeliveryDecision {
        public enum Action { CLAIM, RETIRE, HOLD, REPLACE_AND_CLAIM }

        public final Action action;
        public final AgentCommand replacement;

        private ManagedInstallDeliveryDecision(Action action, AgentCommand replacement) {
            this.action = action;
            this.replacement = replacement;
        }

        public static ManagedInstallDeliveryDecision claim() {
            return new ManagedInstallDeliveryDecision(Action.CLAIM, null);
        }

        public static ManagedInstallDeliveryDecision retire() {
            return new ManagedInstallDeliveryDecision(Action.RETIRE, null);
        }

        public static ManagedInstallDeliveryDecision hold() {
            return new ManagedInstallDeliveryDecision(Action.HOLD, null);
        }

        public static ManagedInstallDeliveryDecision replaceAndClaim(AgentCommand replacement) {
            if (replacement == null) {
                throw new IllegalArgumentException("replacement required for REPLACE_AND_CLAIM");
            }
            return new ManagedInstallDeliveryDecision(Action.REPLACE_AND_CLAIM, replacement);
        }
    }

    /** Records who is acting ({@link Actor#current}), locks {@code devices} (FOR SHARE) to serialize against
     *  concurrent schedule activation, and fixes {@code pendingExpiresAt} on {@code command}.
     *  @throws DeviceGoneException the device was deleted meanwhile (as for every history write here) */
    @Transactional
    public void insert(AgentCommand command) {
        command.recordActor(Actor.current());
        if (deviceMapper != null && command.getDeviceNumber() != null) {
            if (deviceMapper.lockDeviceShare(command.getDeviceNumber()) == null) {
                throw new DeviceGoneException(command.getDeviceNumber(), null);
            }
        }
        assignPendingExpiresAt(command);
        DeviceGoneException.guard(command.getDeviceNumber(), () -> mapper.insert(command));
    }

    private void assignPendingExpiresAt(AgentCommand command) {
        if (!"pending".equals(command.getStatus())
                || command.getCreatedAt() == null
                || command.getPendingExpiresAt() != null) {
            return;
        }
        boolean scheduled = !isShortLivedPendingType(command.getType())
                && hasConfirmedScheduleForDevice(command.getDeviceNumber());
        command.setPendingExpiresAt(command.getCreatedAt() + pendingTtlMillis(command.getType(), scheduled));
    }

    private boolean hasConfirmedScheduleForDevice(String deviceNumber) {
        if (deviceNumber == null || stateMapper == null || deviceMapper == null) {
            return false;
        }
        DeviceState state = getState(deviceNumber);
        return hasConfirmedSchedule(state, getDeviceCapabilities(deviceNumber),
                deviceMapper.getScheduleRevokedAt(deviceNumber));
    }

    /**
     * Atomically retires an obsolete pending configuration-managed {@code app.install} command and inserts its freshly
     * built replacement in ONE transaction holding {@code devices FOR SHARE} then {@code agentCommand FOR NO KEY
     * UPDATE}. The replacement MUST be built before calling this method so a transient lookup failure never retires
     * the obsolete row. If inserting the replacement fails, the retirement rolls back too. Exclusively for
     * {@code AppReconciler}.
     *
     * @return true when a pending replacement was queued (false when obsolete was already gone/delivered or
     *         replacement was recorded as permanently failed)
     */
    @Transactional
    public boolean replacePendingConfigManagedInstall(String deviceNumber, Integer obsoleteCommandId,
                                                      AgentCommand replacement, long now, String staleDetail) {
        if (mapper == null || deviceMapper == null) {
            if (!retirePending(deviceNumber, obsoleteCommandId, now, staleDetail)) {
                return false;
            }
            insert(replacement);
            return "pending".equals(replacement.getStatus());
        }
        if (deviceMapper.lockDeviceShare(deviceNumber) == null) {
            throw new DeviceGoneException(deviceNumber, null);
        }
        AgentCommand locked = mapper.lockPendingInstallForUpdate(deviceNumber, obsoleteCommandId);
        if (locked == null || !locked.isConfigManaged() || locked.getRolloutId() != null) {
            return false;
        }
        if (mapper.retirePending(deviceNumber, obsoleteCommandId, now, staleDetail) != 1) {
            return false;
        }
        replacement.recordActor(Actor.current());
        if (!"pending".equals(replacement.getStatus())) {
            DeviceGoneException.guard(deviceNumber, () -> mapper.insert(replacement));
            return false;
        }
        if (!"app.install".equals(replacement.getType()) || replacement.getRolloutId() != null) {
            throw new IllegalArgumentException("config-managed install requires type=app.install and rolloutId=null");
        }
        assignPendingExpiresAt(replacement);
        return DeviceGoneException.guard(deviceNumber,
                () -> mapper.insertConfigManagedInstallIfNotInFlight(replacement)) > 0;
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
     *  is locked first (FOR SHARE OF agentRollout), then the device's row (FOR SHARE, matching {@link #insert} with no
     *  lock upgrade), then the open install's: this matches the global {@code customers -> agentRollout -> devices ->
     *  agentCommand} lock order so neither device/customer deletion, atomic rollout completion, nor concurrent schedule
     *  activation can deadlock or interleave. */
    @Transactional
    public void replaceOpenInstall(AgentCommand command) {
        mapper.lockActiveRolloutForDeviceShare(command.getDeviceNumber());
        if (deviceMapper.lockDeviceShare(command.getDeviceNumber()) == null) {
            throw new DeviceGoneException(command.getDeviceNumber(), null);
        }
        mapper.supersedeOpenInstall(command.getDeviceNumber(), command.getPayload(), command.getCreatedAt(),
                SUPERSEDED_INSTALL);
        insert(command);
    }

    public List<AgentCommand> listPending(String deviceNumber) {
        if (mapper == null) {
            return Collections.emptyList();
        }
        return mapper.listPending(deviceNumber);
    }

    /** True if the device has any pending command: the same rows as {@link #listPending}, but only checks existence. */
    public boolean hasPending(String deviceNumber) {
        return mapper != null && mapper.hasPending(deviceNumber);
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
     * <p>Locks {@code agentRollout} (FOR SHARE when rollout-owned), then {@code devices} (FOR SHARE, serializing
     * against check-in state activation's {@code devices FOR NO KEY UPDATE} and device deletes while staying parallel
     * with other claims/enqueues), then the command row (and {@code device_state} when kiosk generation advances),
     * matching the global lock order so neither device deletes nor concurrent schedule activation can deadlock.</p>
     *
     * @return the row as claimed (see {@link #claimForDelivery(Integer, Long)}), or null when another caller claimed it
     * @throws DeviceGoneException the device was deleted meanwhile
     */
    @Transactional
    public AgentCommand claimForDelivery(AgentCommand command, Long deliveredAt) {
        if (command.getRolloutId() != null && mapper.lockActiveRolloutShare(command.getRolloutId()) == null) {
            return null;
        }
        if (deviceMapper != null && command.getDeviceNumber() != null
                && deviceMapper.lockDeviceShare(command.getDeviceNumber()) == null) {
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
     * Atomically applies a check-in's capabilities + {@code device_state} snapshot and, on a monotonic transition into
     * confirmed schedule activation, expires stale rows and extends live eligible pending commands once to 7 days — all
     * inside one transaction holding {@code devices FOR NO KEY UPDATE}.
     *
     * <p>Preserves the global lock order ({@code devices -> device_state / agentCommand (ORDER BY id ASC)}):
     * <ul>
     *   <li>Serializes against concurrent command enqueues ({@code devices FOR SHARE}), so a racing enqueue never sees
     *       unscheduled state and slips past activation extension.</li>
     *   <li>Rolls back capability and state writes if activation extension fails, so the next scheduled check-in
     *       recovers cleanly.</li>
     *   <li>Ties both capability updates and {@code device_state} upserts to the same monotonic {@code updatedAt}
     *       guard so an older non-capable report can never downgrade schedule retention while a newer snapshot stands,
     *       while a genuine newer capability downgrade (even without a {@code state} block) clears confirmed-schedule
     *       eligibility so a later reconfirmation triggers activation extension.</li>
     *   <li>Records the check-in's {@code location} (null for none) with the state it belongs to, so a check-in that
     *       was held up can't add its fix after a newer one.</li>
     * </ul>
     */
    @Transactional
    public CheckInSnapshotResult applyCheckInSnapshot(String deviceNumber, String capsJson, DeviceState stateRow,
                                                      long receivedAt, boolean quietValidCandidate,
                                                      boolean quietInSecZero, Long quietFromCandidate,
                                                      Long quietUntilCandidate, long pendingTtlMs,
                                                      long deliveredTtlMs, DeviceLocation location) {
        return applyCheckInSnapshot(deviceNumber, capsJson, stateRow, receivedAt, quietValidCandidate,
                quietInSecZero, quietFromCandidate, quietUntilCandidate, pendingTtlMs, deliveredTtlMs, location,
                null);
    }

    @Transactional
    public CheckInSnapshotResult applyCheckInSnapshot(String deviceNumber, String capsJson, DeviceState stateRow,
                                                      long receivedAt, boolean quietValidCandidate,
                                                      boolean quietInSecZero, Long quietFromCandidate,
                                                      Long quietUntilCandidate, long pendingTtlMs,
                                                      long deliveredTtlMs, DeviceLocation location,
                                                      Runnable beforeActivationExtension) {
        if (deviceMapper == null || stateMapper == null || mapper == null) {
            return applyCheckInSnapshotFallback(deviceNumber, capsJson, stateRow, receivedAt, quietValidCandidate,
                    quietInSecZero, quietFromCandidate, quietUntilCandidate, pendingTtlMs, deliveredTtlMs,
                    location, beforeActivationExtension);
        }
        if (deviceMapper.lockDeviceNoKeyUpdate(deviceNumber) == null) {
            throw new DeviceGoneException(deviceNumber, null);
        }
        rewindFutureReports(deviceNumber, receivedAt);
        DeviceState priorState = stateMapper.findByDeviceNumber(deviceNumber);
        Long priorStateTs = priorState == null ? null : priorState.getUpdatedAt();
        Long priorCapsTs = deviceMapper.getCapabilitiesUpdatedAt(deviceNumber);
        Long priorRevokedAt = deviceMapper.getScheduleRevokedAt(deviceNumber);
        String priorCaps = (priorState == null && priorCapsTs == null && capsJson != null)
                ? null : deviceMapper.getDeviceCapabilities(deviceNumber);
        boolean priorConfirmed = hasConfirmedSchedule(priorState, priorCaps, priorRevokedAt);

        boolean stateFreshAgainstState = priorStateTs == null || receivedAt >= priorStateTs;
        Long capWatermark = maxNullable(maxNullable(priorCapsTs, priorStateTs), priorRevokedAt);
        boolean capsNewerOrEqual = capWatermark == null || receivedAt >= capWatermark;
        boolean strictlyAfterRevocation = priorRevokedAt == null || receivedAt > priorRevokedAt;

        boolean capsAccepted = capsJson != null && capsNewerOrEqual;
        String effectiveCaps = capsAccepted ? capsJson : priorCaps;
        Set<String> effectiveTokens = AgentCapabilityTokens.flatten(effectiveCaps);
        boolean scheduleCapable = AgentCapabilityTokens.isAllowed(
                DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY, effectiveTokens);

        // Pre-revocation / same-ms-as-revocation or pre-watermark delayed stateful reports must never overwrite
        // device_state with stale schedule state, clear scheduleRevokedAt, or trigger activation.
        boolean stateApplied = stateRow != null && stateFreshAgainstState && capsNewerOrEqual && strictlyAfterRevocation;
        boolean quietAccepted = stateApplied && scheduleCapable && quietValidCandidate;

        Long newRevokedAt;
        if (quietAccepted) {
            newRevokedAt = null;
        } else if (capsAccepted && !scheduleCapable) {
            newRevokedAt = receivedAt;
        } else {
            newRevokedAt = priorRevokedAt;
        }

        if (capsAccepted) {
            deviceMapper.updateDeviceCapabilitiesAndSchedule(deviceNumber, capsJson, receivedAt, newRevokedAt);
        } else if (quietAccepted && priorRevokedAt != null) {
            deviceMapper.clearScheduleRevokedAt(deviceNumber);
        }

        if (stateApplied) {
            stateRow.setQuietFrom(quietAccepted ? quietFromCandidate : null);
            stateRow.setQuietUntil(quietAccepted ? quietUntilCandidate : null);
            DeviceGoneException.guard(deviceNumber, () -> stateMapper.upsert(stateRow));
            if (location != null) {
                recordLocation(location);
            }
        }

        // Schedule activation extension ONLY fires when a monotonically accepted check-in carries a fresh valid
        // schedule window in req.state alongside the device.connectivitySchedule capability; stateless capability-only
        // reports never extend pending commands.
        boolean scheduleActivated = stateApplied && quietAccepted && !priorConfirmed;
        if (scheduleActivated) {
            // Lock ALL open agentCommand rows for this device ONCE upfront in ascending id order so expireStale and
            // extendPendingForScheduleActivation never acquire row locks across two passes out of order.
            mapper.lockOpenCommandsForUpdate(deviceNumber);
            mapper.expireStale(deviceNumber, pendingTtlMs, receivedAt - deliveredTtlMs, receivedAt,
                    effectiveTokens.toArray(new String[0]), MISSING_CAPABILITY_DETAIL);
            if (beforeActivationExtension != null) {
                beforeActivationExtension.run();
            }
            mapper.extendPendingForScheduleActivation(deviceNumber, receivedAt, SCHEDULED_PENDING_TTL_MS);
        }

        boolean applied = stateRow != null ? stateApplied : capsAccepted;
        boolean olderReport = stateRow != null ? !stateApplied : (capsJson != null && !capsNewerOrEqual);
        boolean closedWindowCheckIn = quietAccepted && quietInSecZero;
        return new CheckInSnapshotResult(effectiveTokens, scheduleCapable, applied, olderReport,
                closedWindowCheckIn, scheduleActivated, quietAccepted);
    }

    /**
     * Reports are ordered by the server's own clock. One stamped later than that clock shows now came from a clock that
     * ran ahead and was corrected since, and every new check-in would count as older until the time caught up. Such
     * stamps are set to just before this check-in. Compared with the clock and not with {@code receivedAt}, so a
     * check-in that was held up still counts as older than the ones after it.
     */
    private void rewindFutureReports(String deviceNumber, long receivedAt) {
        DeviceState state = stateMapper.findByDeviceNumber(deviceNumber);
        Long last = maxNullable(state == null ? null : state.getUpdatedAt(),
                maxNullable(deviceMapper.getCapabilitiesUpdatedAt(deviceNumber),
                        deviceMapper.getScheduleRevokedAt(deviceNumber)));
        long latest = System.currentTimeMillis() + CLOCK_SKEW_TOLERANCE_MS;
        if (last == null || last <= latest) {
            return;
        }
        log.warn("Device {} has a report from {}, which is in the future: the server's clock ran ahead. Its new "
                + "reports count again", deviceNumber, Instant.ofEpochMilli(last));
        long before = receivedAt - 1;
        stateMapper.rewindUpdatedAt(deviceNumber, latest, before);
        deviceMapper.rewindReportTimes(deviceNumber, latest, before);
    }

    private static Long maxNullable(Long a, Long b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.max(a, b);
    }

    private CheckInSnapshotResult applyCheckInSnapshotFallback(String deviceNumber, String capsJson,
                                                               DeviceState stateRow, long receivedAt,
                                                               boolean quietValidCandidate, boolean quietInSecZero,
                                                               Long quietFromCandidate, Long quietUntilCandidate,
                                                               long pendingTtlMs, long deliveredTtlMs,
                                                               DeviceLocation location,
                                                               Runnable beforeActivationExtension) {
        DeviceState priorState = getState(deviceNumber);
        boolean newerOrEqual = priorState == null || priorState.getUpdatedAt() == null
                || receivedAt >= priorState.getUpdatedAt();
        String priorCaps = (priorState == null && capsJson != null) ? null : getDeviceCapabilities(deviceNumber);
        boolean priorConfirmed = hasConfirmedSchedule(priorState, priorCaps);

        String effectiveCaps = (capsJson != null && newerOrEqual) ? capsJson : priorCaps;
        if (capsJson != null && newerOrEqual) {
            updateDeviceCapabilities(deviceNumber, capsJson);
        }
        Set<String> effectiveTokens = AgentCapabilityTokens.flatten(effectiveCaps);
        boolean scheduleCapable = AgentCapabilityTokens.isAllowed(
                DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY, effectiveTokens);

        boolean quietAccepted = newerOrEqual && stateRow != null && scheduleCapable && quietValidCandidate;
        if (newerOrEqual && stateRow != null) {
            stateRow.setQuietFrom(quietAccepted ? quietFromCandidate : null);
            stateRow.setQuietUntil(quietAccepted ? quietUntilCandidate : null);
            upsertState(stateRow);
            if (location != null) {
                recordLocation(location);
            }
        }

        boolean scheduleActivated = newerOrEqual && stateRow != null && quietAccepted && !priorConfirmed;
        if (scheduleActivated) {
            expireStale(deviceNumber, pendingTtlMs, deliveredTtlMs, effectiveTokens, receivedAt);
            if (beforeActivationExtension != null) {
                beforeActivationExtension.run();
            }
            extendPendingForScheduleActivation(deviceNumber, receivedAt);
        }

        boolean closedWindowCheckIn = quietAccepted && quietInSecZero;
        return new CheckInSnapshotResult(effectiveTokens, scheduleCapable, newerOrEqual, !newerOrEqual,
                closedWindowCheckIn, scheduleActivated, quietAccepted);
    }

    /**
     * Delivery-time validation + atomic claim/retirement for a pending {@code config.apply} command inside one
     * transaction holding {@code devices FOR SHARE} (reloading the current device assignment) then
     * {@code agentCommand FOR NO KEY UPDATE}. Eliminates any window between validation and claim for a concurrent
     * {@code Retry apply} or device reassignment to deliver a stale or withdrawn configuration.
     */
    @Transactional
    public AgentCommand claimFreshConfigApply(Device fallbackDevice, AgentCommand candidate, long deliveredAt,
                                              BiFunction<Device, AgentCommand, FreshConfigDecision> validator) {
        if (mapper == null || deviceMapper == null) {
            FreshConfigDecision decision = validator.apply(fallbackDevice, candidate);
            if (decision == null || decision.action == FreshConfigDecision.Action.HOLD) {
                return null;
            }
            if (decision.action == FreshConfigDecision.Action.RETIRE) {
                retirePending(fallbackDevice.getNumber(), candidate.getId(), deliveredAt, decision.retireDetail);
                return null;
            }
            return claimConfigApplyForDelivery(candidate, decision.payload, decision.agentVersion, deliveredAt);
        }
        mapper.repeatableReadTransaction();
        String deviceNumber = candidate.getDeviceNumber();
        Device freshDevice = deviceMapper.lockDeviceShareAndLoad(deviceNumber);
        if (freshDevice == null) {
            throw new DeviceGoneException(deviceNumber, null);
        }
        AgentCommand locked = mapper.lockPendingConfigApplyForUpdate(deviceNumber, candidate.getId());
        if (locked == null) {
            return null;
        }
        Long expiresAt = effectivePendingExpiresAt(locked);
        if (expiresAt != null && expiresAt < deliveredAt) {
            return null;
        }
        FreshConfigDecision decision = validator.apply(freshDevice, locked);
        if (decision == null || decision.action == FreshConfigDecision.Action.HOLD) {
            return null;
        }
        if (decision.action == FreshConfigDecision.Action.RETIRE) {
            mapper.retirePending(deviceNumber, locked.getId(), deliveredAt, decision.retireDetail);
            return null;
        }
        AgentCommand claimed = mapper.claimConfigApplyForDelivery(
                locked.getId(), deviceNumber, decision.payload, decision.agentVersion, deliveredAt);
        if (claimed != null) {
            DeviceGoneException.guard(deviceNumber,
                    () -> stateMapper.advanceKioskGeneration(deviceNumber, deliveredAt, locked.getId()));
        }
        return claimed;
    }

    /**
     * Delivery-time validation + atomic claim/retirement for a pending configuration-managed {@code app.install} command
     * inside one transaction holding {@code devices FOR SHARE} (reloading the current device assignment) then
     * {@code agentCommand FOR NO KEY UPDATE}. Ensures neither a concurrent device reassignment nor a replaced/removed
     * APK can ever be delivered.
     */
    @Transactional
    public AgentCommand claimManagedInstall(Device fallbackDevice, AgentCommand candidate, long deliveredAt,
                                            String staleDetail,
                                            BiFunction<Device, AgentCommand, ManagedInstallDeliveryDecision> validator) {
        if (mapper == null || deviceMapper == null) {
            ManagedInstallDeliveryDecision decision = validator.apply(fallbackDevice, candidate);
            if (decision == null || decision.action == ManagedInstallDeliveryDecision.Action.HOLD) {
                return null;
            }
            if (decision.action == ManagedInstallDeliveryDecision.Action.RETIRE) {
                retirePending(fallbackDevice.getNumber(), candidate.getId(), deliveredAt, staleDetail);
                return null;
            }
            if (decision.action == ManagedInstallDeliveryDecision.Action.REPLACE_AND_CLAIM) {
                if (!retirePending(fallbackDevice.getNumber(), candidate.getId(), deliveredAt, staleDetail)) {
                    return null;
                }
                insert(decision.replacement);
                return "pending".equals(decision.replacement.getStatus())
                        ? claimForDelivery(decision.replacement, deliveredAt) : null;
            }
            return claimForDelivery(candidate, deliveredAt);
        }
        mapper.repeatableReadTransaction();
        String deviceNumber = candidate.getDeviceNumber();
        Device freshDevice = deviceMapper.lockDeviceShareAndLoad(deviceNumber);
        if (freshDevice == null) {
            throw new DeviceGoneException(deviceNumber, null);
        }
        AgentCommand locked = mapper.lockPendingInstallForUpdate(deviceNumber, candidate.getId());
        if (locked == null || !locked.isConfigManaged() || locked.getRolloutId() != null) {
            return null;
        }
        Long expiresAt = effectivePendingExpiresAt(locked);
        if (expiresAt != null && expiresAt < deliveredAt) {
            return null;
        }
        ManagedInstallDeliveryDecision decision = validator.apply(freshDevice, locked);
        if (decision == null || decision.action == ManagedInstallDeliveryDecision.Action.HOLD) {
            return null;
        }
        if (decision.action == ManagedInstallDeliveryDecision.Action.RETIRE) {
            mapper.retirePending(deviceNumber, locked.getId(), deliveredAt, staleDetail);
            return null;
        }
        if (decision.action == ManagedInstallDeliveryDecision.Action.REPLACE_AND_CLAIM) {
            if (mapper.retirePending(deviceNumber, locked.getId(), deliveredAt, staleDetail) != 1) {
                return null;
            }
            AgentCommand replacement = decision.replacement;
            replacement.recordActor(Actor.current());
            if (!"pending".equals(replacement.getStatus())) {
                DeviceGoneException.guard(deviceNumber, () -> mapper.insert(replacement));
                return null;
            }
            if (!"app.install".equals(replacement.getType()) || replacement.getRolloutId() != null) {
                throw new IllegalArgumentException(
                        "config-managed install requires type=app.install and rolloutId=null");
            }
            assignPendingExpiresAt(replacement);
            replacement.setDeliveredAt(deliveredAt);
            return DeviceGoneException.guard(deviceNumber,
                    () -> mapper.insertAndClaimConfigManagedInstallIfNotInFlight(replacement));
        }
        return mapper.claimForDelivery(locked.getId(), deliveredAt);
    }

    /**
     * Atomically refresh and claim a pending {@code config.apply} command for delivery, advancing kiosk ordering only
     * once claimed. Locks {@code devices} (FOR SHARE) before {@code agentCommand}, preserving the global lock order.
     */
    @Transactional
    public AgentCommand claimConfigApplyForDelivery(AgentCommand command, String payload, String agentVersion,
                                                    Long deliveredAt) {
        if (mapper == null) {
            command.setPayload(payload);
            command.setAgentVersion(agentVersion);
            return claimForDelivery(command, deliveredAt);
        }
        if (deviceMapper.lockDeviceShare(command.getDeviceNumber()) == null) {
            throw new DeviceGoneException(command.getDeviceNumber(), null);
        }
        AgentCommand claimed = mapper.claimConfigApplyForDelivery(
                command.getId(), command.getDeviceNumber(), payload, agentVersion, deliveredAt);
        if (claimed != null) {
            DeviceGoneException.guard(command.getDeviceNumber(),
                    () -> stateMapper.advanceKioskGeneration(command.getDeviceNumber(), deliveredAt, command.getId()));
        }
        return claimed;
    }

    /** Retire a still-pending command as 'expired' with {@code detail} before delivery. */
    public boolean retirePending(String deviceNumber, Integer commandId, Long completedAt, String detail) {
        if (mapper == null) {
            return false;
        }
        return mapper.retirePending(deviceNumber, commandId, completedAt, detail) == 1;
    }

    /** Retire all still-pending commands of {@code type} for {@code deviceNumber} as 'expired' with {@code detail}. */
    public int retirePendingOfType(String deviceNumber, String type, Long completedAt, String detail) {
        if (mapper == null) {
            return 0;
        }
        return mapper.retirePendingOfType(deviceNumber, type, completedAt, detail);
    }

    /**
     * Lazy TTL expiry using the wall clock. Pending commands age out at their fixed {@code pendingExpiresAt} deadline
     * (falling back to {@code createdAt + pendingTtlMillis} when NULL); delivered ones get {@code deliveredTtlMillis}
     * from delivery time.
     */
    public void expireStale(String deviceNumber, long pendingTtlMillis, long deliveredTtlMillis,
                            Set<String> deviceTokens) {
        long now = System.currentTimeMillis();
        mapper.expireStale(deviceNumber, pendingTtlMillis, now - deliveredTtlMillis, now,
                deviceTokens.toArray(new String[0]), MISSING_CAPABILITY_DETAIL);
    }

    /** Lazy TTL expiry using an explicit server timestamp {@code now} (epoch ms). */
    public void expireStale(String deviceNumber, long pendingTtlMillis, long deliveredTtlMillis,
                            Set<String> deviceTokens, long now) {
        if (mapper == null) {
            expireStale(deviceNumber, pendingTtlMillis, deliveredTtlMillis, deviceTokens);
            return;
        }
        mapper.expireStale(deviceNumber, pendingTtlMillis, now - deliveredTtlMillis, now,
                deviceTokens.toArray(new String[0]), MISSING_CAPABILITY_DETAIL);
    }

    /**
     * One-time schedule activation extension: extends still-live eligible pending commands once to
     * {@code createdAt + SCHEDULED_PENDING_TTL_MS} without reviving expired rows, extending legacy NULL rows,
     * extending exact-cutoff rows, or extending short-lived types.
     */
    public int extendPendingForScheduleActivation(String deviceNumber, long now) {
        if (mapper == null) {
            return 0;
        }
        return mapper.extendPendingForScheduleActivation(deviceNumber, now, SCHEDULED_PENDING_TTL_MS);
    }

    /** Default lazy expiry for undelivered pending commands (60 min). */
    public static final long DEFAULT_PENDING_TTL_MS = 60L * 60L * 1000L;

    /** Extended pending expiry for non-short-lived commands queued for a confirmed scheduled device (7 days). */
    public static final long SCHEDULED_PENDING_TTL_MS = 7L * 24L * 60L * 60L * 1000L;

    /** Command types that always stay on the 60-minute pending TTL even on scheduled devices. */
    public static final Set<String> SHORT_LIVED_PENDING_TYPES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "device.reboot", "device.ring", "device.ringStop", "device.alert")));

    /** True when {@code type} always uses the 60-minute pending TTL regardless of connectivity schedule. */
    public static boolean isShortLivedPendingType(String type) {
        return type != null && SHORT_LIVED_PENDING_TYPES.contains(type);
    }

    /** Pending TTL in ms for a command of {@code type} given whether the device has a confirmed active schedule. */
    public static long pendingTtlMillis(String type, boolean confirmedSchedule) {
        if (confirmedSchedule && !isShortLivedPendingType(type)) {
            return SCHEDULED_PENDING_TTL_MS;
        }
        return DEFAULT_PENDING_TTL_MS;
    }

    /**
     * True when {@code state} carries a valid schedule window ({@code quietFrom} and {@code quietUntil} with
     * {@code quietUntil > quietFrom}) and {@code capabilitiesJson} advertises {@code device.connectivitySchedule}.
     */
    public static boolean hasConfirmedSchedule(DeviceState state, String capabilitiesJson) {
        return hasConfirmedSchedule(state, capabilitiesJson, null);
    }

    /**
     * True when {@code state} carries a valid schedule window, schedule retention has not been revoked
     * ({@code scheduleRevokedAt == null}), and {@code capabilitiesJson} advertises {@code device.connectivitySchedule}.
     */
    public static boolean hasConfirmedSchedule(DeviceState state, String capabilitiesJson, Long scheduleRevokedAt) {
        return state != null && hasConfirmedSchedule(state.getQuietFrom(), state.getQuietUntil(),
                capabilitiesJson, scheduleRevokedAt);
    }

    /**
     * True when the device has reported a valid schedule window ({@code quietFrom} and {@code quietUntil} with
     * {@code quietUntil > quietFrom}) and its agent advertises {@code device.connectivitySchedule}.
     */
    public static boolean hasConfirmedSchedule(Long quietFrom, Long quietUntil, String capabilitiesJson) {
        return hasConfirmedSchedule(quietFrom, quietUntil, capabilitiesJson, (Long) null);
    }

    /**
     * True when schedule retention is not revoked ({@code scheduleRevokedAt == null}), the device has reported a valid
     * schedule window ({@code quietFrom} and {@code quietUntil} with {@code quietUntil > quietFrom}), and its agent
     * advertises {@code device.connectivitySchedule}. {@code scheduleRevokedAt != null} is unconditionally
     * authoritative regardless of timestamp equality with {@code device_state.updatedAt}.
     */
    public static boolean hasConfirmedSchedule(Long quietFrom, Long quietUntil, String capabilitiesJson,
                                               Long scheduleRevokedAt) {
        if (scheduleRevokedAt != null) {
            return false;
        }
        if (quietFrom == null || quietUntil == null || quietUntil <= quietFrom) {
            return false;
        }
        Set<String> tokens = AgentCapabilityTokens.flatten(capabilitiesJson);
        return AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY, tokens);
    }

    /** Compatibility overload: {@code scheduleRevokedAt != null} is unconditionally authoritative. */
    public static boolean hasConfirmedSchedule(Long quietFrom, Long quietUntil, String capabilitiesJson,
                                               Long stateUpdatedAt, Long scheduleRevokedAt) {
        return hasConfirmedSchedule(quietFrom, quietUntil, capabilitiesJson, scheduleRevokedAt);
    }

    /** Effective pending expiry deadline (epoch ms) for a command row, falling back to {@code createdAt + 60 min}. */
    public static Long effectivePendingExpiresAt(AgentCommand command) {
        if (command == null) {
            return null;
        }
        if (command.getPendingExpiresAt() != null) {
            return command.getPendingExpiresAt();
        }
        if (command.getCreatedAt() == null) {
            return null;
        }
        return command.getCreatedAt() + DEFAULT_PENDING_TTL_MS;
    }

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
        if (stateMapper == null) {
            return;
        }
        DeviceGoneException.guard(state.getDeviceNumber(), () -> stateMapper.upsert(state));
    }

    /** Current device-state snapshot, or null if none reported yet. */
    public DeviceState getState(String deviceNumber) {
        return stateMapper == null ? null : stateMapper.findByDeviceNumber(deviceNumber);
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
        if (deviceMapper == null) {
            return;
        }
        deviceMapper.updateDeviceCapabilities(deviceNumber, capabilitiesJson);
    }

    public String getDeviceCapabilities(String deviceNumber) {
        return deviceMapper == null ? null : deviceMapper.getDeviceCapabilities(deviceNumber);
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
     * inside the INSERT itself (single statement), and the device's row is locked, so concurrent check-ins can't
     * double-insert.
     *
     * <p>A stored fix from the future would refuse every new one until the time caught up. No clock that is right now
     * can have stamped it, a phone's may be {@link AgentTelemetrySanitizer#MAX_FUTURE_SKEW_MS} ahead, so it is set to
     * just before this fix, whose own time can be well before its check-in. Not when the phone's clock and the server's
     * disagree (a clamped fix): then the server's may be the wrong one, running behind, and the trail is right.</p>
     */
    @Transactional
    public void recordLocation(DeviceLocation location) {
        String deviceNumber = location.getDeviceNumber();
        if (deviceMapper.lockDeviceNoKeyUpdate(deviceNumber) == null) {
            throw new DeviceGoneException(deviceNumber, null);
        }
        long now = System.currentTimeMillis();
        int rewound = location.isCapturedAtClamped() ? 0 : deviceMapper.rewindLocations(deviceNumber,
                now + AgentTelemetrySanitizer.MAX_FUTURE_SKEW_MS, Math.min(now, location.getCapturedAt()) - 1);
        if (rewound > 0) {
            log.warn("Device {} had {} locations from the future: a clock ran ahead. Its new locations count again",
                    deviceNumber, rewound);
        }
        location.setRecordedAt(now);
        DeviceGoneException.guard(deviceNumber, () -> deviceMapper.insertLocation(location));
    }

    public List<DeviceLocation> listLocations(String deviceNumber, long since, int limit) {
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

    /** Update both payload and {@code agentVersion} baseline on a still-pending {@code config.apply}. */
    public boolean refreshPendingConfig(String deviceNumber, String payload, String agentVersion) {
        if (mapper == null) {
            return refreshPending(deviceNumber, DesiredConfigBuilder.COMMAND_TYPE, payload);
        }
        return mapper.refreshPendingConfig(deviceNumber, payload, agentVersion) > 0;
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
