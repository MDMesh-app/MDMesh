package com.mdmesh.notificationrules;

import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class SignalNotificationOwnerTest {
    @Test public void onlyAssociatedUntaggedNotificationMatches() {
        SignalNotificationOwner owner = new SignalNotificationOwner();
        owner.set(17, "rule-a");
        assertTrue(owner.matches(null, 17));
        assertFalse(owner.matches(null, 18));
        assertFalse(owner.matches("notification-preview", 17));
        assertTrue(owner.matchesRule("rule-a"));
        assertFalse(owner.matchesRule("rule-b"));
        owner.clear();
        assertFalse(owner.matches(null, 17));
        assertFalse(owner.matchesRule("rule-a"));
    }

    @Test public void replacingSignalReplacesOwner() {
        SignalNotificationOwner owner = new SignalNotificationOwner();
        owner.set(17, "rule-a");
        owner.set(18, "rule-b");
        assertFalse(owner.matches(null, 17));
        assertTrue(owner.matches(null, 18));
        assertFalse(owner.matchesRule("rule-a"));
        assertTrue(owner.matchesRule("rule-b"));
        owner.set(null);
        assertFalse(owner.matches(null, 18));
    }
}
