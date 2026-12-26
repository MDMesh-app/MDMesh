/*
 * MDMesh agent-v1: queues a device's configuration apps for installation.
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
import com.hmdm.notification.AgentWakeHub;
import com.hmdm.rest.json.InstallPayloadBuilder;
import com.hmdm.persistence.DeviceGoneException;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationVersion;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceState;
import com.hmdm.util.DesiredConfigBuilder;
import com.hmdm.util.RolloutProgress;
import com.hmdm.util.InstallIntegrity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns a device's configuration app list into queued {@code app.install} commands — the piece
 * that makes a configuration a "golden image" for the command-driven agent (which never reads the
 * configuration itself). Used by {@link AppReconciler} at check-in (only the apps a device still needs; the first
 * check-in decides a new device's whole set) and by the admin "sync apps" action (which re-sends every app).
 */
@Singleton
public class ConfigAppInstaller {

    private static final Logger logger = LoggerFactory.getLogger(ConfigAppInstaller.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final UnsecureDAO unsecureDAO;
    private final AgentCommandDAO commandDAO;
    private final AgentWakeHub wakeHub;
    private final ApkHashResolver hashResolver;

    @Inject
    public ConfigAppInstaller(UnsecureDAO unsecureDAO, AgentCommandDAO commandDAO, AgentWakeHub wakeHub,
                              ApkHashResolver hashResolver) {
        this.unsecureDAO = unsecureDAO;
        this.commandDAO = commandDAO;
        this.wakeHub = wakeHub;
        this.hashResolver = hashResolver;
    }

    /** What {@link #enqueueConfigApps} did: how many apps were queued, and how many weren't. */
    public static final class Queued {
        private final int queued;
        private final int failed;

        public Queued(int queued, int failed) {
            this.queued = queued;
            this.failed = failed;
        }

        public int getQueued() { return queued; }

        /** Apps recorded as a failed command (the device's history says why) or that failed to queue (logged). */
        public int getFailed() { return failed; }
    }

    /**
     * Queue an {@code app.install} for every action=install app of the device's configuration
     * that has a real hosted APK URL. An app whose SHA-256 is unknown (hosted elsewhere, none stored), or that has no
     * APK for the device's CPU, is recorded as a failed command saying so instead of being sent. An install of the
     * app still open on the device is replaced ({@link AgentCommandDAO#insertNewestInstall}). An app that fails to
     * queue (a lookup or the database) is logged and counted, and the rest are still queued. Only the admin "sync apps" action calls this.
     *
     * @throws com.hmdm.persistence.DeviceGoneException the device was deleted meanwhile
     * @throws RuntimeException the configuration's apps could not be read: nothing was queued
     */
    public Queued enqueueConfigApps(Device device) {
        if (device == null || device.getConfigurationId() == null) {
            return new Queued(0, 0);
        }
        List<Application> apps = installableApps(device);
        int queued = 0;
        int failed = 0;
        long now = System.currentTimeMillis();
        for (Application app : apps) {
            try {
                AgentCommand cmd = installCommand(device, app, now);
                if ("pending".equals(cmd.getStatus())) {
                    // Sent again: it replaces an install of the app still open there. One a check-in, a rollout or
                    // another console install queued at the same moment is open instead, so the app is on its way
                    // either way.
                    commandDAO.insertNewestInstall(cmd);
                    queued++;
                } else {
                    commandDAO.insert(cmd);
                    failed++;
                }
            } catch (DeviceGoneException e) {
                throw e; // the device was deleted meanwhile: its caller answers as for an unknown device
            } catch (Exception e) {
                failed++;
                logger.warn("Failed to queue {} for device {}", app.getPkg(), device.getNumber(), e);
            }
        }
        if (queued > 0) {
            wakeHub.wake(device.getNumber(), "commands");
        }
        return new Queued(queued, failed);
    }

    /**
     * The device's configuration apps marked Install that the agent can download: a package name, and a real URL or
     * bundle parts. Catalog placeholders, web apps and seed leftovers are left out.
     */
    public List<Application> installableApps(Device device) {
        List<Application> out = new ArrayList<>();
        for (Application app : unsecureDAO.getPlainConfigurationApplications(
                device.getCustomerId(), device.getConfigurationId())) {
            if (app == null || app.getAction() != DesiredConfigBuilder.ACTION_INSTALL) {
                continue;
            }
            String url = firstUsableUrl(app);
            boolean hasParts = app.getParts() != null && !app.getParts().trim().isEmpty();
            if ((url == null && !hasParts) || app.getPkg() == null || app.getPkg().trim().isEmpty()) {
                continue;
            }
            out.add(app);
        }
        return out;
    }

    /**
     * The {@code app.install} for one of {@link #installableApps}, not yet inserted: pending, or already failed with
     * the reason when the APK's SHA-256 can't be had or no APK fits the device's CPU.
     * @throws InstallIntegrity.LookupFailedException when looking a hash up failed (retry later).
     */
    public AgentCommand installCommand(Device device, Application app, long now) {
        String url = null;
        String payload = null;
        String problem = null;
        List<String> urls;
        try {
            urls = apkUrls(device, app);
        } catch (IllegalArgumentException e) {
            urls = new ArrayList<>();
            problem = e.getMessage();
        }
        for (String candidate : urls) {
            try {
                payload = installPayload(app, candidate);
                url = candidate;
                problem = null;
                break;
            } catch (IllegalArgumentException e) {
                // The APK for the CPU can't be verified: the universal APK, next in line, may be.
                if (problem == null) {
                    url = candidate;
                    problem = e.getMessage();
                }
            }
        }
        if (problem != null) {
            // Recorded as an already-failed command, never sent: the device's history shows why, an older agent
            // (which ignored a missing sha256) never gets an unverifiable install, and no phone gets an APK for
            // another CPU.
            payload = InstallPayloadBuilder.build(app.getPkg().trim(), app.getVersionCode(), url, app.getParts());
            logger.warn("Not installing {} on device {}: {}", app.getPkg(), device.getNumber(), problem);
        }
        AgentCommand cmd = new AgentCommand();
        cmd.setDeviceNumber(device.getNumber());
        cmd.setType(InstallIntegrity.INSTALL_TYPE);
        cmd.setPayload(payload);
        cmd.setRequiresCapability(RolloutProgress.INSTALL_CAPABILITY);
        cmd.setCreatedAt(now);
        if (problem != null) {
            cmd.setStatus("failed");
            cmd.setDetail(problem);
            cmd.setCompletedAt(now);
        } else {
            cmd.setStatus("pending");
        }
        return cmd;
    }

    /**
     * The app's install payload with a SHA-256 on the APK (or every bundle part): an APK uploaded here is hashed from
     * the files directory; any other URL takes the version's stored hash. Nothing is downloaded to be hashed.
     */
    private String installPayload(Application app, String url) {
        ApplicationVersion version = app.getUsedVersionId() == null ? null
                : unsecureDAO.findApplicationVersionById(app.getUsedVersionId());
        String versionUrl = version == null || version.getUrl() == null ? null : version.getUrl().trim();
        String stored = version == null ? null : version.getApkHash();
        String raw = InstallPayloadBuilder.build(app.getPkg().trim(), app.getVersionCode(), url, app.getParts());
        return InstallIntegrity.ensureSha256(raw,
                InstallIntegrity.hostedThenStored(hashResolver, u -> u.equals(versionUrl) ? stored : null));
    }

    /**
     * Only http(s) URLs are installable by the agent, and the upstream seed ships literal
     * placeholder URLs (e.g. {@code .../_HMDM_APK_}) that must never reach a device. Neither may the seed's other
     * h-mdm.com apps: a deployment updated from the console never ran post_seed.sql, which removes them.
     */
    static String firstUsableUrl(Application app) {
        for (String candidate : new String[]{app.getUrl(), app.getUrlArm64(), app.getUrlArmeabi()}) {
            String u = usable(candidate);
            if (u != null) {
                return u;
            }
        }
        return null;
    }

    private static String usable(String candidate) {
        if (candidate == null) {
            return null;
        }
        String u = candidate.trim();
        return (u.startsWith("https://") || u.startsWith("http://")) && !u.contains("_HMDM_") && !isHeadwindHost(u)
                ? u : null;
    }

    /**
     * The APK URLs this device may be sent, best first. A version with an APK per CPU (Headwind's split versions)
     * offers the one for the first of the device's ABIs that has one, then its universal APK; with neither it is
     * refused rather than send an APK the phone may not run. A bundle's parts install as they are.
     *
     * @throws IllegalArgumentException what to upload
     */
    private List<String> apkUrls(Device device, Application app) {
        List<String> out = new ArrayList<>();
        String universal = usable(app.getUrl());
        String arm64 = usable(app.getUrlArm64());
        String armeabi = usable(app.getUrlArmeabi());
        boolean hasParts = app.getParts() != null && !app.getParts().trim().isEmpty();
        if (hasParts || (arm64 == null && armeabi == null)) {
            out.add(universal);
            return out;
        }
        List<String> abis = reportedAbis(device.getNumber());
        for (String abi : abis) {
            String url = "arm64-v8a".equals(abi) ? arm64 : "armeabi-v7a".equals(abi) ? armeabi : null;
            if (url != null) {
                out.add(url);
                break;
            }
        }
        if (universal != null) {
            out.add(universal);
        }
        if (!out.isEmpty()) {
            return out;
        }
        if (abis.isEmpty()) {
            throw new IllegalArgumentException("this version has an APK per CPU and the device hasn't reported its CPU"
                    + " yet: upload a universal APK, or run Install configuration apps once the device has checked in");
        }
        // Only these two CPUs can have an APK of their own; for any other, a universal APK is the way.
        String abi = abis.contains("arm64-v8a") ? "arm64-v8a" : abis.contains("armeabi-v7a") ? "armeabi-v7a" : null;
        throw new IllegalArgumentException("this version has no APK for the device's CPU (" + abis.get(0)
                + "): upload a universal APK" + (abi == null ? "" : " or one for " + abi)
                + ", then run Install configuration apps");
    }

    /** The ABIs in the device's last telemetry (hardware.abis, most preferred first); empty when it reported none. */
    private List<String> reportedAbis(String deviceNumber) {
        List<String> out = new ArrayList<>();
        DeviceState state = commandDAO.getState(deviceNumber);
        if (state == null || state.getTelemetry() == null) {
            return out;
        }
        try {
            for (JsonNode abi : JSON.readTree(state.getTelemetry()).path("hardware").path("abis")) {
                if (abi.isTextual()) {
                    out.add(abi.asText());
                }
            }
        } catch (IOException e) {
            logger.warn("Device {} has unreadable telemetry: its CPU is taken as unknown", deviceNumber);
        }
        return out;
    }

    private static boolean isHeadwindHost(String url) {
        try {
            String host = java.net.URI.create(url).getHost();
            return host != null && (host.equalsIgnoreCase("h-mdm.com") || host.toLowerCase().endsWith(".h-mdm.com"));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
