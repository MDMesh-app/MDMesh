/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.util;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.extension.DesiredConfigContributor;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.ConfigurationTestFixtures;
import com.hmdm.rest.json.agent.DesiredConfig;
import org.junit.Test;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies that {@code config-field-use.json} classifies every non-final declared field of
 * {@link Configuration} and matches what {@link DesiredConfigBuilder} actually reads.
 */
public class ConfigurationFieldUseTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> VALID_USES = new HashSet<String>(
            Arrays.asList("agent", "enroll", "meta", "legacy", "unread", "other"));

    private static Map<String, JsonNode> loadFieldUse() throws Exception {
        InputStream in = ConfigurationFieldUseTest.class.getResourceAsStream("/config-field-use.json");
        assertNotNull("config-field-use.json must exist on the test classpath", in);
        try {
            JsonNode root = MAPPER.readTree(in);
            JsonNode fields = root.get("fields");
            assertNotNull("config-field-use.json must contain a 'fields' object", fields);
            Map<String, JsonNode> result = new LinkedHashMap<String, JsonNode>();
            Iterator<Map.Entry<String, JsonNode>> it = fields.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> entry = it.next();
                result.put(entry.getKey(), entry.getValue());
            }
            return result;
        } finally {
            in.close();
        }
    }

    private static Map<String, Field> nonFinalConfigurationFields() {
        Map<String, Field> result = new LinkedHashMap<String, Field>();
        for (Field f : Configuration.class.getDeclaredFields()) {
            if (!Modifier.isFinal(f.getModifiers())) {
                result.put(f.getName(), f);
            }
        }
        return result;
    }

    @Test
    public void manifestMatchesNonFinalConfigurationFields() throws Exception {
        Map<String, JsonNode> manifest = loadFieldUse();
        Map<String, Field> declared = nonFinalConfigurationFields();

        Set<String> missing = new TreeSet<String>(declared.keySet());
        missing.removeAll(manifest.keySet());
        Set<String> stale = new TreeSet<String>(manifest.keySet());
        stale.removeAll(declared.keySet());

        assertEquals("Unclassified Configuration fields in config-field-use.json", Collections.emptySet(), missing);
        assertEquals("Stale Configuration fields in config-field-use.json", Collections.emptySet(), stale);

        for (Map.Entry<String, JsonNode> entry : manifest.entrySet()) {
            JsonNode useNode = entry.getValue().get("use");
            assertNotNull("Missing 'use' for field " + entry.getKey(), useNode);
            assertTrue("Invalid 'use' for field " + entry.getKey() + ": " + useNode.asText(),
                    VALID_USES.contains(useNode.asText()));
        }
    }

    @Test
    public void desiredConfigMatchesFieldUseClassification() throws Exception {
        Map<String, JsonNode> manifest = loadFieldUse();
        Map<String, Field> declared = nonFinalConfigurationFields();
        List<Application> apps = ConfigurationTestFixtures.richApps();

        Configuration baseConfig = ConfigurationTestFixtures.richConfiguration();
        DesiredConfig baseDesired = DesiredConfigBuilder.build(
                baseConfig, apps, Collections.<DesiredConfigContributor>emptyList());
        String baseJson = DesiredConfigBuilder.canonicalJson(baseDesired);
        String baseRevision = baseDesired.getRevision();

        for (Map.Entry<String, JsonNode> entry : manifest.entrySet()) {
            String fieldName = entry.getKey();
            JsonNode spec = entry.getValue();
            String use = spec.get("use").asText();
            if ("other".equals(use)) {
                continue;
            }

            Field field = declared.get(fieldName);
            assertNotNull("Field must exist on Configuration: " + fieldName, field);
            field.setAccessible(true);

            Configuration perturbed = ConfigurationTestFixtures.richConfiguration();
            Object before = field.get(perturbed);
            Object after = perturbedValue(field, spec);
            assertNotEquals("Perturbed sample must differ from base fixture for field " + fieldName, before, after);
            field.set(perturbed, after);
            assertNotEquals("Stored value after set must differ from base for field " + fieldName,
                    before, field.get(perturbed));

            DesiredConfig desired = DesiredConfigBuilder.build(
                    perturbed, apps, Collections.<DesiredConfigContributor>emptyList());
            String json = DesiredConfigBuilder.canonicalJson(desired);
            String revision = desired.getRevision();

            if ("agent".equals(use)) {
                assertTrue(
                        "Field classified as 'agent' did not change DesiredConfig JSON and revision: " + fieldName,
                        !Objects.equals(baseJson, json) && !Objects.equals(baseRevision, revision));
            } else {
                assertEquals("Non-agent (" + use + ") field changed DesiredConfig JSON: " + fieldName,
                        baseJson, json);
                assertEquals("Non-agent (" + use + ") field changed DesiredConfig revision: " + fieldName,
                        baseRevision, revision);
            }
        }
    }

    private static Object perturbedValue(Field field, JsonNode spec) {
        if (spec.has("sample")) {
            JsonNode sampleNode = spec.get("sample");
            if (sampleNode == null || sampleNode.isNull()) {
                return null;
            }
            JavaType targetType = MAPPER.getTypeFactory().constructType(field.getGenericType());
            return MAPPER.convertValue(sampleNode, targetType);
        }
        return ConfigurationTestFixtures.sample(field.getType());
    }
}
