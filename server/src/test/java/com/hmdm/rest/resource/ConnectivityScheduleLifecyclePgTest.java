/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.extension.ConfigurationExtensionValidator;
import com.hmdm.extension.DesiredConfigContributor;
import com.hmdm.notification.AgentWakeHub;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.RolloutDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.AgentRollout;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceSearchRequest;
import com.hmdm.persistence.domain.DeviceState;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.mapper.AgentCommandMapper;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.policy.ConnectivitySchedulePolicies;
import com.hmdm.policy.CorePolicies;
import com.hmdm.rest.json.PaginatedData;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.json.agent.AgentCapabilities;
import com.hmdm.rest.json.agent.AgentCheckInRequest;
import com.hmdm.rest.json.agent.AgentCheckInResponse;
import com.hmdm.rest.json.agent.AgentCommandResult;
import com.hmdm.rest.json.agent.AgentDeviceState;
import com.hmdm.rest.json.agent.CommandHistoryView;
import com.hmdm.rest.json.agent.DeviceStateView;
import com.hmdm.rest.json.view.devicelist.DeviceListView;
import com.hmdm.rest.json.view.devicelist.DeviceView;
import com.hmdm.rest.resource.support.ApkHashResolver;
import com.hmdm.rest.resource.support.AppReconciler;
import com.hmdm.rest.resource.support.ConfigAppInstaller;
import com.hmdm.rest.resource.support.ConfigReconciler;
import com.hmdm.rest.resource.support.InstallHashes;
import com.hmdm.rest.resource.support.KioskLockoutAlert;
import com.hmdm.rest.resource.support.RolloutRequeuer;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import com.hmdm.util.AgentCapabilityTokens;
import com.hmdm.util.AppReconcileDecision;
import com.hmdm.util.ConfigReconcileDecision;
import com.hmdm.util.ConfigSections;
import com.hmdm.util.CryptoUtil;
import com.hmdm.util.DesiredConfigBuilder;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End-to-end PostgreSQL 18 lifecycle and projection tests for #534 PR 3 (connectivity schedule server lifecycle):
 * policy writes, quiet-window anchoring/validation/monotonicity, fixed-at-enqueue {@code pendingExpiresAt} +
 * one-time activation extension, delivery-time {@code config.apply} freshness ({@code A -> B -> A},
 * {@code A -> B -> C}, capability loss, unassignment, build failure), closed-window {@code app.install} deferral,
 * managed install claim revalidation &amp; replacement, and read-path projections.
 */
public class ConnectivityScheduleLifecyclePgTest {

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("conn_sched_it_");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SECRET = "device-secret";
    private static final String AUTH = "Bearer " + SECRET;
    private static final String HEX = "cd".repeat(32);
    private static final long MIN = 60_000L;
    private static final long HOUR = 60L * MIN;
    private static final long DAY = 24L * HOUR;

    private static final String CAPS_FULL =
            "{\"device\":[\"configApply\",\"connectivitySchedule\",\"lock\",\"wipe\",\"passcodeReset\","
                    + "\"reboot\",\"ring\",\"ringStop\",\"alert\"],\"appManagement\":[\"silentInstall\",\"grantPermissions\"]}";
    private static final String CAPS_NO_SCHEDULE =
            "{\"device\":[\"configApply\",\"lock\",\"wipe\",\"passcodeReset\","
                    + "\"reboot\",\"ring\",\"ringStop\",\"alert\"],\"appManagement\":[\"silentInstall\",\"grantPermissions\"]}";

    private AtomicLong nowMs;
    private AtomicBoolean failConfigBuild;
    private UnsecureDAO unsecureDAO;
    private AgentCommandDAO commandDAO;
    private AgentCommandMapper commandMapper;
    private RolloutDAO rolloutDAO;
    private DeviceDAO deviceDAO;
    private ConfigurationDAO configurationDAO;
    private ConfigReconciler configReconciler;
    private AppReconciler appReconciler;
    private RolloutRequeuer rolloutRequeuer;
    private AgentResource agentResource;
    private AgentAdminResource adminResource;
    private DeviceResource deviceResource;

