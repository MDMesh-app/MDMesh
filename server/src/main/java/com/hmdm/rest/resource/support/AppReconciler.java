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
import com.hmdm.util.AgentCapabilityTokens;
import com.hmdm.util.AppReconcileDecision;
import com.hmdm.util.InstallIntegrity;
import com.hmdm.util.RolloutProgress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.Collections;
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
     * Explicit provenance predicate for server-managed configuration installs: {@code app.install} explicitly tagged
     * {@code configManaged = true} by {@link AppReconciler} outside any rollout ({@code rolloutId == null}). Manual
     * console installs, tagged rollout installs, and untagged historical {@code origin = 'server', rolloutId IS NULL}
     * rows stay independent under their legacy lifecycle.
     */
    public static boolean isManagedConfigInstall(AgentCommand cmd) {
        return cmd != null
                && InstallIntegrity.INSTALL_TYPE.equals(cmd.getType())
                && cmd.isConfigManaged()
                && cmd.getRolloutId() == null;
    }

    /** True when this reconciler is wired to live DAOs (false only for no-op test stand-ins). */
    public boolean supportsManagedDelivery() {
        return unsecureDAO != null && commandDAO != null && installer != null;
    }

    /**
     * Delivery-time revalidation + atomic claim/retirement for a pending configuration-managed {@code app.install},
     * holding {@code devices FOR SHARE} (reloading the current device assignment) and
     * {@code agentCommand FOR NO KEY UPDATE}. Ensures neither a concurrent device reassignment nor an in-place APK
     * version/URL/SHA-256 replacement can deliver a stale artifact.
     */
    public AgentCommand claimValidatedManagedInstall(Device device, AgentCommand stored, long now) {
        if (!isManagedConfigInstall(stored) || !supportsManagedDelivery()) {
            return commandDAO == null ? null : commandDAO.claimForDelivery(stored, now);
        }
        return commandDAO.claimManagedInstall(device, stored, now,
                AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL,
                (freshDevice, locked) -> {
                    if (freshDevice == null || freshDevice.getConfigurationId() == null) {
                        return AgentCommandDAO.ManagedInstallDeliveryDecision.RETIRE;
                    }
                    List<Application> desired;
                    try {
                        desired = installer.installableApps(freshDevice);
                    } catch (DeviceGoneException e) {
                        throw e;
                    } catch (Exception e) {
                        logger.warn("Managed app.install {} for {} held back: could not load configuration apps",
                                locked.getId(), freshDevice.getNumber(), e);
                        return AgentCommandDAO.ManagedInstallDeliveryDecision.HOLD;
                    }
                    ManagedInstallCheck check = checkDesiredApp(freshDevice, locked, desired, now);
                    if (check == ManagedInstallCheck.VALID) {
                        return AgentCommandDAO.ManagedInstallDeliveryDecision.CLAIM;
                    }
                    if (check == ManagedInstallCheck.HOLD) {
                        return AgentCommandDAO.ManagedInstallDeliveryDecision.HOLD;
                    }
                    return AgentCommandDAO.ManagedInstallDeliveryDecision.RETIRE;
                });
    }

    /**
     * Compares a pending managed install against the FULL freshly rebuilt desired install artifact identity
     * ({@code packageName}, {@code versionCode}, {@code url}, {@code sha256}, and split bundle {@code parts}).
     */
    ManagedInstallCheck checkDesiredApp(Device device, AgentCommand cmd, List<Application> desiredApps, long now) {
        if (cmd == null || cmd.getPayload() == null || desiredApps == null || desiredApps.isEmpty()) {
            return ManagedInstallCheck.STALE;
        }
        JsonNode pendingPayload;
        try {
            pendingPayload = MAPPER.readTree(cmd.getPayload());
        } catch (Exception e) {
            return ManagedInstallCheck.STALE;
        }
        String pkg = pendingPayload.path("packageName").asText(null);
        if (pkg == null || pkg.trim().isEmpty()) {
            return ManagedInstallCheck.STALE;
        }
        String targetPkg = pkg.trim();
        for (Application app : desiredApps) {
            if (app == null || app.getPkg() == null || !targetPkg.equals(app.getPkg().trim())) {
                continue;
            }
            AgentCommand freshCmd;
            try {
                freshCmd = installer.installCommand(device, app, now);
            } catch (InstallIntegrity.LookupFailedException e) {
                logger.warn("Managed app.install {} for {} held back: hash lookup failed",
                        cmd.getId(), device.getNumber(), e);
                return ManagedInstallCheck.HOLD;
            } catch (DeviceGoneException e) {
                throw e;
            } catch (Exception e) {
                logger.warn("Managed app.install {} for {} held back: could not rebuild desired install",
                        cmd.getId(), device.getNumber(), e);
                return ManagedInstallCheck.HOLD;
            }
            if (!"pending".equals(freshCmd.getStatus()) || freshCmd.getPayload() == null) {
                continue;
            }
            try {
                JsonNode desiredPayload = MAPPER.readTree(freshCmd.getPayload());
                if (pendingPayload.equals(desiredPayload)) {
                    return ManagedInstallCheck.VALID;
                }
            } catch (Exception e) {
                // malformed rebuilt payload: treat as non-matching
            }
        }
        return ManagedInstallCheck.STALE;
    }

    private static String packageNameOf(AgentCommand cmd) {
        if (cmd == null || cmd.getPayload() == null) {
            return null;
        }
        try {
            String pkg = MAPPER.readTree(cmd.getPayload()).path("packageName").asText(null);
            return pkg == null || pkg.trim().isEmpty() ? null : pkg.trim();
        } catch (Exception e) {
            return null;
        }
    }

    private Set<String> retireStalePendingManagedInstalls(Device device, List<Application> desiredApps, long now) {
        List<AgentCommand> pending = commandDAO.listPending(device.getNumber());
        if (pending == null || pending.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> retiredPackages = new HashSet<String>();
        for (AgentCommand cmd : pending) {
            if (isManagedConfigInstall(cmd)
                    && checkDesiredApp(device, cmd, desiredApps, now) == ManagedInstallCheck.STALE) {
                if (commandDAO.retirePending(device.getNumber(), cmd.getId(), now,
                        AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL)) {
                    logger.info("Retired stale pending managed app.install {} for {} (no longer matches configuration)",
                            cmd.getId(), device.getNumber());
                    String pkg = packageNameOf(cmd);
                    if (pkg != null) {
                        retiredPackages.add(pkg);
                    }
                }
            }
        }
        return retiredPackages;
    }

    private boolean hasPendingManagedInstall(String deviceNumber) {
        if (!commandDAO.hasPending(deviceNumber)) {
            return false;
        }
        List<AgentCommand> pending = commandDAO.listPending(deviceNumber);
        if (pending == null) {
            return false;
        }
        for (AgentCommand p : pending) {
            if (isManagedConfigInstall(p)) {
                return true;
            }
        }
        return false;
    }

    private int queueReplacementsForRetired(Device device, List<Application> desiredApps,
                                            Set<String> retiredPackages, long now) {
        if (retiredPackages.isEmpty()) {
            return 0;
        }
        AppReconcileDecision.History history = AppReconcileDecision.History.of(
                commandDAO.listLatestAppCommands(device.getNumber(), HISTORY_LIMIT));
        int queued = 0;
        for (Application app : desiredApps) {
            String pkg = app.getPkg().trim();
            if (!retiredPackages.contains(pkg)) {
                continue;
            }
            AppReconcileDecision.State state = AppReconcileDecision.decide(pkg, app.getVersionCode(), history, now);
            if (state == AppReconcileDecision.State.QUEUE) {
                AgentCommand cmd = installer.installCommand(device, app, now);
                cmd.setConfigManaged(true);
                if (!"pending".equals(cmd.getStatus())) {
                    commandDAO.insert(cmd);
                    continue;
                }
                if (rolloutDAO.insertIfNotInFlight(cmd)) {
                    queued++;
                }
            }
        }
        return queued;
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
            if (current.equals(appsRevision)) {
                // Steady state stays cheap (zero app/history queries) unless a pending managed install exists whose
                // underlying APK URL/SHA-256 may have been edited in place on the same applicationVersion row.
                if (!hasPendingManagedInstall(number)) return 0;
                List<Application> desiredApps = installer.installableApps(device);
                Set<String> retired = retireStalePendingManagedInstalls(device, desiredApps, now);
                return queueReplacementsForRetired(device, desiredApps, retired, now);
            }
            // The versions this change added. A device with no set stored for its configuration (new, or moved here)
            // has its whole set decided: what it already installed or has in flight is in its history.
            Set<Integer> added = new HashSet<Integer>(ids);
            if (cfgId.equals(AppReconcileDecision.configurationId(appsRevision))) {
                added.removeAll(AppReconcileDecision.versionIds(appsRevision));
            }
            if (added.isEmpty()) {
                // Only removals (or in-place artifact changes): retire any stale pending managed installs first.
                int queued = 0;
                if (hasPendingManagedInstall(number)) {
                    List<Application> desiredApps = installer.installableApps(device);
                    Set<String> retired = retireStalePendingManagedInstalls(device, desiredApps, now);
                    queued = queueReplacementsForRetired(device, desiredApps, retired, now);
                }
                if (queued == 0) {
                    commandDAO.updateAppsRevision(number, current);
                }
                return queued;
            }
            List<Application> desiredApps = installer.installableApps(device);
            // Retire stale pending managed installs BEFORE acquiring replacement slots so a replaced version or
            // in-place URL/SHA-256 change frees the one-open-install slot immediately.
            Set<String> retiredPackages = retireStalePendingManagedInstalls(device, desiredApps, now);
            AppReconcileDecision.History history = AppReconcileDecision.History.of(
                    commandDAO.listLatestAppCommands(number, HISTORY_LIMIT));
            boolean settled = true;
            int queued = 0;
            for (Application app : desiredApps) {
                String pkg = app.getPkg().trim();
                if (!added.contains(app.getUsedVersionId()) && !retiredPackages.contains(pkg)) continue;
                AppReconcileDecision.State state = AppReconcileDecision.decide(pkg,
                        app.getVersionCode(), history, now);
                if (state == AppReconcileDecision.State.QUEUE) {
                    AgentCommand cmd = installer.installCommand(device, app, now);
                    cmd.setConfigManaged(true);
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
