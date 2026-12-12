package com.mdmesh.notificationrules;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class RuleSourceMatcherTest {
    @Test public void emptySourceMatchesNotificationsFromAnyPackage() {
        assertTrue(RuleSourceMatcher.matches("", "com.example.app"));
        assertTrue(RuleSourceMatcher.matches("", "android"));
    }

    @Test public void selectedSourceMatchesOnlySamePackage() {
        assertTrue(RuleSourceMatcher.matches("android", "android"));
        assertFalse(RuleSourceMatcher.matches("android", "com.example.app"));
    }
}
