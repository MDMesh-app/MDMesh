package com.hmdm.persistence.domain;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/** A copy carries every field of its source, so a field newCopy forgets fails here. */
public class ConfigurationCopyTest {

    /** The source's identity, and what a request or an answer carries without storing it. */
    private static final List<String> NOT_COPIED = Arrays.asList("id", "version", "qrCodeKey", "selected", "baseUrl",
            "filesToRemove", "backgroundImageAction", "locationServicesAction");

    @Test
    public void aCopyCarriesEveryField() throws Exception {
        for (Field f : Configuration.class.getDeclaredFields()) {
            if (Modifier.isFinal(f.getModifiers()) || NOT_COPIED.contains(f.getName())) continue;
            f.setAccessible(true);
            Configuration source = new Configuration();
            f.set(source, ConfigurationTestFixtures.sample(f.getType()));
            assertNotEquals(f.getName() + " sample", f.get(new Configuration()), f.get(source));
            assertEquals(f.getName(), f.get(source), f.get(source.newCopy()));
        }
    }
}