    private Clock mutableClock(final AtomicLong time) {
        return new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(time.get()); }
        };
    }

    @Before
    public void setUp() {
        nowMs = new AtomicLong(1_760_000_000_000L);
        failConfigBuild = new AtomicBoolean(false);
        unsecureDAO = DB.get(UnsecureDAO.class);
        commandDAO = DB.get(AgentCommandDAO.class);
        commandMapper = DB.get(AgentCommandMapper.class);
        rolloutDAO = DB.get(RolloutDAO.class);
        deviceDAO = DB.get(DeviceDAO.class);
        configurationDAO = DB.get(ConfigurationDAO.class);

        DesiredConfigContributor flaky = new DesiredConfigContributor() {
            @Override public String pluginId() { return "test-flaky"; }
            @Override public Map<String, Boolean> policies(Configuration c, List<Application> apps) {
                if (failConfigBuild.get()) {
                    throw new RuntimeException("transient plugin failure");
                }
                return null;
            }
        };
        configReconciler = new ConfigReconciler(
                unsecureDAO,
                commandDAO,
                Fakes.extensionPoints(Collections.<ConfigurationExtensionValidator>emptySet(),
                        Collections.singleton(flaky)));
        ApkHashResolver hashes = new ApkHashResolver("/nonexistent", "https://mdm.example.test") {
            @Override public String sha256Hex(String url) throws IOException { return HEX; }
        };
        AgentWakeHub wakeHub = new AgentWakeHub(commandDAO);
        ConfigAppInstaller installer = new ConfigAppInstaller(unsecureDAO, commandDAO, wakeHub, hashes);
        appReconciler = new AppReconciler(unsecureDAO, commandDAO, rolloutDAO, installer);
        rolloutRequeuer = new RolloutRequeuer(rolloutDAO);
        InstallHashes installHashes = new InstallHashes(hashes, unsecureDAO);

        agentResource = new AgentResource(
                unsecureDAO,
                null,
                commandDAO,
                configReconciler,
                appReconciler,
                rolloutRequeuer,
                installHashes,
                new KioskLockoutAlert(null, null, null),
                null,
                mutableClock(nowMs));
        adminResource = new AgentAdminResource(
                null,
                commandDAO,
                unsecureDAO,
                deviceDAO,
                wakeHub,
                installer,
                configReconciler,
                installHashes,
                null);
        deviceResource = new DeviceResource(
                deviceDAO,
                configurationDAO,
                null,
                DB.get(com.hmdm.persistence.ConfigurationFileDAO.class),
                DB.get(com.hmdm.persistence.CommonDAO.class),
                unsecureDAO,
                wakeHub);
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private int createAdminUser(int customerId) throws Exception {
        String login = "adm-" + UUID.randomUUID().toString().substring(0, 8);
        return DB.scalar("INSERT INTO users (login, name, password, userRoleId, customerId, allDevicesAvailable, "
                + "allConfigAvailable) VALUES ('" + login + "', 'Admin', 'pw', 1, " + customerId
                + ", TRUE, TRUE) RETURNING id");
    }

    private void loginAdmin(int customerId, int userId) {
        User u = Fakes.user(userId, customerId, "edit_devices", "devices", "configurations", "settings");
        u.setAllDevicesAvailable(true);
        u.setAllConfigAvailable(true);
        SecurityContext.release();
        SecurityContext.init(u);
    }

    private String createDevice(int customerId, Integer configId, String capsJson) throws Exception {
        String num = "dev-" + UUID.randomUUID().toString().substring(0, 10);
        String hash = CryptoUtil.getSHA256String(SECRET);
        try (java.sql.Connection c = DB.connect();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO devices (number, configurationId, customerId, agentSecretHash, agentCapabilities, lastUpdate) "
                             + "VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, num);
            if (configId == null) ps.setNull(2, java.sql.Types.INTEGER);
            else ps.setInt(2, configId);
            ps.setInt(3, customerId);
            ps.setString(4, hash);
            ps.setString(5, capsJson);
            ps.setLong(6, nowMs.get());
            ps.executeUpdate();
        }
        return num;
    }

    private int addConfigApp(int customerId, int configId, String pkg, int versionCode, String apkUrl) throws Exception {
        int appId = DB.scalar("INSERT INTO applications (pkg, name, showIcon, customerId, system, type) VALUES ('"
                + pkg + "', '" + pkg + "', TRUE, " + customerId + ", FALSE, 'app') RETURNING id");
        int verId = DB.scalar("INSERT INTO applicationVersions (applicationId, version, url, versionCode) VALUES ("
                + appId + ", '1." + versionCode + "', '" + apkUrl + "', " + versionCode + ") RETURNING id");
        DB.sql("UPDATE applications SET latestVersion = " + verId + " WHERE id = " + appId);
        DB.sql("INSERT INTO configurationApplications (configurationId, applicationId, applicationVersionId, action, showIcon) "
                + "VALUES (" + configId + ", " + appId + ", " + verId + ", 1, TRUE)");
        return verId;
    }

    private int addAppVersionToConfig(int configId, String pkg, int versionCode, String apkUrl) throws Exception {
        int appId = DB.scalar("SELECT id FROM applications WHERE pkg = '" + pkg + "' ORDER BY id DESC LIMIT 1");
        int verId = DB.scalar("INSERT INTO applicationVersions (applicationId, version, url, versionCode) VALUES ("
                + appId + ", '1." + versionCode + "', '" + apkUrl + "', " + versionCode + ") RETURNING id");
        DB.sql("UPDATE applications SET latestVersion = " + verId + " WHERE id = " + appId);
        DB.sql("UPDATE configurationApplications SET applicationVersionId = " + verId
                + " WHERE configurationId = " + configId + " AND applicationId = " + appId);
        return verId;
    }

    private void setConfigSchedule(int customerId, int userId, int configId, String scheduleJson) throws Exception {
        loginAdmin(customerId, userId);
        Configuration cfg = configurationDAO.getConfigurationById(configId);
        ObjectNode policies = JSON.createObjectNode();
        if (scheduleJson != null) {
            policies.set(CorePolicies.KEY_CHECK_IN_SCHEDULE, JSON.readTree(scheduleJson));
        }
        cfg.setPolicies(policies);
        configurationDAO.updateConfiguration(cfg);
        SecurityContext.release();
    }

    private String agentRevision(Device device, String capsJson) {
        com.hmdm.rest.json.agent.DesiredConfig doc = configReconciler.currentDocument(device);
        Set<String> tokens = AgentCapabilityTokens.flatten(capsJson);
        return ConfigSections.revisionWithout(doc, ConfigSections.withheld(doc, tokens));
    }

    private AgentCheckInResponse checkin(String deviceNumber, String capsJson, String rawStateJson,
                                         List<AgentCommandResult> results) throws Exception {
        StringBuilder body = new StringBuilder();
        body.append("{\"deviceId\":\"").append(deviceNumber).append("\",\"protocolVersion\":\"1.15\"");
        if (capsJson != null) {
            body.append(",\"capabilities\":").append(capsJson);
        }
        if (rawStateJson != null) {
            body.append(",\"state\":").append(rawStateJson);
        }
        if (results != null && !results.isEmpty()) {
            body.append(",\"results\":").append(JSON.writeValueAsString(results));
        }
        body.append("}");
        AgentCheckInRequest req = JSON.readValue(body.toString(), AgentCheckInRequest.class);
        Response resp = agentResource.checkin(AUTH, null, req);
        assertEquals("check-in must succeed", Response.ResponseStatus.OK, resp.getStatus());
        return (AgentCheckInResponse) resp.getData();
    }

    private AgentCommand insertPendingCommand(String deviceNumber, String type, String payload,
                                              String reqCap, long createdAt) {
        AgentCommand cmd = new AgentCommand();
        cmd.setDeviceNumber(deviceNumber);
        cmd.setType(type);
        cmd.setPayload(payload);
        cmd.setRequiresCapability(reqCap);
        cmd.setStatus("pending");
        cmd.setCreatedAt(createdAt);
        commandDAO.insert(cmd);
        return cmd;
    }

    // ---------------------------------------------------------------------------------------------------------
    // 1. CorePolicies canonical checkInSchedule persistence & validation on real PG18
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void checkInSchedulePolicyPersistsCanonicalAndRejectsInvalid() throws Exception {
        int customerId = DB.customer();
        int userId = createAdminUser(customerId);
        int configId = DB.configuration(customerId, "sched-cfg");
        loginAdmin(customerId, userId);

        Configuration cfg = configurationDAO.getConfigurationById(configId);
        ObjectNode policies = JSON.createObjectNode();
        policies.set(CorePolicies.KEY_CHECK_IN_SCHEDULE,
                JSON.readTree("{\"window\":{\"days\":[5,3,1,4,2],\"startMinute\":435,\"endMinute\":945}}"));
        cfg.setPolicies(policies);
        configurationDAO.updateConfiguration(cfg);

        Configuration reloaded = configurationDAO.getConfigurationById(configId);
        assertEquals(
                JSON.readTree("{\"window\":{\"days\":[1,2,3,4,5],\"startMinute\":435,\"endMinute\":945}}"),
                reloaded.getPolicies().get(CorePolicies.KEY_CHECK_IN_SCHEDULE));

        // Invalid short duration is rejected with exact error key.
        ObjectNode badDuration = JSON.createObjectNode();
        badDuration.set(CorePolicies.KEY_CHECK_IN_SCHEDULE,
                JSON.readTree("{\"window\":{\"days\":[1],\"startMinute\":420,\"endMinute\":479}}"));
        reloaded.setPolicies(badDuration);
        try {
            configurationDAO.updateConfiguration(reloaded);
            fail("Expected ValidationException");
        } catch (ValidationException e) {
            assertEquals(ConnectivitySchedulePolicies.ERROR_DURATION_INVALID, e.getErrorKey());
        }

        // Clearing via null removes the key cleanly.
        ObjectNode clear = JSON.createObjectNode();
        clear.putNull(CorePolicies.KEY_CHECK_IN_SCHEDULE);
        reloaded.setPolicies(clear);
        configurationDAO.updateConfiguration(reloaded);
        assertFalse(configurationDAO.getConfigurationById(configId).getPolicies()
                .has(CorePolicies.KEY_CHECK_IN_SCHEDULE));
    }

    // ---------------------------------------------------------------------------------------------------------
    // 2. Closed-window state validation, anchoring, clearing & monotonic out-of-order guard (S1)
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void quietStateValidationBoundariesAndMonotonicGuard() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "state-cfg");
        String dev = createDevice(customerId, configId, CAPS_FULL);

        // Coherent bounded pair at max 8-day horizon (691200 s) anchors to server receivedAt using long arithmetic.
        long t0 = nowMs.get();
        checkin(dev, CAPS_FULL, "{\"battery\":80,\"quietInSec\":300,\"quietForSec\":691200}", null);
        DeviceState s = commandDAO.getState(dev);
        assertEquals(Long.valueOf(t0 + 300_000L), s.getQuietFrom());
        assertEquals(Long.valueOf(t0 + 691_200_000L), s.getQuietUntil());
        assertEquals(Long.valueOf(t0), s.getUpdatedAt());

        // Absent state object leaves existing device_state untouched.
        nowMs.set(t0 + 10_000L);
        checkin(dev, CAPS_FULL, null, null);
        s = commandDAO.getState(dev);
        assertEquals(Long.valueOf(t0 + 300_000L), s.getQuietFrom());
        assertEquals(Long.valueOf(t0 + 691_200_000L), s.getQuietUntil());

        // Out-of-order older report (updatedAt < existing) does NOT overwrite newer device_state.
        nowMs.set(t0 - 5_000L);
        checkin(dev, CAPS_FULL, "{\"battery\":12,\"quietInSec\":0,\"quietForSec\":100}", null);
        s = commandDAO.getState(dev);
        assertEquals(Integer.valueOf(80), s.getBattery());
        assertEquals(Long.valueOf(t0 + 300_000L), s.getQuietFrom());
        assertEquals(Long.valueOf(t0 + 691_200_000L), s.getQuietUntil());
        assertEquals(Long.valueOf(t0), s.getUpdatedAt());

        // Present state with both quiet fields absent clears quietFrom/quietUntil to NULL.
        nowMs.set(t0 + 20_000L);
        checkin(dev, CAPS_FULL, "{\"battery\":79}", null);
        s = commandDAO.getState(dev);
        assertNull(s.getQuietFrom());
        assertNull(s.getQuietUntil());
        assertEquals(Integer.valueOf(79), s.getBattery());

        // Re-establish valid quiet window, then test explicit nulls clear it.
        nowMs.set(t0 + 30_000L);
        checkin(dev, CAPS_FULL, "{\"battery\":78,\"quietInSec\":0,\"quietForSec\":600}", null);
        assertEquals(Long.valueOf(t0 + 30_000L), commandDAO.getState(dev).getQuietFrom());
        nowMs.set(t0 + 40_000L);
        checkin(dev, CAPS_FULL, "{\"battery\":77,\"quietInSec\":null,\"quietForSec\":null}", null);
        assertNull(commandDAO.getState(dev).getQuietFrom());
        assertNull(commandDAO.getState(dev).getQuietUntil());

        // Malformed / partial / negative / equal / inverted / out-of-range pairs never hide device & clear stale state.
        String[] badStates = {
                "{\"battery\":70,\"quietInSec\":\"300\",\"quietForSec\":600}",
                "{\"battery\":70,\"quietInSec\":300.5,\"quietForSec\":600}",
                "{\"battery\":70,\"quietInSec\":300}",
                "{\"battery\":70,\"quietForSec\":600}",
                "{\"battery\":70,\"quietInSec\":-1,\"quietForSec\":600}",
                "{\"battery\":70,\"quietInSec\":600,\"quietForSec\":600}",
                "{\"battery\":70,\"quietInSec\":700,\"quietForSec\":600}",
                "{\"battery\":70,\"quietInSec\":0,\"quietForSec\":691201}"
        };
        long ts = t0 + 50_000L;
        for (String bad : badStates) {
            // Seed a valid quiet window first so we prove the bad report clears stale suppression too.
            nowMs.set(ts);
            checkin(dev, CAPS_FULL, "{\"battery\":75,\"quietInSec\":0,\"quietForSec\":600}", null);
            assertNotNull(bad, commandDAO.getState(dev).getQuietUntil());
            ts += 1_000L;
            nowMs.set(ts);
            checkin(dev, CAPS_FULL, bad, null);
            DeviceState after = commandDAO.getState(dev);
            assertNull("bad state must not set/keep quietFrom: " + bad, after.getQuietFrom());
            assertNull("bad state must not set/keep quietUntil: " + bad, after.getQuietUntil());
            ts += 1_000L;
        }

        // Non-capable device (no device.connectivitySchedule) sending valid numbers must be ignored/cleared.
        nowMs.set(ts);
        checkin(dev, CAPS_FULL, "{\"battery\":75,\"quietInSec\":0,\"quietForSec\":600}", null);
        assertNotNull(commandDAO.getState(dev).getQuietFrom());
        ts += 1_000L;
        nowMs.set(ts);
        checkin(dev, CAPS_NO_SCHEDULE, "{\"battery\":74,\"quietInSec\":0,\"quietForSec\":600}", null);
        assertNull(commandDAO.getState(dev).getQuietFrom());
        assertNull(commandDAO.getState(dev).getQuietUntil());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 3. Fixed-at-enqueue pendingExpiresAt, exact TTL boundaries, removal preservation & one-time activation (B2)
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void pendingExpiresAtTtlBoundariesScheduleRemovalAndOneTimeActivation() throws Exception {
        int customerId = DB.customer();
        int userId = createAdminUser(customerId);
        int configId = DB.configuration(customerId, "ttl-cfg");
        String unschedDev = createDevice(customerId, configId, CAPS_FULL);
        String schedDev = createDevice(customerId, configId, CAPS_FULL);

        // Missing device_state row: pending and delivered commands still expire normally (no device_state join!).
        long t0 = nowMs.get();
        AgentCommand noStatePending = insertPendingCommand(unschedDev, "device.lock", "{}", "device.lock", t0);
        assertEquals(Long.valueOf(t0 + 60 * MIN), noStatePending.getPendingExpiresAt());

        // Exact 59m / 60m / 60m+1ms boundary for unscheduled command.
        Set<String> tokens = new HashSet<>(Arrays.asList("device.lock", "device.reboot", "device.ring",
                "device.ringStop", "device.alert", "device.wipe", "device.passcodeReset",
                "device.configApply", "device.connectivitySchedule", "app.silentInstall"));
        commandDAO.expireStale(unschedDev, AgentCommandDAO.DEFAULT_PENDING_TTL_MS,
                AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS, tokens, t0 + 59 * MIN);
        assertEquals("pending", commandDAO.findByDeviceAndId(unschedDev, noStatePending.getId()).getStatus());
        commandDAO.expireStale(unschedDev, AgentCommandDAO.DEFAULT_PENDING_TTL_MS,
                AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS, tokens, t0 + 60 * MIN);
        assertEquals("pending", commandDAO.findByDeviceAndId(unschedDev, noStatePending.getId()).getStatus());
        commandDAO.expireStale(unschedDev, AgentCommandDAO.DEFAULT_PENDING_TTL_MS,
                AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS, tokens, t0 + 60 * MIN + 1L);
        assertEquals("expired", commandDAO.findByDeviceAndId(unschedDev, noStatePending.getId()).getStatus());

        // Pre-migration row with pendingExpiresAt = NULL falls back to createdAt + 60m in expireStale & claimForDelivery.
        AgentCommand legacyNull = insertPendingCommand(unschedDev, "device.lock", "{}", "device.lock", t0);
        DB.sql("UPDATE agentCommand SET pendingExpiresAt = NULL WHERE id = " + legacyNull.getId());
        assertNull("claimForDelivery must refuse past-deadline NULL row",
                commandMapper.claimForDelivery(legacyNull.getId(), t0 + 60 * MIN + 1L));
        commandDAO.expireStale(unschedDev, AgentCommandDAO.DEFAULT_PENDING_TTL_MS,
                AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS, tokens, t0 + 60 * MIN + 1L);
        assertEquals("expired", commandDAO.findByDeviceAndId(unschedDev, legacyNull.getId()).getStatus());

        // Delivered TTL stays 6 h, and late device result still overwrites 'expired'.
        AgentCommand deliveredCmd = insertPendingCommand(unschedDev, "device.lock", "{}", "device.lock", t0);
        assertNotNull(commandMapper.claimForDelivery(deliveredCmd.getId(), t0 + 10 * MIN));
        commandDAO.expireStale(unschedDev, AgentCommandDAO.DEFAULT_PENDING_TTL_MS,
                AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS, tokens, t0 + 10 * MIN + 6 * HOUR);
        assertEquals("delivered", commandDAO.findByDeviceAndId(unschedDev, deliveredCmd.getId()).getStatus());
        commandDAO.expireStale(unschedDev, AgentCommandDAO.DEFAULT_PENDING_TTL_MS,
                AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS, tokens, t0 + 10 * MIN + 6 * HOUR + 1L);
        assertEquals("expired", commandDAO.findByDeviceAndId(unschedDev, deliveredCmd.getId()).getStatus());
        commandDAO.markResultWithTime(unschedDev, deliveredCmd.getId(), "done", "late ok", t0 + 7 * HOUR);
        assertEquals("done", commandDAO.findByDeviceAndId(unschedDev, deliveredCmd.getId()).getStatus());

        // Confirm schedule on schedDev via open-window check-in (quietInSec > 0 -> still confirmed scheduled!).
        checkin(schedDev, CAPS_FULL, "{\"battery\":90,\"quietInSec\":3600,\"quietForSec\":43200}", null);

        // Scheduled device gets 7d for long-lived commands (both AgentCommandDAO.insert and RolloutDAO.insertIfNotInFlight),
        // and 60m for {device.reboot, device.ring, device.ringStop, device.alert}.
        AgentCommand lock7d = insertPendingCommand(schedDev, "device.lock", "{}", "device.lock", t0);
        AgentCommand wipe7d = insertPendingCommand(schedDev, "device.wipe", "{}", "device.wipe", t0);
        AgentCommand passcode7d = insertPendingCommand(schedDev, "device.passcodeReset", "{}", "device.passcodeReset", t0);
        assertEquals(Long.valueOf(t0 + 7 * DAY), lock7d.getPendingExpiresAt());
        assertEquals(Long.valueOf(t0 + 7 * DAY), wipe7d.getPendingExpiresAt());
        assertEquals(Long.valueOf(t0 + 7 * DAY), passcode7d.getPendingExpiresAt());

        AgentCommand rolloutInstall = new AgentCommand();
        rolloutInstall.setDeviceNumber(schedDev);
        rolloutInstall.setType("app.install");
        rolloutInstall.setPayload("{\"packageName\":\"com.sched.rollout\",\"url\":\"https://mdm.example.test/a.apk\",\"sha256\":\"" + HEX + "\"}");
        rolloutInstall.setRequiresCapability("app.silentInstall");
        rolloutInstall.setStatus("pending");
        rolloutInstall.setCreatedAt(t0);
        assertTrue(rolloutDAO.insertIfNotInFlight(rolloutInstall));
        AgentCommand storedRolloutInstall = commandDAO.listPending(schedDev).stream()
                .filter(c -> "app.install".equals(c.getType())).findFirst().orElseThrow(AssertionError::new);
        assertEquals(Long.valueOf(t0 + 7 * DAY), storedRolloutInstall.getPendingExpiresAt());

        for (String shortType : Arrays.asList("device.reboot", "device.ring", "device.ringStop", "device.alert")) {
            AgentCommand shortCmd = insertPendingCommand(schedDev, shortType, "{}", shortType, t0);
            assertEquals(shortType + " must stay on 60m TTL",
                    Long.valueOf(t0 + 60 * MIN), shortCmd.getPendingExpiresAt());
        }

        // Verify admin API (queueCommand + listCommands) exposes the fixed 7d vs 60m expiresAt.
        loginAdmin(customerId, userId);
        AgentCommand apiLock = new AgentCommand();
        apiLock.setType("device.lock");
        Response qLockResp = adminResource.queueCommand(schedDev, apiLock);
        assertEquals(Response.ResponseStatus.OK, qLockResp.getStatus());
        CommandHistoryView qLockView = (CommandHistoryView) qLockResp.getData();
        assertEquals(Long.valueOf(qLockView.getCreatedAt() + 7 * DAY), qLockView.getExpiresAt());

        AgentCommand apiReboot = new AgentCommand();
        apiReboot.setType("device.reboot");
        CommandHistoryView qRebootView = (CommandHistoryView) adminResource.queueCommand(schedDev, apiReboot).getData();
        assertEquals(Long.valueOf(qRebootView.getCreatedAt() + 60 * MIN), qRebootView.getExpiresAt());

        @SuppressWarnings("unchecked")
        List<CommandHistoryView> listed = (List<CommandHistoryView>) adminResource.listCommands(schedDev, null).getData();
        CommandHistoryView listedLock = listed.stream()
                .filter(v -> qLockView.getId().equals(v.getId())).findFirst().orElseThrow(AssertionError::new);
        CommandHistoryView listedReboot = listed.stream()
                .filter(v -> qRebootView.getId().equals(v.getId())).findFirst().orElseThrow(AssertionError::new);
        assertEquals(Long.valueOf(listedLock.getCreatedAt() + 7 * DAY), listedLock.getExpiresAt());
        assertEquals(Long.valueOf(listedReboot.getCreatedAt() + 60 * MIN), listedReboot.getExpiresAt());
        SecurityContext.release();

        // Exact 7d - 1ms / 7d / 7d + 1ms boundaries on a separate scheduled device.
        String boundDev = createDevice(customerId, configId, CAPS_FULL);
        checkin(boundDev, CAPS_FULL, "{\"battery\":90,\"quietInSec\":3600,\"quietForSec\":43200}", null);
        AgentCommand boundLock = insertPendingCommand(boundDev, "device.lock", "{}", "device.lock", t0);
        commandDAO.expireStale(boundDev, AgentCommandDAO.DEFAULT_PENDING_TTL_MS,
                AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS, tokens, t0 + 7 * DAY - 1L);
        assertEquals("pending", commandDAO.findByDeviceAndId(boundDev, boundLock.getId()).getStatus());
        commandDAO.expireStale(boundDev, AgentCommandDAO.DEFAULT_PENDING_TTL_MS,
                AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS, tokens, t0 + 7 * DAY);
        assertEquals("pending", commandDAO.findByDeviceAndId(boundDev, boundLock.getId()).getStatus());
        assertNull("claimForDelivery refuses at 7d+1ms",
                commandMapper.claimForDelivery(boundLock.getId(), t0 + 7 * DAY + 1L));
        commandDAO.expireStale(boundDev, AgentCommandDAO.DEFAULT_PENDING_TTL_MS,
                AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS, tokens, t0 + 7 * DAY + 1L);
        assertEquals("expired", commandDAO.findByDeviceAndId(boundDev, boundLock.getId()).getStatus());

        // B2: Schedule removal NEVER shortens an already-queued device.lock!
        // A lock queued while scheduled survives the unscheduled check-in 13 h later and is delivered on that contact.
        String remDev = createDevice(customerId, configId, CAPS_FULL);
        checkin(remDev, CAPS_FULL, "{\"battery\":90,\"quietInSec\":3600,\"quietForSec\":43200}", null);
        AgentCommand lockBeforeRemoval = insertPendingCommand(remDev, "device.lock", "{}", "device.lock", t0);
        assertEquals(Long.valueOf(t0 + 7 * DAY), lockBeforeRemoval.getPendingExpiresAt());

        nowMs.set(t0 + 13 * HOUR);
        AgentCheckInResponse removalResp = checkin(remDev, CAPS_FULL, "{\"battery\":85}", null);
        assertNull("quietFrom cleared on unscheduled check-in", commandDAO.getState(remDev).getQuietFrom());
        assertTrue("lock queued while scheduled must survive removal check-in and be delivered",
                removalResp.getCommands().stream().anyMatch(c -> AgentResource.wireId(lockBeforeRemoval).equals(c.getCommandId())));
        // Any NEW command queued after removal gets 60m.
        AgentCommand lockAfterRemoval = insertPendingCommand(remDev, "device.lock", "{}", "device.lock", nowMs.get());
        assertEquals(Long.valueOf(nowMs.get() + 60 * MIN), lockAfterRemoval.getPendingExpiresAt());

        // One-time activation extension: extends still-live eligible pending rows once to createdAt + 7d,
        // NEVER revives already-expired rows, and NEVER extends short-lived commands.
        String actDev = createDevice(customerId, configId, CAPS_FULL);
        long tAct = nowMs.get();
        AgentCommand alreadyExpired = insertPendingCommand(actDev, "device.lock", "{}", "device.lock", tAct - 2 * HOUR);
        AgentCommand liveInstall = insertPendingCommand(actDev, "app.install",
                "{\"packageName\":\"com.act.app\",\"url\":\"https://mdm.example.test/act.apk\",\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", tAct - 30 * MIN);
        AgentCommand liveReboot = insertPendingCommand(actDev, "device.reboot", "{}", "device.reboot", tAct - 30 * MIN);
        assertEquals(Long.valueOf(tAct - 30 * MIN + 60 * MIN), liveInstall.getPendingExpiresAt());
        assertEquals(Long.valueOf(tAct - 30 * MIN + 60 * MIN), liveReboot.getPendingExpiresAt());

        // Device checks in inside closed window confirming schedule activation:
        // liveInstall is extended to 7d (and deferred because closed!), liveReboot stays 60m (delivered),
        // alreadyExpired becomes expired and is NOT revived.
        AgentCheckInResponse actResp = checkin(actDev, CAPS_FULL,
                "{\"battery\":88,\"quietInSec\":0,\"quietForSec\":36000}", null);
        assertEquals("expired", commandDAO.findByDeviceAndId(actDev, alreadyExpired.getId()).getStatus());
        assertFalse(actResp.getCommands().stream().anyMatch(c -> AgentResource.wireId(alreadyExpired).equals(c.getCommandId())));
        AgentCommand afterActInstall = commandDAO.findByDeviceAndId(actDev, liveInstall.getId());
        assertEquals("pending", afterActInstall.getStatus());
        assertEquals("still-live install extended once to createdAt + 7d",
                Long.valueOf(tAct - 30 * MIN + 7 * DAY), afterActInstall.getPendingExpiresAt());
        AgentCommand afterActReboot = commandDAO.findByDeviceAndId(actDev, liveReboot.getId());
        assertEquals("short-lived reboot keeps 60m deadline",
                Long.valueOf(tAct - 30 * MIN + 60 * MIN), afterActReboot.getPendingExpiresAt());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 4. Delivery-time config.apply freshness: A->B->A revert, A->B->C refresh, capability loss, unassign, build fail (B1)
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void configApplyDeliveryTimeFreshnessRevertRefreshCapabilityLossAndBuildFailure() throws Exception {
        int customerId = DB.customer();
        int userId = createAdminUser(customerId);
        int configId = DB.configuration(customerId, "fresh-cfg");
        String dev = createDevice(customerId, configId, CAPS_FULL);
        Device device = unsecureDAO.getDeviceByNumber(dev);

        String revA = agentRevision(device, CAPS_FULL);
        // Device is in sync on A, agentVersion 0.7.1.
        checkin(dev, CAPS_FULL, "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + revA + "\"}", null);
        assertEquals(revA, commandDAO.getState(dev).getAppliedConfigRevision());

        // --- A -> B -> A revert ---
        String schedB = "{\"window\":{\"days\":[1,2,3,4,5],\"startMinute\":435,\"endMinute\":945}}";
        setConfigSchedule(customerId, userId, configId, schedB);
        String revB = agentRevision(unsecureDAO.getDeviceByNumber(dev), CAPS_FULL);
        assertFalse(revA.equals(revB));

        // Admin queues B via Retry apply while device sleeps.
        assertEquals(ConfigReconciler.Retry.QUEUED,
                configReconciler.retryNow(unsecureDAO.getDeviceByNumber(dev), nowMs.get()));
        AgentCommand queuedB = commandDAO.listPending(dev).get(0);
        assertEquals(revB, ConfigReconcileDecision.revisionOf(queuedB));

        // Admin reverts back to A before device checks in.
        setConfigSchedule(customerId, userId, configId, null);
        nowMs.addAndGet(5 * MIN);
        AgentCheckInResponse revertResp = checkin(dev, CAPS_FULL,
                "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + revA + "\"}", null);
        assertTrue("withdrawn schedule B must NEVER be delivered", revertResp.getCommands().isEmpty());
        AgentCommand retiredB = commandDAO.findByDeviceAndId(dev, queuedB.getId());
        assertEquals("expired", retiredB.getStatus());
        assertEquals(ConfigReconcileDecision.REDUNDANT_DETAIL, retiredB.getDetail());

        // Re-applying B 2 minutes later is NOT held back by RETRY_BACKOFF_MS because B was retired as redundant.
        setConfigSchedule(customerId, userId, configId, schedB);
        nowMs.addAndGet(2 * MIN);
        AgentCheckInResponse reappliedResp = checkin(dev, CAPS_FULL,
                "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + revA + "\"}", null);
        assertEquals(1, reappliedResp.getCommands().size());
        assertEquals(revB, reappliedResp.getCommands().get(0).getPayload().get("revision").asText());
        // Mark it done so device is in sync on B for the next test step:
        AgentCommandResult doneB = new AgentCommandResult();
        doneB.setCommandId(reappliedResp.getCommands().get(0).getCommandId());
        doneB.setStatus("done");
        nowMs.addAndGet(MIN);
        checkin(dev, CAPS_FULL, "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + revB + "\"}",
                Collections.singletonList(doneB));

        // --- A -> B -> C refresh atomically at claim ---
        String schedC = "{\"window\":{\"days\":[1,2,3,4,5,6],\"startMinute\":480,\"endMinute\":1020}}";
        setConfigSchedule(customerId, userId, configId, null); // back to A queued
        assertEquals(ConfigReconciler.Retry.QUEUED,
                configReconciler.retryNow(unsecureDAO.getDeviceByNumber(dev), nowMs.get()));
        AgentCommand queuedForA = commandDAO.listPending(dev).get(0);
        // Edit to C while still pending.
        setConfigSchedule(customerId, userId, configId, schedC);
        String revC = agentRevision(unsecureDAO.getDeviceByNumber(dev), CAPS_FULL);
        nowMs.addAndGet(5 * MIN);
        AgentCheckInResponse refreshResp = checkin(dev, CAPS_FULL,
                "{\"agentVersion\":\"0.7.2\",\"appliedConfigRevision\":\"" + revB + "\"}", null);
        assertEquals(1, refreshResp.getCommands().size());
        assertEquals(AgentResource.wireId(queuedForA), refreshResp.getCommands().get(0).getCommandId());
        assertEquals(revC, refreshResp.getCommands().get(0).getPayload().get("revision").asText());
        AgentCommand claimedC = commandDAO.findByDeviceAndId(dev, queuedForA.getId());
        assertEquals("delivered", claimedC.getStatus());
        assertEquals("0.7.2", claimedC.getAgentVersion());
        assertEquals(revC, ConfigReconcileDecision.revisionOf(claimedC));

        // --- Capability loss reducing revision back to A retires pending C ---
        setConfigSchedule(customerId, userId, configId, null);
        String devCap = createDevice(customerId, configId, CAPS_FULL);
        checkin(devCap, CAPS_FULL, "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + revA + "\"}", null);
        setConfigSchedule(customerId, userId, configId, schedC);
        // Queue C (which has a checkInSchedule section); check-in without connectivitySchedule reduces doc back to revA.
        assertEquals(ConfigReconciler.Retry.QUEUED,
                configReconciler.retryNow(unsecureDAO.getDeviceByNumber(devCap), nowMs.get()));
        AgentCommand queuedWithSched = commandDAO.listPending(devCap).get(0);
        nowMs.addAndGet(MIN);
        AgentCheckInResponse capLossResp = checkin(devCap, CAPS_NO_SCHEDULE,
                "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + revA + "\"}", null);
        assertTrue("capability loss reducing doc to revA must retire pending config.apply",
                capLossResp.getCommands().isEmpty());
        assertEquals("expired", commandDAO.findByDeviceAndId(devCap, queuedWithSched.getId()).getStatus());
        assertEquals(ConfigReconcileDecision.REDUNDANT_DETAIL,
                commandDAO.findByDeviceAndId(devCap, queuedWithSched.getId()).getDetail());

        // --- Transient build failure holds pending config.apply instead of serving stale payload ---
        setConfigSchedule(customerId, userId, configId, null);
        String devHold = createDevice(customerId, configId, CAPS_FULL);
        checkin(devHold, CAPS_FULL, "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + revA + "\"}", null);
        setConfigSchedule(customerId, userId, configId, schedC);
        assertEquals(ConfigReconciler.Retry.QUEUED,
                configReconciler.retryNow(unsecureDAO.getDeviceByNumber(devHold), nowMs.get()));
        AgentCommand heldCmd = commandDAO.listPending(devHold).get(0);
        failConfigBuild.set(true);
        try {
            nowMs.addAndGet(MIN);
            AgentCheckInResponse holdResp = checkin(devHold, CAPS_FULL,
                    "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + revA + "\"}", null);
            assertTrue("build failure must hold delivery", holdResp.getCommands().isEmpty());
            assertEquals("pending", commandDAO.findByDeviceAndId(devHold, heldCmd.getId()).getStatus());
        } finally {
            failConfigBuild.set(false);
        }

        // --- Unassigned device (configurationId == null) retires pending config.apply ---
        Device unassigned = unsecureDAO.getDeviceByNumber(devHold);
        unassigned.setConfigurationId(null);
        nowMs.addAndGet(MIN);
        assertNull(configReconciler.claimFreshForDelivery(
                unassigned, AgentCapabilityTokens.flatten(CAPS_FULL), revA, "0.7.1", "0.7.1", heldCmd, nowMs.get()));
        AgentCommand retiredUnassign = commandDAO.findByDeviceAndId(devHold, heldCmd.getId());
        assertEquals("expired", retiredUnassign.getStatus());
        assertEquals(ConfigReconcileDecision.NO_CONFIG_DETAIL, retiredUnassign.getDetail());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 5. Closed-window bypass defers app.install before claim while delivering config.apply & recovery commands (B4)
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void closedWindowBypassDefersAppInstallsAndAllowsRecoveryCommands() throws Exception {
        int customerId = DB.customer();
        int userId = createAdminUser(customerId);
        int configId = DB.configuration(customerId, "closed-cfg");
        addConfigApp(customerId, configId, "com.cfg.heavy", 10, "https://mdm.example.test/heavy.apk");
        String dev = createDevice(customerId, configId, CAPS_FULL);

        // First establish confirmed schedule (open window) and let device report current config rev so we control drift.
        String rev = agentRevision(unsecureDAO.getDeviceByNumber(dev), CAPS_FULL);
        checkin(dev, CAPS_FULL, "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + rev
                + "\",\"quietInSec\":3600,\"quietForSec\":43200}", null);
        // The open check-in delivered the config app install; mark it done and add a NEW config app that isn't queued yet,
        // plus an already-queued manual install, an active fleet rollout, and an already-delivered install whose result arrives!
        AgentCommand firstCfgInstall = commandDAO.listHistory(dev, 0L, 10).stream()
                .filter(c -> "app.install".equals(c.getType())).findFirst().orElseThrow(AssertionError::new);

        addConfigApp(customerId, configId, "com.cfg.second", 20, "https://mdm.example.test/second.apk");
        // Active fleet rollout targeting 0.8.0 (device reports 0.7.1).
        AgentRollout rollout = new AgentRollout();
        rollout.setCustomerId(customerId);
        rollout.setTargetVersion("0.8.0");
        rollout.setPackageName("com.mdmesh.agent");
        rollout.setApkUrl("https://mdm.example.test/agent.apk");
        rollout.setApkSha256(HEX);
        rollout.setApkVersionCode(800);
        rollout.setStage("fleet");
        rollout.setCreatedAt(nowMs.get());
        rollout.setUpdatedAt(nowMs.get());
        rolloutDAO.insertRollout(rollout);

        // Pre-queued manual install, pre-queued rollout install, and recovery commands + config drift.
        loginAdmin(customerId, userId);
        AgentCommand manualInstall = insertPendingCommand(dev, "app.install",
                "{\"packageName\":\"com.manual.big\",\"url\":\"https://mdm.example.test/big.apk\",\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", nowMs.get());
        SecurityContext.release();

        AgentCommand lockCmd = insertPendingCommand(dev, "device.lock", "{}", "device.lock", nowMs.get());
        AgentCommand wipeCmd = insertPendingCommand(dev, "device.wipe", "{}", "device.wipe", nowMs.get());
        AgentCommand passcodeCmd = insertPendingCommand(dev, "device.passcodeReset", "{\"password\":\"123456\"}",
                "device.passcodeReset", nowMs.get());
        AgentCommand alertCmd = insertPendingCommand(dev, "device.alert", "{\"message\":\"hi\"}",
                "device.alert", nowMs.get());
        // Change configuration so config.apply is also queued during the closed-window check-in.
        setConfigSchedule(customerId, userId, configId,
                "{\"window\":{\"days\":[1,2,3,4,5],\"startMinute\":435,\"endMinute\":945}}");

        // Send closed-window bypass check-in (quietInSec == 0, quietForSec == 36000) carrying done result for firstCfgInstall.
        AgentCommandResult prevDone = new AgentCommandResult();
        prevDone.setCommandId(AgentResource.wireId(firstCfgInstall));
        prevDone.setStatus("done");
        nowMs.addAndGet(5 * MIN);
        AgentCheckInResponse closedResp = checkin(dev, CAPS_FULL,
                "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + rev
                        + "\",\"quietInSec\":0,\"quietForSec\":36000}",
                Collections.singletonList(prevDone));

        // Previous delivered transfer result was accepted normally.
        assertEquals("done", commandDAO.findByDeviceAndId(dev, firstCfgInstall.getId()).getStatus());

        // Recovery commands and config.apply ARE delivered; ZERO app.install delivered!
        Set<String> deliveredTypes = closedResp.getCommands().stream()
                .map(com.hmdm.rest.json.agent.AgentCommand::getType).collect(Collectors.toSet());
        assertTrue("config.apply allowed in closed window", deliveredTypes.contains("config.apply"));
        assertTrue("device.lock allowed in closed window", deliveredTypes.contains("device.lock"));
        assertTrue("device.wipe allowed in closed window", deliveredTypes.contains("device.wipe"));
        assertTrue("device.passcodeReset allowed in closed window", deliveredTypes.contains("device.passcodeReset"));
        assertTrue("device.alert allowed in closed window", deliveredTypes.contains("device.alert"));
        assertFalse("app.install MUST be deferred in closed window", deliveredTypes.contains("app.install"));
        assertTrue(closedResp.getCommands().stream().anyMatch(c -> AgentResource.wireId(lockCmd).equals(c.getCommandId())));
        assertTrue(closedResp.getCommands().stream().anyMatch(c -> AgentResource.wireId(wipeCmd).equals(c.getCommandId())));
        assertTrue(closedResp.getCommands().stream().anyMatch(c -> AgentResource.wireId(passcodeCmd).equals(c.getCommandId())));
        assertTrue(closedResp.getCommands().stream().anyMatch(c -> AgentResource.wireId(alertCmd).equals(c.getCommandId())));

        // Manual install stayed pending; neither com.cfg.second nor rollout agent install was enqueued!
        List<AgentCommand> stillPending = commandDAO.listPending(dev);
        assertEquals(1, stillPending.size());
        assertEquals(manualInstall.getId(), stillPending.get(0).getId());
        assertEquals("pending", commandDAO.findByDeviceAndId(dev, manualInstall.getId()).getStatus());

        // Next open-window check-in (quietInSec > 0) queues & delivers all deferred installs!
        nowMs.addAndGet(10 * HOUR);
        String newRev = agentRevision(unsecureDAO.getDeviceByNumber(dev), CAPS_FULL);
        AgentCheckInResponse openResp = checkin(dev, CAPS_FULL,
                "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + newRev
                        + "\",\"quietInSec\":3600,\"quietForSec\":43200}", null);
        Set<String> installedPkgs = new HashSet<>();
        for (com.hmdm.rest.json.agent.AgentCommand c : openResp.getCommands()) {
            if ("app.install".equals(c.getType())) {
                installedPkgs.add(c.getPayload().get("packageName").asText());
            }
        }
        AgentCommand manualAfter = commandDAO.findByDeviceAndId(dev, manualInstall.getId());
        assertTrue("manual install delivered at opening (row status=" + manualAfter.getStatus()
                        + ", detail=" + manualAfter.getDetail() + ", origin=" + manualAfter.getOrigin()
                        + ", pendingExpiresAt=" + manualAfter.getPendingExpiresAt() + ", now=" + nowMs.get()
                        + ", delivered=" + installedPkgs + ")",
                installedPkgs.contains("com.manual.big"));
        assertTrue("config app install delivered at opening", installedPkgs.contains("com.cfg.second"));
        assertTrue("rollout install delivered at opening", installedPkgs.contains("com.mdmesh.agent"));
    }

    // ---------------------------------------------------------------------------------------------------------
    // 6. Managed install claim revalidation & version replacement while preserving manual installs (S7)
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void managedInstallClaimRevalidationAndReplacementWhilePreservingManual() throws Exception {
        int customerId = DB.customer();
        int userId = createAdminUser(customerId);
        int configId = DB.configuration(customerId, "app-reval-cfg");
        addConfigApp(customerId, configId, "com.managed.drop", 10, "https://mdm.example.test/drop.apk");
        addConfigApp(customerId, configId, "com.managed.upgrade", 10, "https://mdm.example.test/upg10.apk");
        String dev = createDevice(customerId, configId, CAPS_FULL);

        // Confirm schedule and insert two pending server-managed installs + one manual install.
        checkin(dev, CAPS_FULL, "{\"quietInSec\":3600,\"quietForSec\":43200}", null);
        // Mark the initial check-in's delivered installs failed so we can set up fresh pending rows directly, or use a new device:
        String dev2 = createDevice(customerId, configId, CAPS_FULL);
        // Confirm schedule in closed window so reconciler does not deliver yet.
        checkin(dev2, CAPS_FULL, "{\"quietInSec\":0,\"quietForSec\":36000}", null);
        // Queue server-managed pending installs (origin = 'server', rolloutId = null) and a manual install (origin = 'user').
        SecurityContext.release();
        AgentCommand managedDrop = insertPendingCommand(dev2, "app.install",
                "{\"packageName\":\"com.managed.drop\",\"versionCode\":10,\"url\":\"https://mdm.example.test/drop.apk\",\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", nowMs.get());
        AgentCommand managedOldVer = insertPendingCommand(dev2, "app.install",
                "{\"packageName\":\"com.managed.upgrade\",\"versionCode\":10,\"url\":\"https://mdm.example.test/upg10.apk\",\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", nowMs.get());
        loginAdmin(customerId, userId);
        AgentCommand manualCmd = insertPendingCommand(dev2, "app.install",
                "{\"packageName\":\"com.manual.keep\",\"versionCode\":1,\"url\":\"https://mdm.example.test/keep.apk\",\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", nowMs.get());
        SecurityContext.release();

        // While device sleeps: remove com.managed.drop from configuration, and replace com.managed.upgrade v10 -> v11.
        DB.sql("DELETE FROM configurationApplications WHERE configurationId = " + configId
                + " AND applicationId IN (SELECT id FROM applications WHERE pkg = 'com.managed.drop')");
        addAppVersionToConfig(configId, "com.managed.upgrade", 11, "https://mdm.example.test/upg11.apk");

        // Open-window check-in:
        // - managedDrop (removed) is retired as STALE_MANAGED_INSTALL_DETAIL and NEVER delivered
        // - managedOldVer (v10) is retired, freeing the unique slot so v11 is queued & delivered on this same check-in
        // - manualCmd (origin = 'user') is delivered untouched!
        nowMs.addAndGet(3 * DAY);
        AgentCheckInResponse resp = checkin(dev2, CAPS_FULL,
                "{\"quietInSec\":3600,\"quietForSec\":43200}", null);

        AgentCommand dropRow = commandDAO.findByDeviceAndId(dev2, managedDrop.getId());
        assertEquals("expired", dropRow.getStatus());
        assertEquals(AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL, dropRow.getDetail());

        AgentCommand oldVerRow = commandDAO.findByDeviceAndId(dev2, managedOldVer.getId());
        assertEquals("expired", oldVerRow.getStatus());
        assertEquals(AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL, oldVerRow.getDetail());

        Map<String, Integer> deliveredVersions = new HashMap<>();
        for (com.hmdm.rest.json.agent.AgentCommand c : resp.getCommands()) {
            if ("app.install".equals(c.getType())) {
                JsonNode p = c.getPayload();
                deliveredVersions.put(p.get("packageName").asText(), p.path("versionCode").asInt(0));
            }
        }
        assertFalse("removed config app must never be delivered", deliveredVersions.containsKey("com.managed.drop"));
        assertEquals("replaced config app delivers v11", Integer.valueOf(11), deliveredVersions.get("com.managed.upgrade"));
        AgentCommand manualRow = commandDAO.findByDeviceAndId(dev2, manualCmd.getId());
        assertEquals("manual install stays independent and is delivered (row status=" + manualRow.getStatus()
                        + ", detail=" + manualRow.getDetail() + ", origin=" + manualRow.getOrigin()
                        + ", pendingExpiresAt=" + manualRow.getPendingExpiresAt() + ", now=" + nowMs.get()
                        + ", delivered=" + deliveredVersions + ")",
                Integer.valueOf(1), deliveredVersions.get("com.manual.keep"));
        assertEquals("delivered", commandDAO.findByDeviceAndId(dev2, manualCmd.getId()).getStatus());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 7. Read-path projections: DeviceMapper (search & detail), DeviceResource, DeviceView, DeviceStateView, reach (S5)
    // ---------------------------------------------------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    public void readPathProjectionsExposeQuietWindow() throws Exception {
        int customerId = DB.customer();
        int userId = createAdminUser(customerId);
        int configId = DB.configuration(customerId, "proj-cfg");
        String dev = createDevice(customerId, configId, CAPS_FULL);

        long t0 = nowMs.get();
        checkin(dev, CAPS_FULL,
                "{\"powerMode\":\"adaptive\",\"quietInSec\":600,\"quietForSec\":36600}", null);
        Long expectedFrom = t0 + 600_000L;
        Long expectedUntil = t0 + 36_600_000L;

        loginAdmin(customerId, userId);

        // 1. DeviceMapper.getAllDevices / DeviceResource.getAllDevices -> DeviceView
        DeviceSearchRequest req = new DeviceSearchRequest();
        req.setCustomerId(customerId);
        req.setUserId(userId);
        req.setPageNum(1);
        req.setPageSize(50);
        req.setValue(dev);
        Response listResp = deviceResource.getAllDevices(req);
        assertEquals(Response.ResponseStatus.OK, listResp.getStatus());
        DeviceListView listView = (DeviceListView) listResp.getData();
        PaginatedData<DeviceView> page = listView.getDevices();
        assertEquals(1, page.getItems().size());
        DeviceView searchView = page.getItems().get(0);
        assertEquals(expectedFrom, searchView.getQuietFrom());
        assertEquals(expectedUntil, searchView.getQuietUntil());

        // 2. DeviceMapper.getDeviceByNumber / DeviceResource.getDevice -> DeviceView
        Response detailResp = deviceResource.getDevice(dev);
        assertEquals(Response.ResponseStatus.OK, detailResp.getStatus());
        DeviceView detailView = (DeviceView) detailResp.getData();
        assertEquals(expectedFrom, detailView.getQuietFrom());
        assertEquals(expectedUntil, detailView.getQuietUntil());

        // 3. AgentAdminResource.getState -> DeviceStateView
        Response stateResp = adminResource.getState(dev);
        assertEquals(Response.ResponseStatus.OK, stateResp.getStatus());
        DeviceStateView stateView = (DeviceStateView) stateResp.getData();
        assertEquals(expectedFrom, stateView.getQuietFrom());
        assertEquals(expectedUntil, stateView.getQuietUntil());

        // 4. AgentAdminResource.forceSync -> reach includes quietFrom/quietUntil
        Response syncResp = adminResource.forceSync(dev, null);
        assertEquals(Response.ResponseStatus.OK, syncResp.getStatus());
        Map<String, Object> reach = (Map<String, Object>) syncResp.getData();
        assertEquals("adaptive", reach.get("powerMode"));
        assertEquals(expectedFrom, reach.get("quietFrom"));
        assertEquals(expectedUntil, reach.get("quietUntil"));

        // Clear schedule via unscheduled check-in -> all read paths clear quietFrom/quietUntil back to null/omitted.
        SecurityContext.release();
        nowMs.set(t0 + 5_000L);
        checkin(dev, CAPS_FULL, "{\"powerMode\":\"adaptive\"}", null);

        loginAdmin(customerId, userId);
        DeviceView clearedDetail = (DeviceView) deviceResource.getDevice(dev).getData();
        assertNull(clearedDetail.getQuietFrom());
        assertNull(clearedDetail.getQuietUntil());
        DeviceStateView clearedState = (DeviceStateView) adminResource.getState(dev).getData();
        assertNull(clearedState.getQuietFrom());
        assertNull(clearedState.getQuietUntil());
        Map<String, Object> clearedReach = (Map<String, Object>) adminResource.forceSync(dev, null).getData();
        assertFalse(clearedReach.containsKey("quietFrom"));
        assertFalse(clearedReach.containsKey("quietUntil"));

        // Also verify DeviceMapper direct call returns null quiet window cleanly.
        Device direct = DB.get(DeviceMapper.class).getDeviceByNumber(dev);
        assertNull(direct.getQuietFrom());
        assertNull(direct.getQuietUntil());
    }
}
