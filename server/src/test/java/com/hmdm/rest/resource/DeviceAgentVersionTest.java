/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.google.inject.Guice;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceListSortBy;
import com.hmdm.persistence.domain.DeviceSearchRequest;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.json.view.devicelist.DeviceView;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.Configuration;
import org.junit.After;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Agent version projection, strict sort allowlist, parameterized filter SQL, and distinct-versions access scoping. */
public class DeviceAgentVersionTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static Configuration mybatisConfig;

    @BeforeClass
    public static void loadMapper() throws Exception {
        mybatisConfig = new Configuration();
        mybatisConfig.getTypeAliasRegistry().registerAlias("Device", Device.class);
        mybatisConfig.getTypeAliasRegistry().registerAlias("DeviceSearchRequest", DeviceSearchRequest.class);
        mybatisConfig.getTypeAliasRegistry().registerAlias("DeviceSummaryRequest", com.hmdm.persistence.domain.DeviceSummaryRequest.class);
        mybatisConfig.getTypeAliasRegistry().registerAlias("SummaryConfigItem", com.hmdm.persistence.domain.SummaryConfigItem.class);
        mybatisConfig.getTypeAliasRegistry().registerAlias("Group", com.hmdm.persistence.domain.Group.class);
        String resource = "com/hmdm/persistence/mapper/DeviceMapper.xml";
        try (InputStream in = DeviceMapper.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing mapper resource: " + resource);
            }
            new XMLMapperBuilder(in, mybatisConfig, resource, mybatisConfig.getSqlFragments()).parse();
        }
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void deviceViewSerializesAgentVersionWhenPresentAndOmitsWhenNull() throws Exception {
        Device reported = new Device();
        reported.setId(1);
        reported.setNumber("DEV-1");
        reported.setAgentVersion("0.7.0");
        JsonNode reportedJson = JSON.readTree(JSON.writeValueAsString(new DeviceView(reported)));
        assertEquals("0.7.0", reportedJson.path("agentVersion").asText());

        Device unreported = new Device();
        unreported.setId(2);
        unreported.setNumber("DEV-2");
        JsonNode unreportedJson = JSON.readTree(JSON.writeValueAsString(new DeviceView(unreported)));
        assertFalse("null agentVersion must be omitted", unreportedJson.has("agentVersion"));
    }

    @Test
    public void searchRequestAllowsAgentVersionSortAndRejectsUnknownSortValues() throws Exception {
        DeviceSearchRequest valid = JSON.readValue(
                "{\"sortBy\":\"AGENT_VERSION\",\"sortDir\":\"DESC\",\"agentVersion\":\"0.6.5\"}",
                DeviceSearchRequest.class);
        assertEquals(DeviceListSortBy.AGENT_VERSION, valid.getSortBy());
        assertEquals("DESC", valid.getSortDir());
        assertEquals("0.6.5", valid.getAgentVersion());

        DeviceSearchRequest none = JSON.readValue(
                "{\"agentVersion\":\"__none__\"}",
                DeviceSearchRequest.class);
        assertEquals(DeviceSearchRequest.AGENT_VERSION_NONE, none.getAgentVersion());

        try {
            JSON.readValue("{\"sortBy\":\"1; DROP TABLE devices;--\"}", DeviceSearchRequest.class);
            fail("unknown sortBy value must be rejected by DeviceListSortBy enum allowlist");
        } catch (InvalidFormatException expected) {
            // rejected by strict enum deserialization
        }
    }

    @Test
    public void mapperSqlParameterizesAgentVersionFilterAndHandlesNoneAndBlank() {
        String injection = "0.6.5' OR '1'='1";
        DeviceSearchRequest exact = new DeviceSearchRequest();
        exact.setCustomerId(1);
        exact.setUserId(2);
        exact.setAgentVersion(injection);
        exact.setSortBy(DeviceListSortBy.AGENT_VERSION);
        exact.setSortDir("DESC");

        for (String stmtId : Arrays.asList(
                "com.hmdm.persistence.mapper.DeviceMapper.getAllDevices",
                "com.hmdm.persistence.mapper.DeviceMapper.countAllDevices")) {
            BoundSql bound = boundSql(stmtId, exact);
            assertTrue(stmtId + " must filter by parameterized deviceState.agentVersion",
                    bound.getSql().contains("deviceState.agentVersion = ?"));
            assertFalse(stmtId + " must never inline filter input into SQL",
                    bound.getSql().contains(injection));
            assertTrue(stmtId + " must bind agentVersion parameter",
                    bound.getParameterMappings().stream().anyMatch(p -> "agentVersion".equals(p.getProperty())));
        }

        BoundSql sortedDesc = boundSql("com.hmdm.persistence.mapper.DeviceMapper.getAllDevices", exact);
        String normalizedDesc = sortedDesc.getSql().replaceAll("\\s+", " ");
        assertTrue(normalizedDesc.contains("WHEN 'AGENT_VERSION' = ? THEN (CASE WHEN NULLIF(BTRIM(deviceState.agentVersion), '') IS NULL THEN NULL"));
        assertTrue(normalizedDesc.contains("NULLIF(BTRIM(deviceState.agentVersion), '') AS agentVersion"));
        assertTrue(normalizedDesc.contains("ORDER BY sortingValue DESC NULLS LAST"));
        assertTrue(normalizedDesc.contains("ORDER BY allowedDevices.sortingValue DESC NULLS LAST"));

        DeviceSearchRequest asc = new DeviceSearchRequest();
        asc.setCustomerId(1);
        asc.setUserId(2);
        asc.setSortBy(DeviceListSortBy.AGENT_VERSION);
        asc.setSortDir("ASC");
        String normalizedAsc = boundSql("com.hmdm.persistence.mapper.DeviceMapper.getAllDevices", asc)
                .getSql().replaceAll("\\s+", " ");
        assertTrue(normalizedAsc.contains("ORDER BY sortingValue NULLS LAST"));
        assertTrue(normalizedAsc.contains("ORDER BY allowedDevices.sortingValue NULLS LAST"));

        DeviceSearchRequest none = new DeviceSearchRequest();
        none.setCustomerId(1);
        none.setUserId(2);
        none.setAgentVersion(DeviceSearchRequest.AGENT_VERSION_NONE);
        for (String stmtId : Arrays.asList(
                "com.hmdm.persistence.mapper.DeviceMapper.getAllDevices",
                "com.hmdm.persistence.mapper.DeviceMapper.countAllDevices")) {
            BoundSql bound = boundSql(stmtId, none);
            assertTrue(stmtId + " must match NULL or empty agentVersion for __none__",
                    bound.getSql().contains("deviceState.agentVersion IS NULL OR BTRIM(deviceState.agentVersion) = ''"));
            assertFalse(stmtId + " must not compare __none__ literally",
                    bound.getSql().contains("__none__"));
        }

        DeviceSearchRequest blank = new DeviceSearchRequest();
        blank.setCustomerId(1);
        blank.setUserId(2);
        blank.setAgentVersion("");
        BoundSql unfiltered = boundSql("com.hmdm.persistence.mapper.DeviceMapper.countAllDevices", blank);
        assertFalse(unfiltered.getSql().contains("deviceState.agentVersion = ?"));
        assertFalse(unfiltered.getSql().contains("deviceState.agentVersion IS NULL"));
    }

    @Test
    public void distinctAgentVersionsScopesToCurrentUserAndCustomer() {
        AtomicInteger seenUser = new AtomicInteger(-1);
        AtomicInteger seenCustomer = new AtomicInteger(-1);
        List<String> versions = Arrays.asList("0.7.0", "0.6.5");
        DeviceMapper mapper = (DeviceMapper) Proxy.newProxyInstance(
                DeviceMapper.class.getClassLoader(),
                new Class<?>[]{DeviceMapper.class},
                (proxy, method, args) -> {
                    if ("getDistinctAgentVersions".equals(method.getName())) {
                        seenUser.set((Integer) args[0]);
                        seenCustomer.set((Integer) args[1]);
                        return versions;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        DeviceDAO dao = new DeviceDAO(mapper, null, Guice.createInjector(), null, 3);
        DeviceResource resource = new DeviceResource(dao, null, null, null, null, null, null);

        // Unauthenticated context returns empty list without touching mapper.
        assertEquals(Collections.emptyList(), dao.getDistinctAgentVersions());
        assertEquals(-1, seenUser.get());

        SecurityContext.init(Fakes.user(42, 7));
        Response res = resource.getAgentVersions();
        assertEquals(Response.ResponseStatus.OK, res.getStatus());
        assertEquals(versions, res.getData());
        assertEquals(42, seenUser.get());
        assertEquals(7, seenCustomer.get());
        assertNull(res.getMessage());
    }

    private static BoundSql boundSql(String statementId, DeviceSearchRequest request) {
        MappedStatement ms = mybatisConfig.getMappedStatement(statementId);
        return ms.getBoundSql(request);
    }
}
