/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.testsupport.Fakes;
import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

import static org.junit.Assert.assertTrue;

/**
 * Verifies {@code configurations.policies} SQL in {@link ConfigurationMapper}: omitted updates keep stored
 * policies via {@code COALESCE}, and inserts default null policies to {@code '{}'::jsonb}.
 */
public class ConfigurationMapperPoliciesTest {

    private static String squash(String sql) {
        return sql.replaceAll("\\s+", " ");
    }

    @Test
    public void updateKeepsStoredPoliciesWhenOmitted() {
        String sql = squash(Fakes.sqlOf(ConfigurationMapper.class, "updateConfiguration"));
        assertTrue(sql, sql.contains("policies=COALESCE(CAST(#{policies} AS jsonb), policies)"));
    }

    @Test
    public void insertStoresEmptyObjectWhenOmitted() {
        InputStream in = ConfigurationMapper.class.getResourceAsStream("ConfigurationMapper.xml");
        String xml = squash(new Scanner(in, StandardCharsets.UTF_8.name()).useDelimiter("\\A").next());
        String insert = xml.substring(xml.indexOf("<insert id=\"insertConfiguration\""), xml.indexOf("</insert>"));
        assertTrue(insert, insert.contains(", policies, extensions) VALUES"));
        assertTrue(insert, insert.contains("COALESCE(CAST(#{policies} AS jsonb), '{}'::jsonb)"));
    }
}
