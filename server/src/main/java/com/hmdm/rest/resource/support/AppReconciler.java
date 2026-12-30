/*
 * MDMesh agent-v1: installs a configuration's apps on its devices at check-in.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 */

package com.hmdm.rest.resource.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.persistence.DeviceGoneException;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.RolloutDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Device;
import com.hmdm.security.Actor;
import com.hmdm.util.AgentCapabilityTokens;
import com.hmdm.util.AppReconcileDecision;
import com.hmdm.util.InstallIntegrity;
import com.hmdm.util.RolloutProgress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps a device's apps in line with its configuration's install set. Called from every check-in, next to
 * {@link ConfigReconciler}: when the set differs from the one stored for the device ({@code device_state.appsRevision}),
 * each version it added that the device still needs ({@link AppReconcileDecision}, from its install history) gets an
 * {@code app.install} that rides this response. One path for every way the set changes: a configuration saved
 * with a new app or version, Deploy's "Add to a configuration", the device moved to another configuration, and a
 * missed wake (the next regular check-in). Saves and moves still wake the devices, so it happens in seconds.
 *
 * <p>The steady state is one plain select (the set's version ids): the new set is stored once every app it added is
 * installed or given up on, and until then each check-in looks again, so a failed install is retried with backoff.
 * The update that added the column stored each enrolled device's set then, so it sends no installs to the fleet; apps
 * already in a configuration before it are left as they are (Install config apps re-sends them). A device with no set
 * stored (a new device, on its first check-in) or one stored for another configuration (moved) has its whole set
 * decided; its history holds what the old configuration or Install config apps installed, so nothing is sent
 * twice.</p>
 */
@Singleton
public class AppReconciler {
    private static final Logger logger = LoggerFactory.getLogger(AppReconciler.class);

    /** Install history read per reconcile: an install older than this is queued again, and the agent skips it. */
    static final int HISTORY_LIMIT = 500;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Claim-time validation result for a pending server-managed configuration {@code app.install}. */
    public enum ManagedInstallCheck {
        /** Not a managed configuration install, or still matches the device's current configuration. */
        VALID,
        /** No longer desired (removed from configuration, replaced by another version, or device unassigned). */
        STALE,
        /** Transient lookup failure: hold pending for a later check-in instead of retiring. */
        HOLD
    }

    /**
     * Explicit provenance predicate for server-managed configuration installs: {@code app.install} queued by the
     * server ({@code origin = 'server'}) outside any rollout ({@code rolloutId == null}). Manual console installs
     * ({@code origin = 'user'/'support'}) and rollout installs ({@code rolloutId != null}) stay independent.
     */
    public static boolean isManagedConfigInstall(AgentCommand cmd) {
        return cmd != null
                && InstallIntegrity.INSTALL_TYPE.equals(cmd.getType())
                && Actor.SERVER.equals(cmd.getOrigin())
                && cmd.getRolloutId() == null;
    }

    /**
     * Revalidate a pending {@code app.install} right before claim so an app removed or replaced while the device was
     * offline/scheduled is retired instead of delivered. Caches the device's installable apps in
     * {@code cachedDesiredApps[0]} across commands in one check-in.
     */
    public ManagedInstallCheck validateManagedInstallForDelivery(Device device, AgentCommand cmd,
                                                                 List<Application>[] cachedDesiredApps) {
        if (!isManagedConfigInstall(cmd)) {
            return ManagedInstallCheck.VALID;
        }
        if (unsecureDAO == null || installer == null) {
            return ManagedInstallCheck.VALID;
        }
        if (device == null || device.getConfigurationId() == null) {
            return ManagedInstallCheck.STALE;
        }
        List<Application> desired = cachedDesiredApps == null ? null : cachedDesiredApps[0];
        if (desired == null) {
            try {
                desired = installer.installableApps(device);
                if (cachedDesiredApps != null) {
                    cachedDesiredApps[0] = desired;
                }
            } catch (DeviceGoneException e) {
                throw e;
            } catch (Exception e) {
                logger.warn("Managed app.install {} for {} held back: could not load configuration apps",
                        cmd.getId(), device.getNumber(), e);
                return ManagedInstallCheck.HOLD;
            }
        }
        return matchesDesiredApp(cmd, desired) ? ManagedInstallCheck.VALID : ManagedInstallCheck.STALE;
    }

    static boolean matchesDesiredApp(AgentCommand cmd, List<Application> desiredApps) {
        if (cmd == null || cmd.getPayload() == null || desiredApps == null || desiredApps.isEmpty()) {
            return false;
        }
        JsonNode payload;
        try {
            payload = MAPPER.readTree(cmd.getPayload());
        } catch (Exception e) {
            return false;
        }
        String pkg = payload.path("packageName").asText(null);
        if (pkg == null || pkg.trim().isEmpty()) {
            return false;
        }
        String targetPkg = pkg.trim();
        int versionCode = payload.path("versionCode").asInt(0);
        for (Application app : desiredApps) {
            if (app == null || app.getPkg() == null) continue;
            if (!targetPkg.equals(app.getPkg().trim())) continue;
            if (versionCode <= 0 || app.getVersionCode() == versionCode) {
                return true;
            }
        }
        return false;
    }

    private void retireStalePendingManagedInstalls(Device device, List<Application> desiredApps, long now) {
        List<AgentCommand> pending = commandDAO.listPending(device.getNumber());
        if (pending == null || pending.isEmpty()) {
            return;
        }
        for (AgentCommand cmd : pending) {
            if (isManagedConfigInstall(cmd) && !matchesDesiredApp(cmd, desiredApps)) {
                if (commandDAO.retirePending(device.getNumber(), cmd.getId(), now,
                        AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL)) {
                    logger.info("Retired stale pending managed app.install {} for {} (no longer in configuration)",
                            cmd.getId(), device.getNumber());
                }
            }
        }
    }

    private final UnsecureDAO unsecureDAO;
    private final AgentCommandDAO commandDAO;
    private final RolloutDAO rolloutDAO;
    private final ConfigAppInstaller installer;

    @Inject
    public AppReconciler(UnsecureDAO unsecureDAO, AgentCommandDAO commandDAO, RolloutDAO rolloutDAO,
                         ConfigAppInstaller installer) {
        this.unsecureDAO = unsecureDAO;
        this.commandDAO = commandDAO;
        this.rolloutDAO = rolloutDAO;
        this.installer = installer;
    }

    /**
     * @param appsRevision the revision stored for the device (null = none: decide its whole set)
     * @return how many app.install were queued
     * @throws com.hmdm.persistence.DeviceGoneException the device was deleted meanwhile; nothing else is thrown
     */
    public int reconcile(Device device, Set<String> deviceTokens, String appsRevision, long now) {
        try {
            // An agent that can't install silently pays nothing, and is never sent an install.
            if (!AgentCapabilityTokens.isAllowed(RolloutProgress.INSTALL_CAPABILITY, deviceTokens)) return 0;
            if (device == null || device.getConfigurationId() == null) return 0;
            String number = device.getNumber();
            Integer cfgId = device.getConfigurationId();
            List<Integer> ids = unsecureDAO.getConfigurationInstallVersionIds(cfgId);
            String current = AppReconcileDecision.revision(cfgId, ids);
            if (current.equals(appsRevision)) return 0;
            // The versions this change added. A device with no set stored for its configuration (new, or moved here)
            // has its whole set decided: what it already installed or has in flight is in its history.
            Set<Integer> added = new HashSet<Integer>(ids);
            if (cfgId.equals(AppReconcileDecision.configurationId(appsRevision))) {
                added.removeAll(AppReconcileDecision.versionIds(appsRevision));
            }
            if (added.isEmpty()) {
                // Only removals: retire any stale pending managed installs before advancing appsRevision.
                List<AgentCommand> pending = commandDAO.listPending(number);
                boolean hasPendingManaged = false;
                if (pending != null) {
                    for (AgentCommand p : pending) {
                        if (isManagedConfigInstall(p)) {
                            hasPendingManaged = true;
                            break;
                        }
                    }
                }
                if (hasPendingManaged) {
                    retireStalePendingManagedInstalls(device, installer.installableApps(device), now);
                }
                commandDAO.updateAppsRevision(number, current);
                return 0;
            }
            List<Application> desiredApps = installer.installableApps(device);
            // Retire stale pending managed installs first so a replaced version frees the one-open-install slot.
            retireStalePendingManagedInstalls(device, desiredApps, now);
            AppReconcileDecision.History history = AppReconcileDecision.History.of(
                    commandDAO.listLatestAppCommands(number, HISTORY_LIMIT));
            boolean settled = true;
            int queued = 0;
            for (Application app : desiredApps) {
                if (!added.contains(app.getUsedVersionId())) continue;
                AppReconcileDecision.State state = AppReconcileDecision.decide(app.getPkg().trim(),
                        app.getVersionCode(), history, now);
                if (state == AppReconcileDecision.State.QUEUE) {
                    AgentCommand cmd = installer.installCommand(device, app, now);
                    if (!"pending".equals(cmd.getStatus())) {
                        // No SHA-256 or no APK for the CPU: recorded failed, never sent, and not tried again
                        // (AppReconcileDecision).
                        commandDAO.insert(cmd);
                        continue;
                    }
                    if (rolloutDAO.insertIfNotInFlight(cmd)) queued++;
                    settled = false;
                } else if (!AppReconcileDecision.settled(state)) {
                    settled = false;
                }
            }
            // Stored only if the set is still the one decided: a save in between is looked at next time.
            if (settled && current.equals(AppReconcileDecision.revision(cfgId,
                    unsecureDAO.getConfigurationInstallVersionIds(cfgId)))) {
                commandDAO.updateAppsRevision(number, current);
            }
            if (queued > 0) {
                logger.info("Configuration apps for {}: {} app.install queued (configuration {})", number, queued,
                        cfgId);
            }
            return queued;
        } catch (DeviceGoneException e) {
            throw e; // the device was deleted meanwhile: its caller answers as for an unknown device
        } catch (Exception e) {
            // A broken configuration fails on EVERY check-in of every device on it: WARN at most once
            // per minute per configuration id, DEBUG otherwise.
            Integer cfgId = device == null ? null : device.getConfigurationId();
            String number = device == null ? "?" : device.getNumber();
            if (shouldWarn(cfgId == null ? Integer.valueOf(-1) : cfgId, System.currentTimeMillis())) {
                logger.warn("app reconcile skipped for {} (configuration {})", number, cfgId, e);
            } else {
                logger.debug("app reconcile skipped for {} (configuration {})", number, cfgId, e);
            }
            return 0;
        }
    }

    static final long WARN_INTERVAL_MS = 60_000L;
    private final ConcurrentHashMap<Integer, Long> lastWarnAt = new ConcurrentHashMap<Integer, Long>();

    /** True when no WARN was logged for this configuration in the last {@link #WARN_INTERVAL_MS}. */
    boolean shouldWarn(Integer configurationId, long now) {
        Long prev = lastWarnAt.get(configurationId);
        if (prev != null && now - prev < WARN_INTERVAL_MS) return false;
        if (prev == null) return lastWarnAt.putIfAbsent(configurationId, now) == null;
        return lastWarnAt.replace(configurationId, prev, now);
    }
}
