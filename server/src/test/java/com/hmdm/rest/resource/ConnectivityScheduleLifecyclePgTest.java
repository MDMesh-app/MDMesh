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
import java.sql.Connection;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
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
    private AtomicBoolean failHashLookup;
    private java.util.concurrent.atomic.AtomicInteger failHashLookupCount;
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
        failHashLookup = new AtomicBoolean(false);
        failHashLookupCount = new java.util.concurrent.atomic.AtomicInteger(0);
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
            @Override public String sha256Hex(String url) throws IOException {
                if (failHashLookup.get() || failHashLookupCount.getAndUpdate(v -> v > 0 ? v - 1 : 0) > 0) {
                    throw new com.hmdm.util.InstallIntegrity.LookupFailedException(
                            "simulated transient lookup failure", new IOException("transient"));
                }
                if (url == null || !url.startsWith("https://mdm.example.test/")) {
                    return super.sha256Hex(url);
                }
                return HEX;
            }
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
        return insertPendingCommand(deviceNumber, type, payload, reqCap, createdAt, false);
    }

    private AgentCommand insertPendingCommand(String deviceNumber, String type, String payload,
                                              String reqCap, long createdAt, boolean configManaged) {
        AgentCommand cmd = new AgentCommand();
        cmd.setDeviceNumber(deviceNumber);
        cmd.setType(type);
        cmd.setPayload(payload);
        cmd.setRequiresCapability(reqCap);
        cmd.setStatus("pending");
        cmd.setCreatedAt(createdAt);
        if (configManaged) {
            assertTrue(rolloutDAO.insertConfigManagedInstallIfNotInFlight(cmd));
            return commandDAO.listPending(deviceNumber).stream()
                    .filter(c -> c.isConfigManaged() && payload.equals(c.getPayload()))
                    .findFirst().orElseThrow(AssertionError::new);
        }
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

        // --- Unassigned / missing configuration retires pending config.apply ---
        ConfigReconciler noConfigReconciler = new ConfigReconciler(
                new UnsecureDAO(null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                        "/tmp", 0, "x") {
                    @Override public Configuration getConfigurationById(Integer id) { return null; }
                },
                commandDAO,
                Fakes.noExtensionPoints());
        nowMs.addAndGet(MIN);
        assertNull(noConfigReconciler.claimFreshForDelivery(
                unsecureDAO.getDeviceByNumber(devHold), AgentCapabilityTokens.flatten(CAPS_FULL),
                revA, "0.7.1", "0.7.1", heldCmd, nowMs.get()));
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
    // 6. Managed install claim revalidation & 4-row provenance matrix (S7, P2 #8)
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void managedInstallClaimRevalidationAndReplacementWhilePreservingManual() throws Exception {
        int customerId = DB.customer();
        int userId = createAdminUser(customerId);
        int configId = DB.configuration(customerId, "app-reval-cfg");
        addConfigApp(customerId, configId, "com.managed.drop", 10, "https://mdm.example.test/drop.apk");
        addConfigApp(customerId, configId, "com.managed.upgrade", 10, "https://mdm.example.test/upg10.apk");

        // Confirm schedule in closed window so reconciler does not deliver yet.
        String dev2 = createDevice(customerId, configId, CAPS_FULL);
        checkin(dev2, CAPS_FULL, "{\"quietInSec\":0,\"quietForSec\":36000}", null);

        // Active rollout for the tagged-rollout row of the 4-row provenance matrix.
        AgentRollout rollout = new AgentRollout();
        rollout.setCustomerId(customerId);
        rollout.setTargetVersion("0.9.0");
        rollout.setPackageName("com.rollout.tagged");
        rollout.setApkUrl("https://mdm.example.test/rollout.apk");
        rollout.setApkSha256(HEX);
        rollout.setApkVersionCode(900);
        rollout.setStage("fleet");
        rollout.setCreatedAt(nowMs.get());
        rollout.setUpdatedAt(nowMs.get());
        rolloutDAO.insertRollout(rollout);

        // 4-row provenance matrix:
        // 1) Explicit configManaged = true (removed app + upgraded app) -> subject to retirement & replacement
        SecurityContext.release();
        AgentCommand managedDrop = insertPendingCommand(dev2, "app.install",
                "{\"url\":\"https://mdm.example.test/drop.apk\",\"packageName\":\"com.managed.drop\",\"versionCode\":10,\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", nowMs.get(), true);
        AgentCommand managedOldVer = insertPendingCommand(dev2, "app.install",
                "{\"url\":\"https://mdm.example.test/upg10.apk\",\"packageName\":\"com.managed.upgrade\",\"versionCode\":10,\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", nowMs.get(), true);
        // 2) Untagged historical server row (origin = 'server', rolloutId = null, configManaged = false) -> PRESERVED!
        AgentCommand legacyServerRow = insertPendingCommand(dev2, "app.install",
                "{\"url\":\"https://mdm.example.test/legacy.apk\",\"packageName\":\"com.legacy.server\",\"versionCode\":5,\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", nowMs.get(), false);
        // 3) Tagged rollout install (origin = 'server', rolloutId != null, configManaged = false) -> PRESERVED!
        AgentCommand rolloutCmd = new AgentCommand();
        rolloutCmd.setDeviceNumber(dev2);
        rolloutCmd.setType("app.install");
        rolloutCmd.setPayload("{\"url\":\"https://mdm.example.test/rollout.apk\",\"packageName\":\"com.rollout.tagged\",\"versionCode\":900,\"sha256\":\"" + HEX + "\"}");
        rolloutCmd.setRequiresCapability("app.silentInstall");
        rolloutCmd.setStatus("pending");
        rolloutCmd.setCreatedAt(nowMs.get());
        rolloutCmd.setRolloutId(rollout.getId());
        assertTrue(rolloutDAO.insertIfNotInFlight(rolloutCmd));
        // 4) Manual user install (origin = 'user', rolloutId = null, configManaged = false) -> PRESERVED!
        loginAdmin(customerId, userId);
        AgentCommand manualCmd = insertPendingCommand(dev2, "app.install",
                "{\"url\":\"https://mdm.example.test/keep.apk\",\"packageName\":\"com.manual.keep\",\"versionCode\":1,\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", nowMs.get(), false);
        SecurityContext.release();

        // While device sleeps: remove com.managed.drop from configuration, and replace com.managed.upgrade v10 -> v11.
        DB.sql("DELETE FROM configurationApplications WHERE configurationId = " + configId
                + " AND applicationId IN (SELECT id FROM applications WHERE pkg = 'com.managed.drop')");
        addAppVersionToConfig(configId, "com.managed.upgrade", 11, "https://mdm.example.test/upg11.apk");

        // Open-window check-in:
        // - managedDrop (configManaged=true, removed) -> retired as STALE_MANAGED_INSTALL_DETAIL, NEVER delivered
        // - managedOldVer (configManaged=true, v10) -> retired, freeing slot so v11 is queued & delivered
        // - legacyServerRow (origin='server', rolloutId=null, configManaged=false) -> PRESERVED & delivered
        // - rolloutCmd (rolloutId!=null) -> PRESERVED & delivered
        // - manualCmd (origin='user') -> PRESERVED & delivered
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
        assertFalse("removed config-managed app must never be delivered", deliveredVersions.containsKey("com.managed.drop"));
        assertEquals("replaced config-managed app delivers v11", Integer.valueOf(11), deliveredVersions.get("com.managed.upgrade"));
        assertEquals("untagged historical server row must be preserved and delivered",
                Integer.valueOf(5), deliveredVersions.get("com.legacy.server"));
        assertEquals("tagged rollout install must be preserved and delivered",
                Integer.valueOf(900), deliveredVersions.get("com.rollout.tagged"));
        assertEquals("manual install must be preserved and delivered",
                Integer.valueOf(1), deliveredVersions.get("com.manual.keep"));
        assertEquals("delivered", commandDAO.findByDeviceAndId(dev2, legacyServerRow.getId()).getStatus());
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

    // ---------------------------------------------------------------------------------------------------------
    // 8. Regression #1 (P1): Concurrent Retry apply racing claimFreshForDelivery never delivers withdrawn schedule B
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void concurrentRetryApplyCannotDeliverWithdrawnSchedule() throws Exception {
        int customerId = DB.customer();
        int userId = createAdminUser(customerId);
        int configId = DB.configuration(customerId, "race-retry-cfg");
        String dev = createDevice(customerId, configId, CAPS_FULL);
        Device device = unsecureDAO.getDeviceByNumber(dev);
        String revA = agentRevision(device, CAPS_FULL);
        checkin(dev, CAPS_FULL, "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + revA + "\"}", null);

        String schedB = "{\"window\":{\"days\":[1,2,3,4,5],\"startMinute\":435,\"endMinute\":945}}";
        String schedC = "{\"window\":{\"days\":[1,2,3,4,5,6],\"startMinute\":480,\"endMinute\":1020}}";

        // Case 1 (A -> B -> C): pending row holds stale C payload before lock, while a racing stale Retry apply
        // overwrites it with withdrawn B right before check-in's claim transaction acquires FOR NO KEY UPDATE.
        setConfigSchedule(customerId, userId, configId, schedB);
        String payloadB = DesiredConfigBuilder.toPayloadJson(
                configReconciler.currentDocument(unsecureDAO.getDeviceByNumber(dev)));
        assertEquals(ConfigReconciler.Retry.QUEUED,
                configReconciler.retryNow(unsecureDAO.getDeviceByNumber(dev), nowMs.get()));
        AgentCommand pending1 = commandDAO.listPending(dev).get(0);

        setConfigSchedule(customerId, userId, configId, schedC);
        String revC = agentRevision(unsecureDAO.getDeviceByNumber(dev), CAPS_FULL);
        String payloadC = DesiredConfigBuilder.toPayloadJson(
                configReconciler.currentDocument(unsecureDAO.getDeviceByNumber(dev)));
        // Pre-write C so stored.getPayload() matches freshPayload before lock (the old buggy fast path!).
        commandDAO.refreshPendingConfig(dev, payloadC, "0.7.1");
        AgentCommand staleRead1 = commandDAO.listPending(dev).get(0);
        assertEquals(payloadC, staleRead1.getPayload());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Connection holder = DB.connect()) {
            holder.setAutoCommit(false);
            // Concurrent stale Retry apply writes withdrawn B onto the pending row and holds the row lock.
            try (PreparedStatement ps = holder.prepareStatement(
                    "UPDATE agentCommand SET payload = ? WHERE id = ?")) {
                ps.setString(1, payloadB);
                ps.setInt(2, pending1.getId());
                assertEquals(1, ps.executeUpdate());
            }

            Future<AgentCommand> claimFuture = pool.submit(() -> configReconciler.claimFreshForDelivery(
                    unsecureDAO.getDeviceByNumber(dev), AgentCapabilityTokens.flatten(CAPS_FULL),
                    revA, "0.7.1", "0.7.1", staleRead1, nowMs.get() + MIN));
            // Give claim thread time to block on FOR NO KEY UPDATE of pending1.
            Thread.sleep(150L);
            assertFalse("claimFreshForDelivery must serialize on the row lock", claimFuture.isDone());
            holder.commit();

            AgentCommand claimed = claimFuture.get(10, TimeUnit.SECONDS);
            assertNotNull("must claim refreshed C", claimed);
            assertEquals("must deliver current C, NEVER withdrawn schedule B",
                    revC, ConfigReconcileDecision.revisionOf(claimed));
            assertEquals(revC, ConfigReconcileDecision.revisionOf(commandDAO.findByDeviceAndId(dev, pending1.getId())));
        } finally {
            pool.shutdownNow();
        }

        // Case 2 (A -> B -> A): concurrent stale Retry apply writes withdrawn B while config was reverted back to A.
        String dev2 = createDevice(customerId, configId, CAPS_FULL);
        setConfigSchedule(customerId, userId, configId, null);
        checkin(dev2, CAPS_FULL, "{\"agentVersion\":\"0.7.1\",\"appliedConfigRevision\":\"" + revA + "\"}", null);
        setConfigSchedule(customerId, userId, configId, schedB);
        assertEquals(ConfigReconciler.Retry.QUEUED,
                configReconciler.retryNow(unsecureDAO.getDeviceByNumber(dev2), nowMs.get()));
        AgentCommand pending2 = commandDAO.listPending(dev2).get(0);
        setConfigSchedule(customerId, userId, configId, null);

        ExecutorService pool2 = Executors.newFixedThreadPool(2);
        try (Connection holder = DB.connect()) {
            holder.setAutoCommit(false);
            try (PreparedStatement ps = holder.prepareStatement(
                    "UPDATE agentCommand SET payload = ? WHERE id = ?")) {
                ps.setString(1, payloadB);
                ps.setInt(2, pending2.getId());
                assertEquals(1, ps.executeUpdate());
            }
            Future<AgentCommand> claimFuture = pool2.submit(() -> configReconciler.claimFreshForDelivery(
                    unsecureDAO.getDeviceByNumber(dev2), AgentCapabilityTokens.flatten(CAPS_FULL),
                    revA, "0.7.1", "0.7.1", pending2, nowMs.get() + MIN));
            Thread.sleep(150L);
            assertFalse(claimFuture.isDone());
            holder.commit();

            assertNull("withdrawn B must be retired, never delivered", claimFuture.get(10, TimeUnit.SECONDS));
            AgentCommand after = commandDAO.findByDeviceAndId(dev2, pending2.getId());
            assertEquals("expired", after.getStatus());
            assertEquals(ConfigReconcileDecision.REDUNDANT_DETAIL, after.getDetail());
        } finally {
            pool2.shutdownNow();
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // 9. Regression #2 (P1): Reverse-ID concurrent expireStale vs activation extension never deadlocks
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void concurrentExpireStaleAndActivationExtensionNeverDeadlocksOnReverseIds() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "deadlock-cfg");
        Set<String> tokens = AgentCapabilityTokens.flatten(CAPS_FULL);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 15; round++) {
                String dev = createDevice(customerId, configId, CAPS_FULL);
                long t0 = nowMs.get();
                // Insert rows in reverse expiry / heap order (lower ID updated so heap tuple sits after higher ID).
                AgentCommand c1 = insertPendingCommand(dev, "device.lock", "{\"r\":1}", "device.lock", t0 - 30 * MIN);
                AgentCommand c2 = insertPendingCommand(dev, "device.lock", "{\"r\":2}", "device.lock", t0 - 30 * MIN);
                AgentCommand c3 = insertPendingCommand(dev, "device.lock", "{\"r\":3}", "device.lock", t0 - 30 * MIN);
                // Force reverse physical heap order on c1/c2 and set explicit boundary deadlines so both queries scan overlapping rows.
                DB.sql("UPDATE agentCommand SET detail = 'bump' WHERE id = " + c1.getId());
                if (round % 2 == 0) {
                    DB.sql("UPDATE agentCommand SET pendingExpiresAt = " + (t0 - 1L) + " WHERE id = " + c2.getId());
                } else {
                    DB.sql("UPDATE agentCommand SET pendingExpiresAt = " + (t0 - 1L) + " WHERE id = " + c1.getId());
                }

                // Deterministic lock-order proof on round 0: hold c3 locked while both expireStale and activation run.
                if (round == 0) {
                    try (Connection holder = DB.connect()) {
                        holder.setAutoCommit(false);
                        try (PreparedStatement ps = holder.prepareStatement(
                                "SELECT id FROM agentCommand WHERE id = ? FOR NO KEY UPDATE")) {
                            ps.setInt(1, c3.getId());
                            ps.executeQuery().close();
                        }
                        Future<?> fExpire = pool.submit(() -> commandDAO.expireStale(dev,
                                AgentCommandDAO.DEFAULT_PENDING_TTL_MS, AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS,
                                tokens, t0 + 40 * MIN));
                        Future<?> fExtend = pool.submit(() -> commandDAO.extendPendingForScheduleActivation(dev, t0));
                        Thread.sleep(150L);
                        holder.commit();
                        fExpire.get(10, TimeUnit.SECONDS);
                        fExtend.get(10, TimeUnit.SECONDS);
                    }
                    continue;
                }

                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<?> fExpire = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    commandDAO.expireStale(dev, AgentCommandDAO.DEFAULT_PENDING_TTL_MS,
                            AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS, tokens, t0 + 40 * MIN);
                    return null;
                });
                Future<?> fExtend = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    commandDAO.extendPendingForScheduleActivation(dev, t0);
                    return null;
                });
                fExpire.get(10, TimeUnit.SECONDS);
                fExtend.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // 10. Regression #3 (P1): Enqueue racing activation retains 7d deadline & extension failure rolls back cleanly
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void enqueueRacingActivationRetainsSevenDayDeadlineAndExtensionFailureRecovers() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "race-act-cfg");
        String dev = createDevice(customerId, configId, CAPS_FULL);
        long t0 = nowMs.get();

        // Active rollout for RolloutDAO.insertIfNotInFlight concurrency check.
        AgentRollout rollout = new AgentRollout();
        rollout.setCustomerId(customerId);
        rollout.setTargetVersion("0.9.1");
        rollout.setPackageName("com.race.rollout");
        rollout.setApkUrl("https://mdm.example.test/race.apk");
        rollout.setApkSha256(HEX);
        rollout.setApkVersionCode(910);
        rollout.setStage("fleet");
        rollout.setCreatedAt(t0);
        rollout.setUpdatedAt(t0);
        rolloutDAO.insertRollout(rollout);

        // Part A: Pause activation inside its @Transactional devices FOR NO KEY UPDATE boundary; concurrent
        // AgentCommandDAO.insert and RolloutDAO.insertIfNotInFlight must block on devices FOR SHARE and see the
        // committed confirmed schedule, getting 7-day deadlines (never 60-min!).
        CountDownLatch insideActivation = new CountDownLatch(1);
        CountDownLatch releaseActivation = new CountDownLatch(1);
        DeviceState activationRow = new DeviceState();
        activationRow.setDeviceNumber(dev);
        activationRow.setUpdatedAt(t0);

        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<AgentCommandDAO.CheckInSnapshotResult> actFuture = pool.submit(() ->
                    commandDAO.applyCheckInSnapshot(dev, CAPS_FULL, activationRow, t0,
                            true, false, t0 + 3_600_000L, t0 + 43_200_000L,
                            AgentCommandDAO.DEFAULT_PENDING_TTL_MS, AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS,
                            () -> {
                                insideActivation.countDown();
                                try {
                                    assertTrue(releaseActivation.await(10, TimeUnit.SECONDS));
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                    throw new RuntimeException(e);
                                }
                            }));

            assertTrue("activation must reach devices-locked boundary", insideActivation.await(10, TimeUnit.SECONDS));

            Future<AgentCommand> lockFuture = pool.submit(() ->
                    insertPendingCommand(dev, "device.lock", "{}", "device.lock", t0 + 1_000L));
            Future<Boolean> rolloutFuture = pool.submit(() -> {
                AgentCommand rCmd = new AgentCommand();
                rCmd.setDeviceNumber(dev);
                rCmd.setType("app.install");
                rCmd.setPayload("{\"url\":\"https://mdm.example.test/race.apk\",\"packageName\":\"com.race.rollout\",\"versionCode\":910,\"sha256\":\"" + HEX + "\"}");
                rCmd.setRequiresCapability("app.silentInstall");
                rCmd.setStatus("pending");
                rCmd.setCreatedAt(t0 + 1_000L);
                rCmd.setRolloutId(rollout.getId());
                return rolloutDAO.insertIfNotInFlight(rCmd);
            });

            Thread.sleep(150L);
            assertFalse("AgentCommandDAO.insert must wait on devices FOR SHARE", lockFuture.isDone());
            assertFalse("RolloutDAO.insertIfNotInFlight must wait on devices FOR SHARE", rolloutFuture.isDone());

            releaseActivation.countDown();
            assertTrue(actFuture.get(10, TimeUnit.SECONDS).isScheduleActivated());
            AgentCommand racingLock = lockFuture.get(10, TimeUnit.SECONDS);
            assertTrue(rolloutFuture.get(10, TimeUnit.SECONDS));

            assertEquals("racing AgentCommandDAO.insert must receive 7d deadline",
                    Long.valueOf(t0 + 1_000L + 7 * DAY),
                    commandDAO.findByDeviceAndId(dev, racingLock.getId()).getPendingExpiresAt());
            AgentCommand racingRollout = commandDAO.listPending(dev).stream()
                    .filter(c -> "app.install".equals(c.getType())).findFirst().orElseThrow(AssertionError::new);
            assertEquals("racing RolloutDAO.insertIfNotInFlight must receive 7d deadline",
                    Long.valueOf(t0 + 1_000L + 7 * DAY), racingRollout.getPendingExpiresAt());
        } finally {
            releaseActivation.countDown();
            pool.shutdownNow();
        }

        // Part B: Simulated failure during activation extension rolls back device_state activation so the next
        // scheduled check-in cleanly activates and extends the pending command to 7 days.
        String devRecover = createDevice(customerId, configId, CAPS_FULL);
        AgentCommand preLock = insertPendingCommand(devRecover, "device.lock", "{}", "device.lock", t0);
        assertEquals(Long.valueOf(t0 + 60 * MIN), preLock.getPendingExpiresAt());

        DeviceState failingRow = new DeviceState();
        failingRow.setDeviceNumber(devRecover);
        failingRow.setUpdatedAt(t0 + 5 * MIN);
        try {
            commandDAO.applyCheckInSnapshot(devRecover, CAPS_FULL, failingRow, t0 + 5 * MIN,
                    true, true, t0 + 5 * MIN, t0 + 5 * MIN + 36_000_000L,
                    AgentCommandDAO.DEFAULT_PENDING_TTL_MS, AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS,
                    () -> { throw new RuntimeException("simulated activation extension failure"); });
            fail("Expected simulated extension failure");
        } catch (RuntimeException expected) {
            assertTrue(expected.getMessage().contains("simulated activation extension failure"));
        }

        assertNull("failed activation must roll back device_state write", commandDAO.getState(devRecover));
        assertEquals("pending lock still at 60m after rolled-back activation",
                Long.valueOf(t0 + 60 * MIN),
                commandDAO.findByDeviceAndId(devRecover, preLock.getId()).getPendingExpiresAt());

        // Next scheduled check-in recovers cleanly and extends preLock to 7 days!
        nowMs.set(t0 + 6 * MIN);
        AgentCheckInResponse recovered = checkin(devRecover, CAPS_FULL,
                "{\"battery\":85,\"quietInSec\":0,\"quietForSec\":36000}", null);
        assertNotNull(commandDAO.getState(devRecover).getQuietFrom());
        assertEquals("next scheduled check-in must recover and extend pending lock to 7d",
                Long.valueOf(t0 + 7 * DAY),
                commandDAO.findByDeviceAndId(devRecover, preLock.getId()).getPendingExpiresAt());
        assertTrue(recovered.getCommands().stream().anyMatch(c -> AgentResource.wireId(preLock).equals(c.getCommandId())));
    }

    // ---------------------------------------------------------------------------------------------------------
    // 11. Regression #4 (P1): Concurrent device reassignment never delivers old config or old-config APK
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void concurrentDeviceReassignmentNeverDeliversOldConfigOrOldConfigApk() throws Exception {
        int customerId = DB.customer();
        int userId = createAdminUser(customerId);
        int cfgA = DB.configuration(customerId, "reassign-cfg-A");
        int cfgB = DB.configuration(customerId, "reassign-cfg-B");
        setConfigSchedule(customerId, userId, cfgA,
                "{\"window\":{\"days\":[1,2,3,4,5],\"startMinute\":420,\"endMinute\":900}}");
        setConfigSchedule(customerId, userId, cfgB,
                "{\"window\":{\"days\":[1,2,3,4,5,6],\"startMinute\":540,\"endMinute\":1080}}");
        addConfigApp(customerId, cfgA, "com.only.cfga", 10, "https://mdm.example.test/cfga.apk");
        addConfigApp(customerId, cfgB, "com.only.cfgb", 20, "https://mdm.example.test/cfgb.apk");

        // Scenario A: Reassignment held uncommitted while check-in blocks on devices FOR NO KEY UPDATE, then commits.
        String dev = createDevice(customerId, cfgA, CAPS_FULL);
        Device probeB = new Device();
        probeB.setNumber(dev);
        probeB.setCustomerId(customerId);
        probeB.setConfigurationId(cfgB);
        String revB = agentRevision(probeB, CAPS_FULL);
        String revA = agentRevision(unsecureDAO.getDeviceByNumber(dev), CAPS_FULL);
        assertFalse(revA.equals(revB));

        // Pre-queue stale cfgA config.apply and cfgA config-managed app.install.
        AgentCommand staleCfgApply = insertPendingCommand(dev, DesiredConfigBuilder.COMMAND_TYPE,
                DesiredConfigBuilder.toPayloadJson(configReconciler.currentDocument(unsecureDAO.getDeviceByNumber(dev))),
                DesiredConfigBuilder.CAPABILITY, nowMs.get());
        AgentCommand staleCfgApp = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://mdm.example.test/cfga.apk\",\"packageName\":\"com.only.cfga\",\"versionCode\":10,\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", nowMs.get(), true);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Connection reassignTx = DB.connect()) {
            reassignTx.setAutoCommit(false);
            try (PreparedStatement ps = reassignTx.prepareStatement(
                    "UPDATE devices SET configurationId = ? WHERE number = ?")) {
                ps.setInt(1, cfgB);
                ps.setString(2, dev);
                assertEquals(1, ps.executeUpdate());
            }

            // Check-in loads stale Device (cfgA) before blocking on applyCheckInSnapshot's devices FOR NO KEY UPDATE.
            Future<AgentCheckInResponse> checkinFuture = pool.submit(() ->
                    checkin(dev, CAPS_FULL, "{\"agentVersion\":\"0.7.1\"}", null));
            Thread.sleep(150L);
            assertFalse("check-in must wait for uncommitted device reassignment", checkinFuture.isDone());
            reassignTx.commit();

            AgentCheckInResponse resp = checkinFuture.get(10, TimeUnit.SECONDS);
            com.hmdm.rest.json.agent.AgentCommand deliveredCfg = resp.getCommands().stream()
                    .filter(c -> DesiredConfigBuilder.COMMAND_TYPE.equals(c.getType()))
                    .findFirst().orElseThrow(AssertionError::new);
            assertEquals("must deliver cfgB revision, NEVER old cfgA",
                    revB, deliveredCfg.getPayload().get("revision").asText());

            Set<String> deliveredPkgs = resp.getCommands().stream()
                    .filter(c -> "app.install".equals(c.getType()))
                    .map(c -> c.getPayload().get("packageName").asText())
                    .collect(Collectors.toSet());
            assertFalse("old cfgA APK must NEVER be delivered", deliveredPkgs.contains("com.only.cfga"));
            assertTrue("new cfgB APK must be delivered", deliveredPkgs.contains("com.only.cfgb"));
            assertEquals("expired", commandDAO.findByDeviceAndId(dev, staleCfgApp.getId()).getStatus());
            assertEquals(AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL,
                    commandDAO.findByDeviceAndId(dev, staleCfgApp.getId()).getDetail());
            assertEquals("delivered", commandDAO.findByDeviceAndId(dev, staleCfgApply.getId()).getStatus());
        } finally {
            pool.shutdownNow();
        }

        // Scenario B: Reassignment committed right between reconcile/listPending and delivery claim (stale Device arg).
        String dev2 = createDevice(customerId, cfgA, CAPS_FULL);
        Device staleDeviceA = unsecureDAO.getDeviceByNumber(dev2);
        assertEquals(Integer.valueOf(cfgA), staleDeviceA.getConfigurationId());
        AgentCommand pendingCfgA = insertPendingCommand(dev2, DesiredConfigBuilder.COMMAND_TYPE,
                DesiredConfigBuilder.toPayloadJson(configReconciler.currentDocument(staleDeviceA)),
                DesiredConfigBuilder.CAPABILITY, nowMs.get());
        AgentCommand pendingApkA = insertPendingCommand(dev2, "app.install",
                "{\"url\":\"https://mdm.example.test/cfga.apk\",\"packageName\":\"com.only.cfga\",\"versionCode\":10,\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", nowMs.get(), true);

        // Reassign device in DB while caller still holds staleDeviceA in memory.
        DB.sql("UPDATE devices SET configurationId = " + cfgB + " WHERE number = '" + dev2 + "'");

        AgentCommand claimedCfg = configReconciler.claimFreshForDelivery(
                staleDeviceA, AgentCapabilityTokens.flatten(CAPS_FULL), null, "0.7.1", null, pendingCfgA, nowMs.get() + MIN);
        assertNotNull(claimedCfg);
        assertEquals("claimFreshForDelivery must reload freshDevice and deliver cfgB",
                revB, ConfigReconcileDecision.revisionOf(claimedCfg));

        assertNull("claimValidatedManagedInstall must reload freshDevice and retire cfgA APK",
                appReconciler.claimValidatedManagedInstall(staleDeviceA, pendingApkA, nowMs.get() + MIN));
        assertEquals("expired", commandDAO.findByDeviceAndId(dev2, pendingApkA.getId()).getStatus());
        assertEquals(AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL,
                commandDAO.findByDeviceAndId(dev2, pendingApkA.getId()).getDetail());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 12. Regression #5 (P1): Managed install replacement validates versionCode=0->11 AND same-version URL/SHA-256
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void managedInstallReplacementValidatesVersionZeroAndInPlaceUrlHashChanges() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "replace-apk-cfg");
        String hashOld = "11".repeat(32);
        String hashNew = "22".repeat(32);

        // Case (a): versionCode = 0 -> 11
        int vZeroId = addConfigApp(customerId, configId, "com.replace.zero", 0, "https://cdn.example.net/old.apk");
        DB.sql("UPDATE applicationVersions SET apkHash = '" + hashOld + "' WHERE id = " + vZeroId);

        // Case (b): versionCode = 17 with in-place URL + SHA-256 change on the SAME applicationVersion row
        int v17Id = addConfigApp(customerId, configId, "com.replace.v17", 17, "https://cdn.example.net/v17-old.apk");
        DB.sql("UPDATE applicationVersions SET apkHash = '" + hashOld + "' WHERE id = " + v17Id);

        String dev = createDevice(customerId, configId, CAPS_FULL);
        // Queue both managed installs while device sleeps in closed window, or insert directly as AppReconciler would:
        checkin(dev, CAPS_FULL, "{\"quietInSec\":0,\"quietForSec\":36000}", null);
        // Note: closed window deferred enqueue, so let's queue them as pending configManaged=true installs matching initial config:
        AgentCommand pendingZero = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://cdn.example.net/old.apk\",\"packageName\":\"com.replace.zero\",\"sha256\":\"" + hashOld + "\"}",
                "app.silentInstall", nowMs.get(), true);
        AgentCommand pendingV17 = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://cdn.example.net/v17-old.apk\",\"packageName\":\"com.replace.v17\",\"versionCode\":17,\"sha256\":\"" + hashOld + "\"}",
                "app.silentInstall", nowMs.get(), true);

        // Replace versionCode=0 with versionCode=11 (new version row) AND replace v17 URL+SHA-256 in place (same row!).
        int v11Id = addAppVersionToConfig(configId, "com.replace.zero", 11, "https://cdn.example.net/new11.apk");
        DB.sql("UPDATE applicationVersions SET apkHash = '" + hashNew + "' WHERE id = " + v11Id);
        DB.sql("UPDATE applicationVersions SET url = 'https://cdn.example.net/v17-new.apk', apkHash = '" + hashNew
                + "' WHERE id = " + v17Id);

        // Open-window check-in: BOTH obsolete installs must be retired and BOTH fresh replacements delivered!
        nowMs.addAndGet(5 * MIN);
        AgentCheckInResponse resp = checkin(dev, CAPS_FULL, "{\"quietInSec\":3600,\"quietForSec\":43200}", null);

        assertEquals("expired", commandDAO.findByDeviceAndId(dev, pendingZero.getId()).getStatus());
        assertEquals(AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL,
                commandDAO.findByDeviceAndId(dev, pendingZero.getId()).getDetail());
        assertEquals("expired", commandDAO.findByDeviceAndId(dev, pendingV17.getId()).getStatus());
        assertEquals(AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL,
                commandDAO.findByDeviceAndId(dev, pendingV17.getId()).getDetail());

        Map<String, JsonNode> delivered = new HashMap<>();
        for (com.hmdm.rest.json.agent.AgentCommand c : resp.getCommands()) {
            if ("app.install".equals(c.getType())) {
                delivered.put(c.getPayload().get("packageName").asText(), c.getPayload());
            }
        }
        assertEquals(11, delivered.get("com.replace.zero").get("versionCode").asInt());
        assertEquals("https://cdn.example.net/new11.apk", delivered.get("com.replace.zero").get("url").asText());
        assertEquals(hashNew, delivered.get("com.replace.zero").get("sha256").asText());

        assertEquals(17, delivered.get("com.replace.v17").get("versionCode").asInt());
        assertEquals("https://cdn.example.net/v17-new.apk", delivered.get("com.replace.v17").get("url").asText());
        assertEquals(hashNew, delivered.get("com.replace.v17").get("sha256").asText());

        // Also test in-place URL/SHA-256 replacement when appsRevision ALREADY equals current!
        String devSteady = createDevice(customerId, configId, CAPS_FULL);
        checkin(devSteady, CAPS_FULL, "{\"quietInSec\":0,\"quietForSec\":36000}", null);
        String steadyRev = AppReconcileDecision.revision(configId, unsecureDAO.getConfigurationInstallVersionIds(configId));
        commandDAO.updateAppsRevision(devSteady, steadyRev);
        AgentCommand staleSteadyV17 = insertPendingCommand(devSteady, "app.install",
                "{\"url\":\"https://cdn.example.net/v17-old.apk\",\"packageName\":\"com.replace.v17\",\"versionCode\":17,\"sha256\":\"" + hashOld + "\"}",
                "app.silentInstall", nowMs.get(), true);
        nowMs.addAndGet(MIN);
        AgentCheckInResponse steadyResp = checkin(devSteady, CAPS_FULL, "{\"quietInSec\":3600,\"quietForSec\":43200}", null);
        assertEquals("expired", commandDAO.findByDeviceAndId(devSteady, staleSteadyV17.getId()).getStatus());
        JsonNode steadyDelivered = steadyResp.getCommands().stream()
                .filter(c -> "app.install".equals(c.getType())
                        && "com.replace.v17".equals(c.getPayload().get("packageName").asText()))
                .map(com.hmdm.rest.json.agent.AgentCommand::getPayload)
                .findFirst().orElseThrow(AssertionError::new);
        assertEquals("https://cdn.example.net/v17-new.apk", steadyDelivered.get("url").asText());
        assertEquals(hashNew, steadyDelivered.get("sha256").asText());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 13. Regression #6 (P2): Older non-capable report preserves 7d retention & genuine downgrade reconfirms activation
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void olderNonCapableReportPreservesRetentionAndGenuineDowngradeReconfirmsActivation() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "mono-caps-cfg");
        String dev = createDevice(customerId, configId, CAPS_FULL);
        long t0 = nowMs.get();

        // Newer scheduled snapshot at t0 + 10s.
        nowMs.set(t0 + 10_000L);
        checkin(dev, CAPS_FULL, "{\"battery\":80,\"quietInSec\":3600,\"quietForSec\":43200}", null);
        Long expectedQuietFrom = t0 + 10_000L + 3_600_000L;
        assertEquals(expectedQuietFrom, commandDAO.getState(dev).getQuietFrom());

        // Older out-of-order non-capable report at t0 (with state AND without state): must NOT downgrade capabilities
        // or retention!
        nowMs.set(t0);
        checkin(dev, CAPS_NO_SCHEDULE, "{\"battery\":10}", null);
        assertEquals(expectedQuietFrom, commandDAO.getState(dev).getQuietFrom());
        assertTrue("older report must not overwrite newer capabilities",
                AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY,
                        AgentCapabilityTokens.flatten(commandDAO.getDeviceCapabilities(dev))));
        checkin(dev, CAPS_NO_SCHEDULE, null, null);
        assertTrue("older stateless report must not overwrite newer capabilities",
                AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY,
                        AgentCapabilityTokens.flatten(commandDAO.getDeviceCapabilities(dev))));

        AgentCommand lockAfterOlder = insertPendingCommand(dev, "device.lock", "{}", "device.lock", t0 + 11_000L);
        assertEquals("next lock must still receive 7d retention after older non-capable report",
                Long.valueOf(t0 + 11_000L + 7 * DAY), lockAfterOlder.getPendingExpiresAt());

        // Genuine newer capability downgrade WITHOUT state at t0 + 20s -> drops schedule eligibility to 60m.
        nowMs.set(t0 + 20_000L);
        checkin(dev, CAPS_NO_SCHEDULE, null, null);
        assertFalse(AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY,
                AgentCapabilityTokens.flatten(commandDAO.getDeviceCapabilities(dev))));
        assertEquals("stateless downgrade leaves device_state untouched",
                expectedQuietFrom, commandDAO.getState(dev).getQuietFrom());

        AgentCommand lockWhileDowngraded = insertPendingCommand(dev, "device.lock", "{}", "device.lock", t0 + 21_000L);
        assertEquals("command queued after genuine capability downgrade gets 60m",
                Long.valueOf(t0 + 21_000L + 60 * MIN), lockWhileDowngraded.getPendingExpiresAt());

        // Schedule reconfirmation at t0 + 30s must trigger activation extension and extend lockWhileDowngraded to 7d!
        nowMs.set(t0 + 30_000L);
        checkin(dev, CAPS_FULL, "{\"battery\":79,\"quietInSec\":0,\"quietForSec\":36000}", null);
        assertEquals("reconfirmation after genuine downgrade must extend queued command to 7d",
                Long.valueOf(t0 + 21_000L + 7 * DAY),
                commandDAO.findByDeviceAndId(dev, lockWhileDowngraded.getId()).getPendingExpiresAt());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 14. Regression #7 (P2): Activation extension excludes legacy NULL deadlines and exact-cutoff commands
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void activationExtensionExcludesLegacyNullAndExactCutoffRows() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "ext-cutoff-cfg");
        String dev = createDevice(customerId, configId, CAPS_FULL);
        long t0 = nowMs.get();

        // 1) Legacy pre-migration row (pendingExpiresAt IS NULL, live under 60m fallback)
        AgentCommand legacyNull = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://mdm.example.test/leg1.apk\",\"packageName\":\"com.leg.null\",\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", t0 - 10 * MIN);
        DB.sql("UPDATE agentCommand SET pendingExpiresAt = NULL WHERE id = " + legacyNull.getId());

        // 2) Exact-cutoff row (pendingExpiresAt == t0)
        AgentCommand exactCutoff = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://mdm.example.test/leg2.apk\",\"packageName\":\"com.leg.cutoff\",\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", t0 - 60 * MIN);
        assertEquals(Long.valueOf(t0), exactCutoff.getPendingExpiresAt());

        // 3) Live normal row (pendingExpiresAt == t0 + 50m > t0)
        AgentCommand liveNormal = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://mdm.example.test/leg3.apk\",\"packageName\":\"com.leg.live\",\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", t0 - 10 * MIN);
        assertEquals(Long.valueOf(t0 + 50 * MIN), liveNormal.getPendingExpiresAt());

        // Closed-window schedule activation at exact now = t0 (all three app.install rows stay pending).
        nowMs.set(t0);
        checkin(dev, CAPS_FULL, "{\"battery\":85,\"quietInSec\":0,\"quietForSec\":36000}", null);

        AgentCommand afterNull = commandDAO.findByDeviceAndId(dev, legacyNull.getId());
        assertEquals("pending", afterNull.getStatus());
        assertNull("legacy pendingExpiresAt IS NULL row must NOT be extended", afterNull.getPendingExpiresAt());

        AgentCommand afterCutoff = commandDAO.findByDeviceAndId(dev, exactCutoff.getId());
        assertEquals("pending", afterCutoff.getStatus());
        assertEquals("exact-cutoff (pendingExpiresAt == now) row must NOT be extended",
                Long.valueOf(t0), afterCutoff.getPendingExpiresAt());

        AgentCommand afterLive = commandDAO.findByDeviceAndId(dev, liveNormal.getId());
        assertEquals("pending", afterLive.getStatus());
        assertEquals("strictly live (pendingExpiresAt > now) row MUST be extended to createdAt + 7d",
                Long.valueOf(t0 - 10 * MIN + 7 * DAY), afterLive.getPendingExpiresAt());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 15. Round 2 Regression #1 (P1): Activation (expireStale + extend) vs concurrent expireStale never deadlocks
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void activationExpireAndExtendNeverDeadlocksWithConcurrentExpireStale() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "act-exp-deadlock-cfg");
        Set<String> tokens = AgentCapabilityTokens.flatten(CAPS_FULL);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 20; round++) {
                String dev = createDevice(customerId, configId, CAPS_FULL);
                long t0 = nowMs.get() + round * DAY;
                // lowId is still live at t0 (needs extension during activation) AND expired at t0 + 2h (concurrent expireStale).
                // highId is ALREADY expired at t0 (expired during activation AND by concurrent expireStale).
                // Previously: activation locked highId (expireStale) then lowId (extend), while concurrent expireStale
                // locked lowId then highId -> PostgreSQL deadlock 40P01!
                AgentCommand lowId = insertPendingCommand(dev, "device.lock", "{}", "device.lock", t0 - 10 * MIN);
                AgentCommand highId = insertPendingCommand(dev, "device.wipe", "{}", "device.wipe", t0 - 70 * MIN);
                assertTrue(lowId.getId() < highId.getId());

                DeviceState stateRow = new DeviceState();
                stateRow.setDeviceNumber(dev);
                stateRow.setUpdatedAt(t0);

                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<AgentCommandDAO.CheckInSnapshotResult> actFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return commandDAO.applyCheckInSnapshot(dev, CAPS_FULL, stateRow, t0,
                            true, true, t0, t0 + 10 * HOUR,
                            AgentCommandDAO.DEFAULT_PENDING_TTL_MS, AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS);
                });
                Future<Void> expFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    commandDAO.expireStale(dev, AgentCommandDAO.DEFAULT_PENDING_TTL_MS,
                            AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS, tokens, t0 + 2 * HOUR);
                    return null;
                });

                AgentCommandDAO.CheckInSnapshotResult snap = actFuture.get(15, TimeUnit.SECONDS);
                expFuture.get(15, TimeUnit.SECONDS);
                assertTrue(snap.isScheduleActivated());
                assertEquals("expired", commandDAO.findByDeviceAndId(dev, highId.getId()).getStatus());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // 16. Round 2 Regression #2 (P1): Activation vs concurrent kiosk.exit delivery never deadlocks
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void activationNeverDeadlocksWithConcurrentKioskDelivery() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "act-kiosk-deadlock-cfg");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 20; round++) {
                String dev = createDevice(customerId, configId, CAPS_FULL);
                long t0 = nowMs.get() + round * DAY;
                // Seed existing device_state row (unscheduled) so both activation upsert and kiosk advanceKioskGeneration
                // contend on the same device_state row AND agentCommand rows.
                DeviceState init = new DeviceState();
                init.setDeviceNumber(dev);
                init.setUpdatedAt(t0 - MIN);
                commandDAO.upsertState(init);

                AgentCommand kioskExit = insertPendingCommand(dev, "kiosk.exit", "{}", "kiosk.exit", t0 - 5 * MIN);
                AgentCommand lock = insertPendingCommand(dev, "device.lock", "{}", "device.lock", t0 - 5 * MIN);

                DeviceState actState = new DeviceState();
                actState.setDeviceNumber(dev);
                actState.setUpdatedAt(t0);

                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<AgentCommandDAO.CheckInSnapshotResult> actFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return commandDAO.applyCheckInSnapshot(dev, CAPS_FULL, actState, t0,
                            true, true, t0, t0 + 10 * HOUR,
                            AgentCommandDAO.DEFAULT_PENDING_TTL_MS, AgentCommandDAO.DEFAULT_DELIVERED_TTL_MS);
                });
                Future<AgentCommand> kioskFuture = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return commandDAO.claimForDelivery(kioskExit, t0);
                });

                AgentCommandDAO.CheckInSnapshotResult snap = actFuture.get(15, TimeUnit.SECONDS);
                AgentCommand claimed = kioskFuture.get(15, TimeUnit.SECONDS);
                assertTrue(snap.isScheduleActivated());
                assertNotNull(claimed);
                assertEquals("delivered", commandDAO.findByDeviceAndId(dev, kioskExit.getId()).getStatus());
                assertEquals(Long.valueOf(t0 - 5 * MIN + 7 * DAY),
                        commandDAO.findByDeviceAndId(dev, lock.getId()).getPendingExpiresAt());
                assertNotNull(commandDAO.getState(dev).getQuietFrom());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // 17. Round 2 Regression #3 (P1): claimFreshConfigApply never reads a torn hybrid configuration across tables
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void claimFreshConfigApplyNeverDeliversTornHybridOnAtomicConfigSave() throws Exception {
        int customerId = DB.customer();
        int userId = createAdminUser(customerId);
        int configId = DB.configuration(customerId, "torn-read-cfg");
        int appVersionId = addConfigApp(customerId, configId, "com.camera.app", 1, "https://mdm.example.test/cam.apk");
        int appId = DB.scalar("SELECT applicationId FROM applicationVersions WHERE id = " + appVersionId);
        loginAdmin(customerId, userId);

        // Save R1: checkInSchedule PRESENT + CAMERA = grant.
        Configuration cfg1 = configurationDAO.getConfigurationByIdFull(configId);
        ObjectNode policiesWithSched = JSON.createObjectNode();
        policiesWithSched.set(CorePolicies.KEY_CHECK_IN_SCHEDULE,
                JSON.readTree("{\"window\":{\"days\":[1,2,3,4,5],\"startMinute\":480,\"endMinute\":1080}}"));
        cfg1.setPolicies(policiesWithSched);
        com.hmdm.persistence.domain.ManagedAppPermission grantCam = new com.hmdm.persistence.domain.ManagedAppPermission();
        grantCam.setApplicationId(appId);
        grantCam.setPermission("android.permission.CAMERA");
        grantCam.setState("grant");
        cfg1.setManagedAppPermissions(Collections.singletonList(grantCam));
        configurationDAO.updateConfiguration(cfg1);

        String capsWithPerms = "{\"device\":[\"configApply\",\"connectivitySchedule\"],"
                + "\"appManagement\":[\"silentInstall\",\"runtimePermissions\"]}";
        String dev = createDevice(customerId, configId, capsWithPerms);
        Device d = unsecureDAO.getDeviceByNumber(dev);
        Set<String> tokens = AgentCapabilityTokens.flatten(capsWithPerms);
        String revR1 = configReconciler.currentDocument(d).getRevision();

        // Queue a pending config.apply with stale revision so claimFreshForDelivery must rebuild & claim.
        AgentCommand pending = insertPendingCommand(dev, DesiredConfigBuilder.COMMAND_TYPE,
                "{\"revision\":\"" + "1".repeat(64) + "\"}", DesiredConfigBuilder.CAPABILITY, nowMs.get());

        // Intercept UnsecureDAO.getManagedAppPermissions right between reading configurations (policies) and
        // reading managedAppPermissions, and commit an atomic R2 save (schedule REMOVED + CAMERA = deny)!
        CountDownLatch beforePermsRead = new CountDownLatch(1);
        CountDownLatch configSaveCommitted = new CountDownLatch(1);
        AtomicBoolean intercepted = new AtomicBoolean(false);
        UnsecureDAO wrappingUnsecure = new UnsecureDAO(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, "/tmp", 0, "x") {
            @Override public Configuration getConfigurationById(Integer id) {
                return unsecureDAO.getConfigurationById(id);
            }
            @Override public List<com.hmdm.persistence.domain.ManagedAppPermission> getManagedAppPermissions(Integer id) {
                if (intercepted.compareAndSet(false, true)) {
                    beforePermsRead.countDown();
                    try {
                        assertTrue("atomic R2 save must commit while claim pauses",
                                configSaveCommitted.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                }
                return unsecureDAO.getManagedAppPermissions(id);
            }
            @Override public List<Application> getPlainConfigurationAppsOptimized(Integer id) {
                return unsecureDAO.getPlainConfigurationAppsOptimized(id);
            }
            @Override public <T> T inOneSnapshot(java.util.function.Supplier<T> reads) {
                return unsecureDAO.inOneSnapshot(reads);
            }
        };
        ConfigReconciler interleavedReconciler = new ConfigReconciler(
                wrappingUnsecure, commandDAO, Fakes.noExtensionPoints());

        ExecutorService pool = Executors.newSingleThreadExecutor();
        String revR2;
        try {
            Future<String> saveFuture = pool.submit(() -> {
                loginAdmin(customerId, userId);
                try {
                    assertTrue(beforePermsRead.await(10, TimeUnit.SECONDS));
                    Configuration cfg2 = configurationDAO.getConfigurationByIdFull(configId);
                    cfg2.setPolicies(JSON.createObjectNode()); // remove checkInSchedule
                    com.hmdm.persistence.domain.ManagedAppPermission denyCam = new com.hmdm.persistence.domain.ManagedAppPermission();
                    denyCam.setApplicationId(appId);
                    denyCam.setPermission("android.permission.CAMERA");
                    denyCam.setState("deny");
                    cfg2.setManagedAppPermissions(Collections.singletonList(denyCam));
                    configurationDAO.updateConfiguration(cfg2);
                    return configReconciler.currentDocument(d).getRevision();
                } finally {
                    configSaveCommitted.countDown();
                    SecurityContext.release();
                }
            });

            AgentCommand claimed = interleavedReconciler.claimFreshForDelivery(
                    d, tokens, "0".repeat(64), "0.7.1", null, pending, nowMs.get() + MIN);
            revR2 = saveFuture.get(15, TimeUnit.SECONDS);

            assertNotNull(claimed);
            assertNotEquals(revR1, revR2);
            JsonNode payload = JSON.readTree(claimed.getPayload());
            String claimedRev = payload.get("revision").asText();
            assertTrue("claimed document must be exact R1 or exact R2, never a torn hybrid (got " + claimedRev + ")",
                    revR1.equals(claimedRev) || revR2.equals(claimedRev));
            // Specifically verify under REPEATABLE READ we never pair withdrawn schedule with CAMERA=deny:
            boolean hasSched = payload.has("checkInSchedule") && !payload.get("checkInSchedule").isNull();
            String permState = payload.path("appPermissions").path(0).path("permissions")
                    .path("android.permission.CAMERA").asText();
            if (hasSched) {
                assertEquals("if snapshot preceded R2 commit, CAMERA must still be grant (never torn deny)",
                        "grant", permState);
            } else {
                assertEquals("if snapshot followed R2 commit, CAMERA must be deny", "deny", permState);
            }
            commandDAO.markResultWithTime(dev, claimed.getId(), "done", null, nowMs.get() + 2 * MIN);
        } finally {
            pool.shutdownNow();
        }

        // Verify a fresh claim started AFTER R2 committed sees R2 (withdrawn schedule absent, CAMERA=deny).
        AgentCommand pending2 = insertPendingCommand(dev, DesiredConfigBuilder.COMMAND_TYPE,
                "{\"revision\":\"" + "2".repeat(64) + "\"}", DesiredConfigBuilder.CAPABILITY, nowMs.get() + 2 * MIN);
        AgentCommand claimedAfter = configReconciler.claimFreshForDelivery(
                d, tokens, "0".repeat(64), "0.7.1", null, pending2, nowMs.get() + 3 * MIN);
        assertNotNull(claimedAfter);
        assertEquals(revR2, ConfigReconcileDecision.revisionOf(claimedAfter));
        JsonNode afterPayload = JSON.readTree(claimedAfter.getPayload());
        assertTrue(!afterPayload.has("checkInSchedule") || afterPayload.get("checkInSchedule").isNull());
        assertEquals("deny", afterPayload.path("appPermissions").path(0).path("permissions")
                .path("android.permission.CAMERA").asText());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 18. Round 2 Regression #4 (P1): Live per-request delivery gating decoupled from persisted state/DB refusal
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void liveDeliveryGatingDecoupledFromOlderSnapshotsAndDbRefusal() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "live-gate-cfg");
        String dev = createDevice(customerId, configId, CAPS_FULL);
        long t0 = nowMs.get();

        // Seed newer state at t0 + 10s (open window, CAPS_FULL).
        nowMs.set(t0 + 10_000L);
        checkin(dev, CAPS_FULL, "{\"battery\":80,\"quietInSec\":3600,\"quietForSec\":43200}", null);

        AgentCommand install = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://mdm.example.test/live.apk\",\"packageName\":\"com.live.gate\",\"versionCode\":1,\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", t0 + 11_000L);

        // (a) Older-timestamp check-in at t0 with valid closed-window offsets (quietInSec=0, quietForSec=36000) MUST
        // defer app.install even though the snapshot is rejected as older!
        nowMs.set(t0);
        AgentCheckInResponse olderClosed = checkin(dev, CAPS_FULL,
                "{\"battery\":50,\"quietInSec\":0,\"quietForSec\":36000}", null);
        assertTrue("older closed-window check-in must defer app.install",
                olderClosed.getCommands().stream().noneMatch(c -> "app.install".equals(c.getType())));
        assertEquals("pending", commandDAO.findByDeviceAndId(dev, install.getId()).getStatus());
        assertEquals("newer device_state must remain untouched",
                Long.valueOf(t0 + 10_000L), commandDAO.getState(dev).getUpdatedAt());

        // (b) Check-in where applyCheckInSnapshot fails with a DB data error (SQL state 22001) MUST STILL defer
        // app.install when the incoming request carries valid closed-window offsets!
        AgentCommandDAO refusingDAO = new AgentCommandDAO(
                commandMapper,
                DB.get(com.hmdm.persistence.mapper.AgentDeviceMapper.class),
                DB.get(com.hmdm.persistence.mapper.DeviceStateMapper.class),
                DB.get(com.hmdm.persistence.mapper.DeviceEventMapper.class)) {
            @Override
            public CheckInSnapshotResult applyCheckInSnapshot(String deviceNumber, String capsJson,
                                                              DeviceState stateRow, long receivedAt,
                                                              boolean quietValidCandidate, boolean quietInSecZero,
                                                              Long quietFromCandidate, Long quietUntilCandidate,
                                                              long pendingTtlMs, long deliveredTtlMs) {
                throw new org.apache.ibatis.exceptions.PersistenceException(
                        new java.sql.SQLException("value too long", "22001"));
            }
        };
        AgentResource refusingResource = new AgentResource(
                unsecureDAO, null, refusingDAO,
                configReconciler, appReconciler, rolloutRequeuer,
                new InstallHashes(new ApkHashResolver("/nonexistent", "https://mdm.example.test"), unsecureDAO),
                new KioskLockoutAlert(null, null, null), null, mutableClock(nowMs));
        nowMs.set(t0 + 20_000L);
        AgentCheckInRequest refusedReq = new AgentCheckInRequest();
        refusedReq.setDeviceId(dev);
        refusedReq.setCapabilities(new AgentCapabilities(JSON.readTree(CAPS_FULL)));
        refusedReq.setState(JSON.readValue("{\"battery\":70,\"quietInSec\":0,\"quietForSec\":36000}",
                AgentDeviceState.class));
        Response refusedResp = refusingResource.checkin(AUTH, null, refusedReq);
        assertEquals(Response.ResponseStatus.OK, refusedResp.getStatus());
        AgentCheckInResponse refusedData = (AgentCheckInResponse) refusedResp.getData();
        assertTrue("DB-refused closed-window check-in must still defer app.install",
                refusedData.getCommands().stream().noneMatch(c -> "app.install".equals(c.getType())));
        assertEquals("pending", commandDAO.findByDeviceAndId(dev, install.getId()).getStatus());

        // (c) Older-timestamp check-in at t0 whose request capabilities OMIT app.silentInstall MUST NOT receive
        // app.install even though DB stores newer CAPS_FULL!
        String capsNoSilent = "{\"device\":[\"configApply\",\"connectivitySchedule\",\"lock\"]}";
        nowMs.set(t0);
        AgentCheckInResponse olderNoCap = checkin(dev, capsNoSilent,
                "{\"battery\":40,\"quietInSec\":3600,\"quietForSec\":43200}", null);
        assertTrue("older check-in lacking app.silentInstall must not receive app.install",
                olderNoCap.getCommands().stream().noneMatch(c -> "app.install".equals(c.getType())));
        assertEquals("pending", commandDAO.findByDeviceAndId(dev, install.getId()).getStatus());
        assertTrue("newer DB capabilities must stay intact",
                AgentCapabilityTokens.isAllowed("app.silentInstall",
                        AgentCapabilityTokens.flatten(commandDAO.getDeviceCapabilities(dev))));
    }

    // ---------------------------------------------------------------------------------------------------------
    // 19. Round 2 Regression #5 (P1): Transient LookupFailedException on managed install replacement never strands app
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void transientReplacementFailureHoldsAndRecoversOnNextHealthyCheckIn() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "transient-replace-cfg");
        String hashOld = "33".repeat(32);
        int v17Id = addConfigApp(customerId, configId, "com.transient.v17", 17, "https://cdn.example.net/v17-old.apk");
        DB.sql("UPDATE applicationVersions SET apkHash = '" + hashOld + "' WHERE id = " + v17Id);

        String dev = createDevice(customerId, configId, CAPS_FULL);
        checkin(dev, CAPS_FULL, "{\"quietInSec\":0,\"quietForSec\":36000}", null);
        String steadyRev = AppReconcileDecision.revision(configId,
                unsecureDAO.getConfigurationInstallVersionIds(configId));
        commandDAO.updateAppsRevision(dev, steadyRev);

        AgentCommand oldPending = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://cdn.example.net/v17-old.apk\",\"packageName\":\"com.transient.v17\",\"versionCode\":17,\"sha256\":\"" + hashOld + "\"}",
                "app.silentInstall", nowMs.get(), true);

        // In-place edit on the same version row to a hosted URL whose hash must be resolved via ApkHashResolver.
        DB.sql("UPDATE applicationVersions SET url = 'https://mdm.example.test/v17-new.apk', apkHash = NULL WHERE id = " + v17Id);

        // Check-in 1: inject LookupFailedException -> old command MUST NOT be delivered AND MUST NOT be retired!
        failHashLookup.set(true);
        nowMs.addAndGet(MIN);
        AgentCheckInResponse resp1 = checkin(dev, CAPS_FULL, "{\"quietInSec\":3600,\"quietForSec\":43200}", null);
        assertTrue("obsolete install must not be delivered during lookup failure",
                resp1.getCommands().stream().noneMatch(c -> "app.install".equals(c.getType())));
        assertEquals("obsolete install must remain pending (not permanently retired) on lookup failure",
                "pending", commandDAO.findByDeviceAndId(dev, oldPending.getId()).getStatus());

        // Check-in 2: healthy hash lookup -> old command atomically retired and replacement queued & delivered!
        failHashLookup.set(false);
        nowMs.addAndGet(MIN);
        AgentCheckInResponse resp2 = checkin(dev, CAPS_FULL, "{\"quietInSec\":3600,\"quietForSec\":43200}", null);
        assertEquals("expired", commandDAO.findByDeviceAndId(dev, oldPending.getId()).getStatus());
        assertEquals(AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL,
                commandDAO.findByDeviceAndId(dev, oldPending.getId()).getDetail());
        JsonNode delivered = resp2.getCommands().stream()
                .filter(c -> "app.install".equals(c.getType())
                        && "com.transient.v17".equals(c.getPayload().get("packageName").asText()))
                .map(com.hmdm.rest.json.agent.AgentCommand::getPayload)
                .findFirst().orElseThrow(AssertionError::new);
        assertEquals("https://mdm.example.test/v17-new.apk", delivered.get("url").asText());
        assertEquals(HEX, delivered.get("sha256").asText());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 20. Round 2 Regression #6 (P2): Monotonic stateless capability timestamps & no stateless activation extension
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void statelessCapabilityReportsAreMonotonicAndNeverTriggerActivationExtension() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "stateless-cap-mono-cfg");
        // Omit device.lock from the check-in capabilities so pending device.lock commands stay pending across
        // check-ins while testing monotonic capability retention and activation extension via the real check-in path.
        String capsSched = "{\"device\":[\"configApply\",\"connectivitySchedule\"]}";
        String capsNoSched = "{\"device\":[\"configApply\"]}";
        String dev = createDevice(customerId, configId, capsSched);
        long t0 = nowMs.get();

        // t0 + 10s: confirmed scheduled state.
        nowMs.set(t0 + 10_000L);
        checkin(dev, capsSched, "{\"battery\":90,\"quietInSec\":3600,\"quietForSec\":43200}", null);

        // t0 + 20s: genuine stateless downgrade.
        nowMs.set(t0 + 20_000L);
        checkin(dev, capsNoSched, null, null);
        assertFalse(AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY,
                AgentCapabilityTokens.flatten(commandDAO.getDeviceCapabilities(dev))));

        // Delayed stateless capable report from t0 + 15s (< t0 + 20s): MUST NOT flip retention back to 7d!
        nowMs.set(t0 + 15_000L);
        checkin(dev, capsSched, null, null);
        assertFalse("delayed stateless capable report must be rejected",
                AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY,
                        AgentCapabilityTokens.flatten(commandDAO.getDeviceCapabilities(dev))));

        // Queue lock1 while downgraded -> 60m deadline.
        AgentCommand lock1 = insertPendingCommand(dev, "device.lock", "{}", "device.lock", t0 + 21_000L);
        assertEquals(Long.valueOf(t0 + 21_000L + 60 * MIN), lock1.getPendingExpiresAt());

        // t0 + 30s: stateless capability-only restoration (state == null) -> MUST NOT extend lock1!
        nowMs.set(t0 + 30_000L);
        checkin(dev, capsSched, null, null);
        assertTrue(AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY,
                AgentCapabilityTokens.flatten(commandDAO.getDeviceCapabilities(dev))));
        assertEquals("pending", commandDAO.findByDeviceAndId(dev, lock1.getId()).getStatus());
        assertEquals("stateless capability restoration without fresh schedule state must NOT extend lock1",
                Long.valueOf(t0 + 21_000L + 60 * MIN),
                commandDAO.findByDeviceAndId(dev, lock1.getId()).getPendingExpiresAt());

        // Queue lock2 after stateless restoration (still no fresh schedule state) -> still 60m!
        AgentCommand lock2 = insertPendingCommand(dev, "device.lock", "{}", "device.lock", t0 + 31_000L);
        assertEquals("command queued before fresh schedule state confirmation stays 60m",
                Long.valueOf(t0 + 31_000L + 60 * MIN), lock2.getPendingExpiresAt());

        // Delayed stateless downgrade from t0 + 25s (< t0 + 30s): MUST be rejected!
        nowMs.set(t0 + 25_000L);
        checkin(dev, capsNoSched, null, null);
        assertTrue("delayed stateless downgrade must not overwrite newer t0+30s capabilities",
                AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY,
                        AgentCapabilityTokens.flatten(commandDAO.getDeviceCapabilities(dev))));

        // t0 + 40s: fresh stateful schedule confirmation -> extends BOTH lock1 and lock2 to 7d!
        nowMs.set(t0 + 40_000L);
        checkin(dev, capsSched, "{\"battery\":88,\"quietInSec\":0,\"quietForSec\":36000}", null);
        assertEquals(Long.valueOf(t0 + 21_000L + 7 * DAY),
                commandDAO.findByDeviceAndId(dev, lock1.getId()).getPendingExpiresAt());
        assertEquals(Long.valueOf(t0 + 31_000L + 7 * DAY),
                commandDAO.findByDeviceAndId(dev, lock2.getId()).getPendingExpiresAt());

        // Delayed stateless downgrade from t0 + 35s (< t0 + 40s): MUST NOT flip 7d -> 1h!
        nowMs.set(t0 + 35_000L);
        checkin(dev, capsNoSched, null, null);
        AgentCommand lock3 = insertPendingCommand(dev, "device.lock", "{}", "device.lock", t0 + 41_000L);
        assertEquals("delayed stateless downgrade cannot drop 7d retention",
                Long.valueOf(t0 + 41_000L + 7 * DAY), lock3.getPendingExpiresAt());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 21. Round 2 Regression #7 (P2): Generic insert / replaceOpenInstall cannot forge configManaged provenance
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void manualReplaceOpenInstallAndGenericInsertNeverForgeConfigManaged() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "provenance-forge-cfg");
        String dev = createDevice(customerId, configId, CAPS_FULL);
        long t0 = nowMs.get();

        // 1) Generic commandDAO.insert
        AgentCommand genericCmd = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://mdm.example.test/gen.apk\",\"packageName\":\"com.forge.gen\",\"versionCode\":1,\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", t0);
        AgentCommand loadedGeneric = commandDAO.findByDeviceAndId(dev, genericCmd.getId());
        assertFalse("generic insert must persist configManaged=false", loadedGeneric.isConfigManaged());

        // 2) Manual replaceOpenInstall
        AgentCommand manualCmd = new AgentCommand();
        manualCmd.setDeviceNumber(dev);
        manualCmd.setType("app.install");
        manualCmd.setPayload("{\"url\":\"https://mdm.example.test/man.apk\",\"packageName\":\"com.forge.man\",\"versionCode\":1,\"sha256\":\"" + HEX + "\"}");
        manualCmd.setRequiresCapability("app.silentInstall");
        manualCmd.setStatus("pending");
        manualCmd.setCreatedAt(t0);
        commandDAO.replaceOpenInstall(manualCmd);
        AgentCommand loadedManual = commandDAO.findByDeviceAndId(dev, manualCmd.getId());
        assertFalse("replaceOpenInstall must persist configManaged=false", loadedManual.isConfigManaged());

        // 3) RolloutDAO.insertIfNotInFlight
        AgentCommand rolloutCmd = new AgentCommand();
        rolloutCmd.setDeviceNumber(dev);
        rolloutCmd.setType("app.install");
        rolloutCmd.setPayload("{\"url\":\"https://mdm.example.test/rol.apk\",\"packageName\":\"com.forge.rol\",\"versionCode\":1,\"sha256\":\"" + HEX + "\"}");
        rolloutCmd.setRequiresCapability("app.silentInstall");
        rolloutCmd.setStatus("pending");
        rolloutCmd.setCreatedAt(t0);
        assertTrue(rolloutDAO.insertIfNotInFlight(rolloutCmd));
        AgentCommand loadedRollout = commandDAO.listPending(dev).stream()
                .filter(c -> c.getPayload().contains("com.forge.rol"))
                .findFirst().orElseThrow(AssertionError::new);
        assertFalse("rollout insertIfNotInFlight must persist configManaged=false", loadedRollout.isConfigManaged());

        // 4) Config-managed install persisted via dedicated AppReconciler path reads back configManaged=true without a setter!
        AgentCommand managedCmd = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://mdm.example.test/cfg.apk\",\"packageName\":\"com.forge.cfg\",\"versionCode\":1,\"sha256\":\"" + HEX + "\"}",
                "app.silentInstall", t0, true);
        assertTrue("config-managed insert must persist and map configManaged=true", managedCmd.isConfigManaged());

        // Reconcile against empty configuration: ONLY managedCmd is retired; generic/manual/rollout stay untouched!
        Device d = unsecureDAO.getDeviceByNumber(dev);
        appReconciler.reconcile(d, AgentCapabilityTokens.flatten(CAPS_FULL), null, t0 + MIN);
        assertEquals("pending", commandDAO.findByDeviceAndId(dev, loadedGeneric.getId()).getStatus());
        assertEquals("pending", commandDAO.findByDeviceAndId(dev, loadedManual.getId()).getStatus());
        assertEquals("pending", commandDAO.findByDeviceAndId(dev, loadedRollout.getId()).getStatus());
        assertEquals("expired", commandDAO.findByDeviceAndId(dev, managedCmd.getId()).getStatus());
        assertEquals(AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL,
                commandDAO.findByDeviceAndId(dev, managedCmd.getId()).getDetail());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 22. Liquibase upgrade -> rollback -> re-apply of 26.12.30-connectivity-schedule-server-state on real PG18
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void liquibaseMigrationRollbackAndReapplyCleanly() throws Exception {
        String baseUrl = System.getenv("MDMESH_TEST_PG_URL");
        String pgUser = System.getenv("MDMESH_TEST_PG_USER");
        String pgPass = System.getenv("MDMESH_TEST_PG_PASSWORD");
        String tempSchema = "conn_sched_lb_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String tempUrl = baseUrl + (baseUrl.contains("?") ? "&" : "?") + "currentSchema=" + tempSchema;

        try (Connection admin = java.sql.DriverManager.getConnection(baseUrl, pgUser, pgPass);
             java.sql.Statement st = admin.createStatement()) {
            st.execute("CREATE SCHEMA " + tempSchema);
        }
        try (Connection c = java.sql.DriverManager.getConnection(tempUrl, pgUser, pgPass)) {
            liquibase.database.Database db = liquibase.database.DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new liquibase.database.jvm.JdbcConnection(c));
            liquibase.Liquibase lb = new liquibase.Liquibase(
                    "liquibase/db.changelog.xml", new liquibase.resource.ClassLoaderResourceAccessor(), db);

            lb.update("common,private");
            assertEquals(6, countScheduleColumns(c, tempSchema));
            assertEquals(1, countScheduleIndex(c, tempSchema));

            // This changeset and any added after it: rollback counts back from the newest.
            int fromHere;
            try (java.sql.Statement st = c.createStatement();
                 java.sql.ResultSet rs = st.executeQuery("SELECT count(*) FROM databasechangelog WHERE orderexecuted >= "
                         + "(SELECT orderexecuted FROM databasechangelog "
                         + "WHERE id = '26.12.30-connectivity-schedule-server-state')")) {
                rs.next();
                fromHere = rs.getInt(1);
            }
            assertTrue("the changeset ran", fromHere > 0);
            lb.rollback(fromHere, "common,private");
            assertEquals("rollback must drop all 6 columns", 0, countScheduleColumns(c, tempSchema));
            assertEquals("rollback must drop partial expiry index", 0, countScheduleIndex(c, tempSchema));

            lb.update("common,private");
            assertEquals("re-apply must restore all 6 columns", 6, countScheduleColumns(c, tempSchema));
            assertEquals("re-apply must restore partial expiry index", 1, countScheduleIndex(c, tempSchema));
        } finally {
            try (Connection admin = java.sql.DriverManager.getConnection(baseUrl, pgUser, pgPass);
                 java.sql.Statement st = admin.createStatement()) {
                st.execute("DROP SCHEMA IF EXISTS " + tempSchema + " CASCADE");
            }
        }
    }

    private static int countScheduleColumns(Connection c, String schema) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = ? AND ("
                        + "(table_name = 'device_state' AND column_name IN ('quietfrom','quietuntil')) OR "
                        + "(table_name = 'devices' AND column_name IN ('capabilitiesupdatedat','schedulerevokedat')) OR "
                        + "(table_name = 'agentcommand' AND column_name IN ('pendingexpiresat','configmanaged')))")) {
            ps.setString(1, schema);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static int countScheduleIndex(Connection c, String schema) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM pg_indexes WHERE schemaname = ? AND indexname = 'agentcommand_pending_expires_idx'")) {
            ps.setString(1, schema);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // 23. Round 3 Regression #1 (P1): Single transient LookupFailedException during reconcile() only must not lose app
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void singleTransientLookupFailureDuringReconcileReplacesAndDeliversAtClaim() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "single-transient-cfg");
        String hashOld = "44".repeat(32);
        int v19Id = addConfigApp(customerId, configId, "com.single.v19", 19, "https://cdn.example.net/v19-old.apk");
        DB.sql("UPDATE applicationVersions SET apkHash = '" + hashOld + "' WHERE id = " + v19Id);

        String dev = createDevice(customerId, configId, CAPS_FULL);
        checkin(dev, CAPS_FULL, "{\"quietInSec\":0,\"quietForSec\":36000}", null);
        String steadyRev = AppReconcileDecision.revision(configId,
                unsecureDAO.getConfigurationInstallVersionIds(configId));
        commandDAO.updateAppsRevision(dev, steadyRev);

        AgentCommand oldPending = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://cdn.example.net/v19-old.apk\",\"packageName\":\"com.single.v19\",\"versionCode\":19,\"sha256\":\"" + hashOld + "\"}",
                "app.silentInstall", nowMs.get(), true);

        // In-place edit on the same version row (appsRevision stays equal to steadyRev).
        DB.sql("UPDATE applicationVersions SET url = 'https://mdm.example.test/v19-new.apk', apkHash = NULL WHERE id = " + v19Id);

        // Inject LookupFailedException ONLY ONCE (reconcile() fails and holds; claim-time lookup in the SAME check-in succeeds!).
        failHashLookupCount.set(1);
        nowMs.addAndGet(MIN);
        AgentCheckInResponse resp = checkin(dev, CAPS_FULL, "{\"quietInSec\":3600,\"quietForSec\":43200}", null);

        // Old row must be retired (never delivered), and fresh replacement must be atomically inserted & delivered!
        AgentCommand oldRow = commandDAO.findByDeviceAndId(dev, oldPending.getId());
        assertEquals("expired", oldRow.getStatus());
        assertEquals(AppReconcileDecision.STALE_MANAGED_INSTALL_DETAIL, oldRow.getDetail());

        com.hmdm.rest.json.agent.AgentCommand deliveredWire = resp.getCommands().stream()
                .filter(c -> "app.install".equals(c.getType())
                        && "com.single.v19".equals(c.getPayload().get("packageName").asText()))
                .findFirst().orElseThrow(AssertionError::new);
        assertEquals("https://mdm.example.test/v19-new.apk", deliveredWire.getPayload().get("url").asText());
        assertEquals(HEX, deliveredWire.getPayload().get("sha256").asText());
        assertFalse("delivered wire commandId must be the new replacement row, not the retired row",
                deliveredWire.getCommandId().startsWith(oldPending.getId() + "-"));

        int replacementId = Integer.parseInt(deliveredWire.getCommandId().split("-")[0]);
        AgentCommand replacementRow = commandDAO.findByDeviceAndId(dev, replacementId);
        assertNotNull(replacementRow);
        assertEquals("delivered", replacementRow.getStatus());
        assertTrue("replacement row must preserve configManaged=true", replacementRow.isConfigManaged());
        assertNull(replacementRow.getRolloutId());
        assertEquals("scheduled replacement must carry 7-day pendingExpiresAt",
                Long.valueOf(replacementRow.getCreatedAt() + 7 * DAY), replacementRow.getPendingExpiresAt());

        // Reporting done for the delivered wire commandId completes the replacement row cleanly.
        nowMs.addAndGet(MIN);
        AgentCommandResult doneRes = new AgentCommandResult();
        doneRes.setCommandId(deliveredWire.getCommandId());
        doneRes.setStatus("done");
        checkin(dev, CAPS_FULL, "{\"quietInSec\":3600,\"quietForSec\":43200}", Collections.singletonList(doneRes));
        assertEquals("done", commandDAO.findByDeviceAndId(dev, replacementId).getStatus());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 24. Round 3 Regression #2 (P1): Exhausting 40001 serialization retries holds contended command & preserves lock
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void exhaustedSerializationRetriesPreservePreviouslyClaimedLockForConfigAndManagedInstall() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "serial-retry-cfg");
        String hashApp = "55".repeat(32);
        int v1Id = addConfigApp(customerId, configId, "com.serial.app", 1, "https://cdn.example.net/serial.apk");
        DB.sql("UPDATE applicationVersions SET apkHash = '" + hashApp + "' WHERE id = " + v1Id);

        String dev = createDevice(customerId, configId, CAPS_FULL);
        Device d = unsecureDAO.getDeviceByNumber(dev);
        // Seed device_state so updateAppsRevision persists steadyRev before the contention test.
        checkin(dev, CAPS_FULL, "{\"battery\":90,\"quietInSec\":0,\"quietForSec\":36000}", null);
        String steadyRev = AppReconcileDecision.revision(configId,
                unsecureDAO.getConfigurationInstallVersionIds(configId));
        commandDAO.updateAppsRevision(dev, steadyRev);
        // Clear any initial config.apply queued by the seed check-in so Case (a) controls the exact pending queue.
        commandDAO.retirePendingOfType(dev, DesiredConfigBuilder.COMMAND_TYPE, nowMs.get(), "test-seed");
        for (AgentCommand c : commandDAO.listHistory(dev, 0, 50)) {
            if ("delivered".equals(c.getStatus()) || "pending".equals(c.getStatus())) {
                commandDAO.markResultWithTime(dev, c.getId(), "done", null, nowMs.get());
            }
        }
        nowMs.addAndGet(MIN);

        java.util.concurrent.atomic.AtomicInteger configClaimAttempts = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicInteger installClaimAttempts = new java.util.concurrent.atomic.AtomicInteger(0);

        AgentCommandDAO contendingDao = new AgentCommandDAO(null, null, null, null) {
            @Override public AgentCommand claimFreshConfigApply(Device fallbackDevice, AgentCommand candidate,
                                                                long deliveredAt,
                                                                java.util.function.BiFunction<Device, AgentCommand, FreshConfigDecision> validator) {
                int attempt = configClaimAttempts.incrementAndGet();
                triggerRealPgSerializationFailure(candidate.getId(), "cfg-attempt-" + attempt);
                return null;
            }

            @Override public AgentCommand claimManagedInstall(Device fallbackDevice, AgentCommand candidate,
                                                              long deliveredAt, String staleDetail,
                                                              java.util.function.BiFunction<Device, AgentCommand, ManagedInstallDeliveryDecision> validator) {
                int attempt = installClaimAttempts.incrementAndGet();
                triggerRealPgSerializationFailure(candidate.getId(), "inst-attempt-" + attempt);
                return null;
            }
        };

        ConfigReconciler contendingConfigReconciler = new ConfigReconciler(
                unsecureDAO, contendingDao,
                Fakes.extensionPoints(Collections.<ConfigurationExtensionValidator>emptySet(),
                        Collections.<DesiredConfigContributor>emptySet()));
        ApkHashResolver hashes = new ApkHashResolver("/nonexistent", "https://mdm.example.test");
        AgentWakeHub wakeHub = new AgentWakeHub(commandDAO);
        ConfigAppInstaller installer = new ConfigAppInstaller(unsecureDAO, commandDAO, wakeHub, hashes);
        AppReconciler contendingAppReconciler = new AppReconciler(unsecureDAO, contendingDao, rolloutDAO, installer);
        AgentResource contendingResource = new AgentResource(
                unsecureDAO,
                null,
                commandDAO,
                contendingConfigReconciler,
                contendingAppReconciler,
                rolloutRequeuer,
                new InstallHashes(hashes, unsecureDAO),
                new KioskLockoutAlert(null, null, null),
                null,
                mutableClock(nowMs));

        // Case (a): device.lock queued ahead of config.apply; all 5 retries hit real PG 40001.
        AgentCommand lockA = insertPendingCommand(dev, "device.lock", "{}", "device.lock", nowMs.get());
        AgentCommand cfgCmd = insertPendingCommand(dev, DesiredConfigBuilder.COMMAND_TYPE,
                "{\"revision\":\"" + "1".repeat(64) + "\"}", DesiredConfigBuilder.CAPABILITY, nowMs.get() + 1);
        AgentCheckInRequest reqA = new AgentCheckInRequest();
        reqA.setDeviceId(dev);
        reqA.setProtocolVersion(com.hmdm.rest.json.agent.AgentProtocol.VERSION);
        reqA.setCapabilities(new AgentCapabilities(JSON.readTree(CAPS_FULL)));
        Response rawA = contendingResource.checkin(AUTH, null, reqA);
        assertEquals(Response.ResponseStatus.OK, rawA.getStatus());
        AgentCheckInResponse respA = (AgentCheckInResponse) rawA.getData();
        assertEquals("all 5 serialization retries must have run on config.apply", 5, configClaimAttempts.get());
        assertTrue("previously claimed device.lock MUST be returned in HTTP 200 response",
                respA.getCommands().stream().anyMatch(c -> "device.lock".equals(c.getType())
                        && c.getCommandId().startsWith(lockA.getId() + "-")));
        assertTrue("contended config.apply must be held back",
                respA.getCommands().stream().noneMatch(c -> DesiredConfigBuilder.COMMAND_TYPE.equals(c.getType())));
        assertEquals("delivered", commandDAO.findByDeviceAndId(dev, lockA.getId()).getStatus());
        assertEquals("contended config.apply must remain pending for the next check-in",
                "pending", commandDAO.findByDeviceAndId(dev, cfgCmd.getId()).getStatus());
        commandDAO.markResultWithTime(dev, lockA.getId(), "done", null, nowMs.get() + 500);

        // Next healthy check-in delivers the held config.apply cleanly!
        nowMs.addAndGet(MIN);
        AgentCheckInResponse healthyA = checkin(dev, CAPS_FULL, null, null);
        assertTrue("held config.apply must be delivered on next healthy check-in",
                healthyA.getCommands().stream().anyMatch(c -> DesiredConfigBuilder.COMMAND_TYPE.equals(c.getType())));
        commandDAO.markResultWithTime(dev, cfgCmd.getId(), "done", null, nowMs.get() + 500);

        // Case (b): device.lock queued ahead of managed app.install; all 5 retries hit real PG 40001.
        nowMs.addAndGet(MIN);
        AgentCommand lockB = insertPendingCommand(dev, "device.lock", "{}", "device.lock", nowMs.get());
        AgentCommand installCmd = insertPendingCommand(dev, "app.install",
                "{\"url\":\"https://cdn.example.net/serial.apk\",\"packageName\":\"com.serial.app\",\"versionCode\":1,\"sha256\":\"" + hashApp + "\"}",
                "app.silentInstall", nowMs.get() + 1, true);
        AgentCheckInRequest reqB = new AgentCheckInRequest();
        reqB.setDeviceId(dev);
        reqB.setProtocolVersion(com.hmdm.rest.json.agent.AgentProtocol.VERSION);
        reqB.setCapabilities(new AgentCapabilities(JSON.readTree(CAPS_FULL)));
        Response rawB = contendingResource.checkin(AUTH, null, reqB);
        assertEquals(Response.ResponseStatus.OK, rawB.getStatus());
        AgentCheckInResponse respB = (AgentCheckInResponse) rawB.getData();
        assertEquals("all 5 serialization retries must have run on managed app.install", 5, installClaimAttempts.get());
        assertTrue("previously claimed device.lock MUST be returned in HTTP 200 response",
                respB.getCommands().stream().anyMatch(c -> "device.lock".equals(c.getType())
                        && c.getCommandId().startsWith(lockB.getId() + "-")));
        assertTrue("contended managed app.install must be held back",
                respB.getCommands().stream().noneMatch(c -> "app.install".equals(c.getType())));
        assertEquals("delivered", commandDAO.findByDeviceAndId(dev, lockB.getId()).getStatus());
        assertEquals("contended managed app.install must remain pending for the next check-in",
                "pending", commandDAO.findByDeviceAndId(dev, installCmd.getId()).getStatus());

        // Next healthy check-in delivers the held managed app.install cleanly!
        nowMs.addAndGet(MIN);
        AgentCheckInResponse healthyB = checkin(dev, CAPS_FULL, null, null);
        assertTrue("held managed app.install must be delivered on next healthy check-in",
                healthyB.getCommands().stream().anyMatch(c -> "app.install".equals(c.getType())
                        && c.getCommandId().startsWith(installCmd.getId() + "-")));
    }

    /** Produces a genuine PostgreSQL 18.7 SQLSTATE 40001 serialization failure wrapped as MyBatis PersistenceException. */
    private void triggerRealPgSerializationFailure(int commandId, String tag) {
        try (Connection c1 = DB.connect();
             Connection c2 = DB.connect()) {
            c1.setAutoCommit(false);
            c1.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try (PreparedStatement ps = c1.prepareStatement("SELECT id FROM agentCommand WHERE id = ?")) {
                ps.setInt(1, commandId);
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                }
            }
            try (PreparedStatement ps2 = c2.prepareStatement("UPDATE agentCommand SET detail = ? WHERE id = ?")) {
                ps2.setString(1, tag);
                ps2.setInt(2, commandId);
                assertEquals(1, ps2.executeUpdate());
            }
            try (PreparedStatement ps1 = c1.prepareStatement("UPDATE agentCommand SET status = 'delivered' WHERE id = ?")) {
                ps1.setInt(1, commandId);
                ps1.executeUpdate();
                fail("expected real PostgreSQL 40001 serialization failure");
            } catch (java.sql.SQLException sqle) {
                assertEquals(com.hmdm.persistence.SqlErrors.SERIALIZATION_FAILURE, sqle.getSQLState());
                c1.rollback();
                throw new org.apache.ibatis.exceptions.PersistenceException("simulated serialization conflict", sqle);
            }
        } catch (org.apache.ibatis.exceptions.PersistenceException pe) {
            throw pe;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // 25. Round 3 Regression #3 (P2): Delayed stateful report cannot undo a newer schedule revocation
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void delayedStatefulReportCannotUndoNewerScheduleRevocation() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "delayed-revoke-cfg");
        String capsSched = "{\"device\":[\"configApply\",\"connectivitySchedule\"]}";
        String capsNoSched = "{\"device\":[\"configApply\"]}";
        String dev = createDevice(customerId, configId, capsSched);
        long t0 = nowMs.get();

        // +100ms: confirmed scheduled state.
        nowMs.set(t0 + 100L);
        checkin(dev, capsSched, "{\"battery\":95,\"quietInSec\":3600,\"quietForSec\":43200}", null);
        assertNull(DB.get(com.hmdm.persistence.mapper.AgentDeviceMapper.class).getScheduleRevokedAt(dev));

        // +300ms: stateless capability downgrade -> scheduleRevokedAt = t0 + 300.
        nowMs.set(t0 + 300L);
        checkin(dev, capsNoSched, null, null);
        assertEquals(Long.valueOf(t0 + 300L),
                DB.get(com.hmdm.persistence.mapper.AgentDeviceMapper.class).getScheduleRevokedAt(dev));

        // +400ms: stateless capability restoration -> scheduleRevokedAt stays t0 + 300.
        nowMs.set(t0 + 400L);
        checkin(dev, capsSched, null, null);
        assertEquals(Long.valueOf(t0 + 300L),
                DB.get(com.hmdm.persistence.mapper.AgentDeviceMapper.class).getScheduleRevokedAt(dev));

        // Queue a pending lock while revoked -> 1h deadline.
        AgentCommand pendingLock = insertPendingCommand(dev, "device.lock", "{}", "device.lock", t0 + 410L);
        assertEquals(Long.valueOf(t0 + 410L + 60 * MIN), pendingLock.getPendingExpiresAt());

        // +200ms: delayed stateful schedule confirmation (between +100ms state and +300ms revocation)!
        nowMs.set(t0 + 200L);
        checkin(dev, capsSched, "{\"battery\":50,\"quietInSec\":1800,\"quietForSec\":36000}", null);

        // Must NOT clear scheduleRevokedAt, must NOT overwrite device_state, must NOT extend pendingLock,
        // and BOTH AgentCommandDAO and RolloutDAO must still issue 1h deadlines!
        assertEquals("delayed pre-revocation report must not clear scheduleRevokedAt",
                Long.valueOf(t0 + 300L),
                DB.get(com.hmdm.persistence.mapper.AgentDeviceMapper.class).getScheduleRevokedAt(dev));
        DeviceState stateAfterDelay = commandDAO.getState(dev);
        assertEquals("delayed report must not overwrite newer device_state", Integer.valueOf(95), stateAfterDelay.getBattery());
        assertEquals("delayed report must not extend pending lock",
                Long.valueOf(t0 + 410L + 60 * MIN),
                commandDAO.findByDeviceAndId(dev, pendingLock.getId()).getPendingExpiresAt());

        AgentCommand cmdAfterDelay = insertPendingCommand(dev, "device.passcodeReset", "{}", "device.passcodeReset", t0 + 420L);
        assertEquals("AgentCommandDAO must still issue 1h deadline",
                Long.valueOf(t0 + 420L + 60 * MIN), cmdAfterDelay.getPendingExpiresAt());

        AgentCommand rolloutAfterDelay = new AgentCommand();
        rolloutAfterDelay.setDeviceNumber(dev);
        rolloutAfterDelay.setType("app.install");
        rolloutAfterDelay.setPayload("{\"url\":\"https://mdm.example.test/r1.apk\",\"packageName\":\"com.delay.r1\",\"versionCode\":1,\"sha256\":\"" + HEX + "\"}");
        rolloutAfterDelay.setRequiresCapability("app.silentInstall");
        rolloutAfterDelay.setStatus("pending");
        rolloutAfterDelay.setCreatedAt(t0 + 425L);
        assertTrue(rolloutDAO.insertIfNotInFlight(rolloutAfterDelay));
        assertEquals("RolloutDAO must still issue 1h deadline",
                Long.valueOf(t0 + 425L + 60 * MIN), rolloutAfterDelay.getPendingExpiresAt());

        // +500ms: fresh stateful schedule confirmation -> clears scheduleRevokedAt, extends pendingLock to 7d,
        // and restores 7d retention in BOTH AgentCommandDAO and RolloutDAO!
        nowMs.set(t0 + 500L);
        checkin(dev, capsSched, "{\"battery\":88,\"quietInSec\":3600,\"quietForSec\":43200}", null);
        assertNull("fresh stateful confirm must clear scheduleRevokedAt",
                DB.get(com.hmdm.persistence.mapper.AgentDeviceMapper.class).getScheduleRevokedAt(dev));
        assertEquals("fresh stateful confirm must extend pendingLock to 7d",
                Long.valueOf(t0 + 410L + 7 * DAY),
                commandDAO.findByDeviceAndId(dev, pendingLock.getId()).getPendingExpiresAt());

        AgentCommand cmdAfterConfirm = insertPendingCommand(dev, "device.wipe", "{}", "device.wipe", t0 + 510L);
        assertEquals(Long.valueOf(t0 + 510L + 7 * DAY), cmdAfterConfirm.getPendingExpiresAt());

        AgentCommand rolloutAfterConfirm = new AgentCommand();
        rolloutAfterConfirm.setDeviceNumber(dev);
        rolloutAfterConfirm.setType("app.install");
        rolloutAfterConfirm.setPayload("{\"url\":\"https://mdm.example.test/r2.apk\",\"packageName\":\"com.delay.r2\",\"versionCode\":1,\"sha256\":\"" + HEX + "\"}");
        rolloutAfterConfirm.setRequiresCapability("app.silentInstall");
        rolloutAfterConfirm.setStatus("pending");
        rolloutAfterConfirm.setCreatedAt(t0 + 515L);
        assertTrue(rolloutDAO.insertIfNotInFlight(rolloutAfterConfirm));
        assertEquals(Long.valueOf(t0 + 515L + 7 * DAY), rolloutAfterConfirm.getPendingExpiresAt());
    }

    // ---------------------------------------------------------------------------------------------------------
    // 26. Round 3 Regression #4 (P2): Same-millisecond confirmed schedule + stateless downgrade stays revoked
    // ---------------------------------------------------------------------------------------------------------

    @Test
    public void sameMillisecondDowngradeStaysAuthoritativelyRevokedAndAllowsSubsequentActivation() throws Exception {
        int customerId = DB.customer();
        int configId = DB.configuration(customerId, "same-ms-revoke-cfg");
        String capsSched = "{\"device\":[\"configApply\",\"connectivitySchedule\"]}";
        String capsNoSched = "{\"device\":[\"configApply\"]}";
        String dev = createDevice(customerId, configId, capsSched);
        long t100 = nowMs.get() + 100L;

        // t=100: confirmed scheduled state.
        nowMs.set(t100);
        checkin(dev, capsSched, "{\"battery\":91,\"quietInSec\":3600,\"quietForSec\":43200}", null);
        assertNull(DB.get(com.hmdm.persistence.mapper.AgentDeviceMapper.class).getScheduleRevokedAt(dev));

        // t=100 (SAME millisecond!): stateless capability downgrade -> scheduleRevokedAt == state.updatedAt == t100.
        checkin(dev, capsNoSched, null, null);
        assertEquals(Long.valueOf(t100),
                DB.get(com.hmdm.persistence.mapper.AgentDeviceMapper.class).getScheduleRevokedAt(dev));
        assertEquals(Long.valueOf(t100), commandDAO.getState(dev).getUpdatedAt());

        // Stateless capability restoration at t=100 (and again at t=150) MUST still produce 1h deadlines in BOTH DAOs!
        checkin(dev, capsSched, null, null);
        nowMs.set(t100 + 50L);
        checkin(dev, capsSched, null, null);
        assertEquals(Long.valueOf(t100),
                DB.get(com.hmdm.persistence.mapper.AgentDeviceMapper.class).getScheduleRevokedAt(dev));

        AgentCommand lock1h = insertPendingCommand(dev, "device.lock", "{}", "device.lock", t100 + 60L);
        assertEquals("same-ms revocation must force 1h deadline in AgentCommandDAO",
                Long.valueOf(t100 + 60L + 60 * MIN), lock1h.getPendingExpiresAt());

        AgentCommand rollout1h = new AgentCommand();
        rollout1h.setDeviceNumber(dev);
        rollout1h.setType("app.install");
        rollout1h.setPayload("{\"url\":\"https://mdm.example.test/sm1.apk\",\"packageName\":\"com.samems.r1\",\"versionCode\":1,\"sha256\":\"" + HEX + "\"}");
        rollout1h.setRequiresCapability("app.silentInstall");
        rollout1h.setStatus("pending");
        rollout1h.setCreatedAt(t100 + 65L);
        assertTrue(rolloutDAO.insertIfNotInFlight(rollout1h));
        assertEquals("same-ms revocation must force 1h deadline in RolloutDAO",
                Long.valueOf(t100 + 65L + 60 * MIN), rollout1h.getPendingExpiresAt());

        // Same-ms delayed stateful confirm at t=100 must NOT clear revocation or extend lock1h!
        nowMs.set(t100);
        checkin(dev, capsSched, "{\"battery\":44,\"quietInSec\":1800,\"quietForSec\":36000}", null);
        assertEquals(Long.valueOf(t100),
                DB.get(com.hmdm.persistence.mapper.AgentDeviceMapper.class).getScheduleRevokedAt(dev));
        assertEquals(Long.valueOf(t100 + 60L + 60 * MIN),
                commandDAO.findByDeviceAndId(dev, lock1h.getId()).getPendingExpiresAt());

        // Subsequent fresh scheduled confirmation at t=200 (> t100 and >= capsUpdatedAt) clears revocation AND
        // extends lock1h (and rollout1h) to 7 days!
        nowMs.set(t100 + 100L);
        checkin(dev, capsSched, "{\"battery\":89,\"quietInSec\":3600,\"quietForSec\":43200}", null);
        assertNull("fresh confirmation after same-ms revocation must clear scheduleRevokedAt",
                DB.get(com.hmdm.persistence.mapper.AgentDeviceMapper.class).getScheduleRevokedAt(dev));
        assertEquals("fresh confirmation must recognize priorConfirmed=false and extend lock1h to 7d",
                Long.valueOf(t100 + 60L + 7 * DAY),
                commandDAO.findByDeviceAndId(dev, lock1h.getId()).getPendingExpiresAt());

        AgentCommand postActivate = insertPendingCommand(dev, "device.wipe", "{}", "device.wipe", t100 + 110L);
        assertEquals(Long.valueOf(t100 + 110L + 7 * DAY), postActivate.getPendingExpiresAt());
    }
}
