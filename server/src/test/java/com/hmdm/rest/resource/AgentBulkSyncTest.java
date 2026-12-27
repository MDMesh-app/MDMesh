/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Guice;
import com.hmdm.notification.AgentWakeHub;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.mapper.CommonMapper;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.rest.json.AgentBulkSyncRequest;
import com.hmdm.rest.json.AgentBulkSyncResponse;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@code POST /private/agent/v1/bulk/sync} ({@link AgentAdminResource#forceSyncBulk}).
 */
public class AgentBulkSyncTest {

    private static final int CUSTOMER = 1;
    private static final int OTHER_CUSTOMER = 2;
    private static final int OWN_CONFIG = 10;
    private static final int RESTRICTED_CONFIG = 11;
    private static final int EMPTY_CONFIG = 12;
    private static final int OTHER_TENANT_CONFIG = 20;

    private final Map<Integer, Device> devicesById = new LinkedHashMap<>();
    private final Map<Integer, Configuration> configsById = new HashMap<>();
    private final Set<String> onlineDevices = new HashSet<>();
    private final Set<Integer> accessibleDeviceIds = new HashSet<>();
    private final List<String> wakes = new ArrayList<>();
    private boolean allDevices = true;

    private AgentAdminResource resource;

    private static Device makeDevice(int id, String number, int customerId, int configId) {
        Device d = new Device();
        d.setId(id);
        d.setNumber(number);
        d.setCustomerId(customerId);
        d.setConfigurationId(configId);
        return d;
    }

    private static Configuration makeConfig(int id, int customerId) {
        Configuration c = new Configuration();
        c.setId(id);
        c.setCustomerId(customerId);
        return c;
    }

    @Before
    public void setUp() {
        devicesById.put(1, makeDevice(1, "DEV-1", CUSTOMER, OWN_CONFIG));
        devicesById.put(2, makeDevice(2, "DEV-2", CUSTOMER, OWN_CONFIG));
        devicesById.put(3, makeDevice(3, "DEV-3", CUSTOMER, OWN_CONFIG));
        devicesById.put(4, makeDevice(4, "DEV-WIPED", CUSTOMER, OWN_CONFIG));
        devicesById.get(4).setWipedAt(1_700_000_000_000L);
        devicesById.put(5, makeDevice(5, "DEV-OTHER-TENANT", OTHER_CUSTOMER, OTHER_TENANT_CONFIG));

        configsById.put(OWN_CONFIG, makeConfig(OWN_CONFIG, CUSTOMER));
        configsById.put(RESTRICTED_CONFIG, makeConfig(RESTRICTED_CONFIG, CUSTOMER));
        configsById.put(EMPTY_CONFIG, makeConfig(EMPTY_CONFIG, CUSTOMER));
        configsById.put(OTHER_TENANT_CONFIG, makeConfig(OTHER_TENANT_CONFIG, OTHER_CUSTOMER));

        accessibleDeviceIds.addAll(Arrays.asList(1, 2, 4));
        onlineDevices.add("DEV-1");

        FakeMapper<DeviceMapper> deviceMapper = new FakeMapper<>(DeviceMapper.class)
                .answer("isDeviceAccessibleToUser", a -> {
                    int id = (Integer) a[0];
                    return allDevices || accessibleDeviceIds.contains(id);
                })
                .answer("isCustomerConfiguration", a -> {
                    int cfgId = (Integer) a[0];
                    int custId = (Integer) a[1];
                    Configuration cfg = configsById.get(cfgId);
                    return cfg != null && cfg.getCustomerId() == custId;
                });
        DeviceDAO deviceDAO = new DeviceDAO(deviceMapper.mapper, null, Guice.createInjector(), null, 3);

        UnsecureDAO unsecureDAO = new UnsecureDAO(null, null, null, new FakeMapper<>(CommonMapper.class).mapper, null,
                null, null, null, null, null, null, null, null, null, "files", 2, "launcher") {
            @Override
            public Device getDeviceById(Integer id) {
                return devicesById.get(id);
            }

            @Override
            public Configuration getConfigurationById(Integer id) {
                return configsById.get(id);
            }

            @Override
            public List<Device> getAllConfigurationDevices(int configurationId, int customerId) {
                List<Device> out = new ArrayList<>();
                for (Device d : devicesById.values()) {
                    if (d.getCustomerId() == customerId
                            && Integer.valueOf(configurationId).equals(d.getConfigurationId())) {
                        out.add(d);
                    }
                }
                return out;
            }
        };

        AgentWakeHub wakeHub = new AgentWakeHub(null) {
            @Override
            public boolean wake(String deviceNumber, String wakeKind) {
                if (!onlineDevices.contains(deviceNumber)) {
                    return false;
                }
                wakes.add(deviceNumber + ":" + wakeKind);
                return true;
            }

            @Override
            public boolean isOnline(String deviceNumber) {
                return onlineDevices.contains(deviceNumber);
            }
        };

        resource = new AgentAdminResource(null, null, unsecureDAO, deviceDAO, wakeHub, null, null, null, null);
        login(Fakes.user(9, CUSTOMER, "edit_devices", "devices"), true);
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private void login(User user, boolean allDevicesAvailable) {
        allDevices = allDevicesAvailable;
        user.setAllDevicesAvailable(allDevicesAvailable);
        SecurityContext.release();
        SecurityContext.init(user);
    }

    private static AgentBulkSyncRequest byDevices(Integer... ids) {
        AgentBulkSyncRequest req = new AgentBulkSyncRequest();
        req.setDeviceIds(Arrays.asList(ids));
        return req;
    }

    private static AgentBulkSyncRequest byConfig(Integer configId) {
        AgentBulkSyncRequest req = new AgentBulkSyncRequest();
        req.setConfigurationId(configId);
        return req;
    }

    @Test
    public void refusesWithoutEditDevicesPermissionOrSession() {
        login(Fakes.user(9, CUSTOMER, "devices"), true);
        Response noPerm = resource.forceSyncBulk(byDevices(1));
        assertEquals(Response.ResponseStatus.ERROR, noPerm.getStatus());
        assertEquals("error.permission.denied", noPerm.getMessage());

        SecurityContext.release();
        Response noSession = resource.forceSyncBulk(byDevices(1));
        assertEquals(Response.ResponseStatus.ERROR, noSession.getStatus());
        assertEquals("error.permission.denied", noSession.getMessage());
        assertTrue(wakes.isEmpty());
    }

    @Test
    public void rejectsInvalidTargets() {
        assertEquals("error.agent.sync.invalidTarget", resource.forceSyncBulk(null).getMessage());
        assertEquals("error.agent.sync.invalidTarget", resource.forceSyncBulk(new AgentBulkSyncRequest()).getMessage());

        AgentBulkSyncRequest emptyList = new AgentBulkSyncRequest();
        emptyList.setDeviceIds(Collections.emptyList());
        assertEquals("error.agent.sync.invalidTarget", resource.forceSyncBulk(emptyList).getMessage());

        AgentBulkSyncRequest onlyNulls = new AgentBulkSyncRequest();
        onlyNulls.setDeviceIds(Arrays.asList(null, null));
        assertEquals("error.agent.sync.invalidTarget", resource.forceSyncBulk(onlyNulls).getMessage());

        AgentBulkSyncRequest both = byDevices(1);
        both.setConfigurationId(OWN_CONFIG);
        assertEquals("error.agent.sync.invalidTarget", resource.forceSyncBulk(both).getMessage());

        assertTrue(wakes.isEmpty());
    }

    @Test
    public void enforcesCapOf1000BeforeDeduplication() {
        List<Integer> overCapDuplicates = Collections.nCopies(1001, 1);
        AgentBulkSyncRequest dupReq = new AgentBulkSyncRequest();
        dupReq.setDeviceIds(overCapDuplicates);
        Response dupRes = resource.forceSyncBulk(dupReq);
        assertEquals(Response.ResponseStatus.ERROR, dupRes.getStatus());
        assertEquals("error.agent.sync.tooMany", dupRes.getMessage());

        List<Integer> overCapDistinct = new ArrayList<>();
        for (int i = 1; i <= 1001; i++) {
            overCapDistinct.add(i);
        }
        AgentBulkSyncRequest distinctReq = new AgentBulkSyncRequest();
        distinctReq.setDeviceIds(overCapDistinct);
        assertEquals("error.agent.sync.tooMany", resource.forceSyncBulk(distinctReq).getMessage());
        assertTrue(wakes.isEmpty());

        // Exactly 1000 is allowed (and deduped to 1 wake).
        AgentBulkSyncRequest exactCap = new AgentBulkSyncRequest();
        exactCap.setDeviceIds(Collections.nCopies(1000, 1));
        Response ok = resource.forceSyncBulk(exactCap);
        assertEquals(Response.ResponseStatus.OK, ok.getStatus());
        AgentBulkSyncResponse data = (AgentBulkSyncResponse) ok.getData();
        assertEquals(1, data.getWoken());
        assertEquals(0, data.getNotConnected());
        assertEquals(0, data.getSkipped());
    }

    @Test
    public void validatesSyncModeAndIgnoresUnknownRequestFields() throws Exception {
        for (String bad : new String[]{"", "bogus", "INTERACTIVE", "fast"}) {
            AgentBulkSyncRequest req = byDevices(1);
            req.setMode(bad);
            Response res = resource.forceSyncBulk(req);
            assertEquals(bad, Response.ResponseStatus.ERROR, res.getStatus());
            assertEquals(bad, "error.agent.sync.invalidMode", res.getMessage());
        }
        assertTrue(wakes.isEmpty());

        ObjectMapper mapper = new ObjectMapper();
        AgentBulkSyncRequest parsed = mapper.readValue(
                "{\"deviceIds\":[1],\"mode\":\"interactive\",\"futureField\":123}",
                AgentBulkSyncRequest.class);
        Response res = resource.forceSyncBulk(parsed);
        assertEquals(Response.ResponseStatus.OK, res.getStatus());
        assertEquals(Collections.singletonList("DEV-1:interactive"), wakes);

        AgentBulkSyncRequest explicitCommands = byDevices(1);
        explicitCommands.setMode("commands");
        assertEquals(Response.ResponseStatus.OK, resource.forceSyncBulk(explicitCommands).getStatus());
        assertEquals(Arrays.asList("DEV-1:interactive", "DEV-1:commands"), wakes);
    }

    @Test
    public void deduplicatesDeviceIdsAndCountsWokenNotConnectedAndSkipped() throws Exception {
        login(Fakes.user(9, CUSTOMER, "edit_devices", "devices"), false);
        // 1: accessible + online -> woken (deduped)
        // 2: accessible + offline -> notConnected
        // 3: inaccessible (outside user's groups) -> skipped
        // 4: wiped -> skipped
        // 5: other tenant -> skipped
        // 999: unknown -> skipped
        // null: safely ignored
        AgentBulkSyncRequest req = byDevices(1, 1, null, 2, 2, 3, 4, 5, 999);
        Response res = resource.forceSyncBulk(req);

        assertEquals(Response.ResponseStatus.OK, res.getStatus());
        AgentBulkSyncResponse data = (AgentBulkSyncResponse) res.getData();
        assertEquals(1, data.getWoken());
        assertEquals(1, data.getNotConnected());
        assertEquals(4, data.getSkipped());
        assertEquals(Collections.singletonList("DEV-1:commands"), wakes);

        // Verify exact flat JSON contract { woken, notConnected, skipped }.
        JsonNode json = new ObjectMapper().valueToTree(data);
        assertEquals(1, json.get("woken").asInt());
        assertEquals(1, json.get("notConnected").asInt());
        assertEquals(4, json.get("skipped").asInt());
        assertEquals(3, json.size());
    }

    @Test
    public void configurationSyncEnforcesTenantAndUserAccessAndFiltersAccessibleDevices() {
        // Cross-tenant and unknown configurations fail identically with error.configuration.not.found.
        assertEquals("error.configuration.not.found", resource.forceSyncBulk(byConfig(OTHER_TENANT_CONFIG)).getMessage());
        assertEquals("error.configuration.not.found", resource.forceSyncBulk(byConfig(9999)).getMessage());

        // Configuration-restricted user cannot sync a configuration outside their list.
        login(Fakes.limitedToConfigurations(Fakes.user(9, CUSTOMER, "edit_devices", "devices"), OWN_CONFIG), false);
        assertEquals("error.configuration.not.found", resource.forceSyncBulk(byConfig(RESTRICTED_CONFIG)).getMessage());
        assertTrue(wakes.isEmpty());

        // Accessible configuration with device-group restriction:
        // DEV-1 (accessible, online) -> woken
        // DEV-2 (accessible, offline) -> notConnected
        // DEV-3 (inaccessible) -> filtered out (not woken, not leaked in skipped)
        // DEV-4 (accessible, wiped) -> skipped
        // Also verifies empty deviceIds list + configurationId is accepted.
        AgentBulkSyncRequest req = byConfig(OWN_CONFIG);
        req.setDeviceIds(Collections.emptyList());
        Response res = resource.forceSyncBulk(req);

        assertEquals(Response.ResponseStatus.OK, res.getStatus());
        AgentBulkSyncResponse data = (AgentBulkSyncResponse) res.getData();
        assertEquals(1, data.getWoken());
        assertEquals(1, data.getNotConnected());
        assertEquals(1, data.getSkipped());
        assertEquals(Collections.singletonList("DEV-1:commands"), wakes);

        // Empty configuration returns all zeros cleanly.
        login(Fakes.user(9, CUSTOMER, "edit_devices", "devices"), true);
        Response empty = resource.forceSyncBulk(byConfig(EMPTY_CONFIG));
        assertEquals(Response.ResponseStatus.OK, empty.getStatus());
        AgentBulkSyncResponse emptyData = (AgentBulkSyncResponse) empty.getData();
        assertEquals(0, emptyData.getWoken());
        assertEquals(0, emptyData.getNotConnected());
        assertEquals(0, emptyData.getSkipped());
    }
}
