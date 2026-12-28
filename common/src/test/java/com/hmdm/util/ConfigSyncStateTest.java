/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.util;

import com.hmdm.util.ConfigSyncState.State;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ConfigSyncStateTest {

    private static final String REV_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String REV_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    @Test
    public void deviceResetRevisionIs64AsciiZeros() {
        assertEquals(64, ConfigSyncState.DEVICE_RESET_REVISION.length());
        assertTrue(ConfigSyncState.DEVICE_RESET_REVISION.matches("^0{64}$"));
    }

    @Test
    public void noConfigurationAndWipedAndUnsupportedTakeTopPrecedence() {
        assertEquals(State.NO_CONFIGURATION, ConfigSyncState.classify(
                null, true, false, true, REV_A, null, "failed", null, true));
        assertEquals(State.WIPED, ConfigSyncState.classify(
                5, true, false, true, REV_A, null, "failed", null, true));
        assertEquals(State.UNSUPPORTED, ConfigSyncState.classify(
                5, false, false, false, REV_A, null, "failed", null, true));
    }

    @Test
    public void activeRetryTakesPrecedenceOverPriorFailureWhenOutOfSync() {
        assertEquals(State.APPLYING, ConfigSyncState.classify(
                5, false, true, false, REV_B, null, "pending", null, true));
        assertEquals(State.APPLYING, ConfigSyncState.classify(
                5, false, true, false, REV_B, REV_A, "delivered", null, true));
        // When already in sync (e.g. agent-upgrade resend), revision match wins over pending/delivered.
        assertEquals(State.IN_SYNC, ConfigSyncState.classify(
                5, false, true, false, REV_B, REV_B, "pending", null, true));
    }

    @Test
    public void newlyEnrolledDeviceWithFailedApplyIsApplyFailedNotNeverSeen() {
        // M2: appliedRevision == null, first config.apply failed -> APPLY_FAILED (never NEVER_SEEN).
        State state = ConfigSyncState.classify(
                5, false, true, false, REV_A, null, "failed", "Failed to apply kiosk pin policy", true);
        assertEquals(State.APPLY_FAILED, state);
        assertFalse(state.isInSync());

        assertEquals(State.APPLY_FAILED, ConfigSyncState.classify(
                5, false, true, false, REV_A, null, "unsupported", null, true));
    }

    @Test
    public void partialFailureOnCurrentRevisionIsApplyFailedAndNotInSync() {
        String detail = "{\"revision\":\"" + REV_A + "\",\"outcomes\":{\"kiosk\":\"applied\",\"policies.usb\":\"failed: Needs device owner\"}}";
        State state = ConfigSyncState.classify(
                5, false, true, false, REV_A, REV_A, "done", detail, true);
        assertEquals(State.APPLY_FAILED, state);
        assertFalse("APPLY_FAILED must never report isInSync() == true", state.isInSync());
    }

    @Test
    public void sameRevisionResendFailureIsApplyFailedEvenWhenAppliedRevisionMatches() {
        String detail = "{\"revision\":\"" + REV_A + "\",\"outcomes\":{\"kiosk\":\"applied\",\"policies.usb\":\"failed: denied\"}}";
        boolean matches = ConfigSyncState.matchesCurrentRevision(REV_A, "{\"revision\":\"" + REV_A + "\"}", detail);
        assertTrue(matches);
        State failed = ConfigSyncState.classify(
                5, false, true, false, REV_A, REV_A, "failed", detail, matches);
        assertEquals(State.APPLY_FAILED, failed);
        assertFalse(failed.isInSync());

        State unsupported = ConfigSyncState.classify(
                5, false, true, false, REV_A, REV_A, "unsupported", null, matches);
        assertEquals(State.APPLY_FAILED, unsupported);
        assertFalse(unsupported.isInSync());
    }

    @Test
    public void staleFailureFromEarlierRevisionDoesNotPoisonInSyncDevice() {
        // B3.2: last command failed for REV_A, but device is now in sync with REV_B.
        String staleDetail = "{\"revision\":\"" + REV_A + "\",\"outcomes\":{\"policies.usb\":\"failed: err\"}}";
        boolean matches = ConfigSyncState.matchesCurrentRevision(REV_B, "{\"revision\":\"" + REV_A + "\"}", staleDetail);
        assertFalse(matches);
        State state = ConfigSyncState.classify(
                5, false, true, false, REV_B, REV_B, "done", staleDetail, matches);
        assertEquals(State.IN_SYNC, state);
        assertTrue(state.isInSync());

        State staleFailedStatus = ConfigSyncState.classify(
                5, false, true, false, REV_B, REV_B, "failed", staleDetail, matches);
        assertEquals(State.IN_SYNC, staleFailedStatus);
        assertTrue(staleFailedStatus.isInSync());
    }

    @Test
    public void obsoleteTargetFailureIsOutOfSyncNotApplyFailed() {
        // Revision A failed while device ran REV_0, then operator saved revision B while device stayed offline.
        String rev0 = "0000000000000000000000000000000000000000000000000000000000000001";
        String staleDetail = "{\"revision\":\"" + REV_A + "\",\"outcomes\":{\"policies.usb\":\"failed: err\"}}";
        boolean matches = ConfigSyncState.matchesCurrentRevision(REV_B, "{\"revision\":\"" + REV_A + "\"}", staleDetail);
        assertFalse(matches);

        assertEquals(State.OUT_OF_SYNC, ConfigSyncState.classify(
                5, false, true, false, REV_B, rev0, "failed", staleDetail, matches));
        assertEquals(State.OUT_OF_SYNC, ConfigSyncState.classify(
                5, false, true, false, REV_B, rev0, "unsupported", staleDetail, matches));
        assertEquals(State.OUT_OF_SYNC, ConfigSyncState.classify(
                5, false, true, false, REV_B, rev0, "done", staleDetail, matches));
    }

    @Test
    public void deferredOutcomeOnCurrentRevisionIsInSyncDeferred() {
        String detail = "{\"revision\":\"" + REV_A + "\",\"outcomes\":{\"policies.wifi\":\"deferred: only network\"}}";
        boolean matches = ConfigSyncState.matchesCurrentRevision(REV_A, "{\"revision\":\"" + REV_A + "\"}", detail);
        assertTrue(matches);
        State state = ConfigSyncState.classify(
                5, false, true, false, REV_A, REV_A, "done", detail, matches);
        assertEquals(State.IN_SYNC_DEFERRED, state);
        assertTrue(state.isInSync());
    }

    @Test
    public void staleDeferredOutcomeFromEarlierRevisionDoesNotTriggerInSyncDeferred() {
        String staleDetail = "{\"revision\":\"" + REV_A + "\",\"outcomes\":{\"policies.wifi\":\"deferred: only network\"}}";
        boolean matches = ConfigSyncState.matchesCurrentRevision(REV_B, "{\"revision\":\"" + REV_A + "\"}", staleDetail);
        assertFalse(matches);
        assertEquals(State.IN_SYNC, ConfigSyncState.classify(
                5, false, true, false, REV_B, REV_B, "done", staleDetail, matches));
    }

    @Test
    public void failedOutcomeBeatsDeferredOutcomeWhenBothPresent() {
        String detail = "{\"revision\":\"" + REV_A + "\",\"outcomes\":{\"policies.wifi\":\"deferred: only network\",\"policies.usb\":\"failed: denied\"}}";
        assertEquals(State.APPLY_FAILED, ConfigSyncState.classify(
                5, false, true, false, REV_A, REV_A, "done", detail, true));
    }

    @Test
    public void appPermissionsUnsupportedAndDeviceResetAndOutOfSyncAndNeverSeen() {
        assertEquals(State.APP_PERMISSIONS_UNSUPPORTED, ConfigSyncState.classify(
                5, false, true, true, REV_B, REV_A, "done", null, false));

        assertEquals(State.DEVICE_RESET, ConfigSyncState.classify(
                5, false, true, false, REV_B, ConfigSyncState.DEVICE_RESET_REVISION, "done", null, false));

        assertEquals(State.OUT_OF_SYNC, ConfigSyncState.classify(
                5, false, true, false, REV_B, REV_A, "done", null, false));

        // Expired command with no appliedRevision is OUT_OF_SYNC, not NEVER_SEEN.
        assertEquals(State.OUT_OF_SYNC, ConfigSyncState.classify(
                5, false, true, false, REV_B, null, "expired", "timed out", true));

        assertEquals(State.NEVER_SEEN, ConfigSyncState.classify(
                5, false, true, false, REV_B, null, null, null, true));
    }

    @Test
    public void unsupportedSectionsPreservesAppPermissionsStateAndGeneralizesOthers() {
        assertEquals(State.APP_PERMISSIONS_UNSUPPORTED, ConfigSyncState.classify(
                5, false, true, Collections.singletonList("appPermissions"), REV_B, REV_A, "done", null, false));
        assertEquals(State.SECTIONS_UNSUPPORTED, ConfigSyncState.classify(
                5, false, true, Collections.singletonList("wifi"), REV_B, REV_A, "done", null, false));
        assertEquals(State.SECTIONS_UNSUPPORTED, ConfigSyncState.classify(
                5, false, true, Arrays.asList("appPermissions", "wifi"), REV_B, REV_A, "done", null, false));
        assertEquals("sections_unsupported", State.SECTIONS_UNSUPPORTED.wire);
        assertFalse(State.SECTIONS_UNSUPPORTED.isInSync());
        assertEquals(State.OUT_OF_SYNC, ConfigSyncState.classify(
                5, false, true, Collections.<String>emptyList(), REV_B, REV_A, "done", null, false));
    }

    @Test
    public void matchesCurrentRevisionChecksPayloadThenDetailThenDefaultsTrue() {
        assertTrue(ConfigSyncState.matchesCurrentRevision(REV_A, "{\"revision\":\"" + REV_A + "\"}", null));
        assertFalse(ConfigSyncState.matchesCurrentRevision(REV_B, "{\"revision\":\"" + REV_A + "\"}", null));
        assertTrue(ConfigSyncState.matchesCurrentRevision(REV_A, null, "{\"revision\":\"" + REV_A + "\",\"outcomes\":{}}"));
        assertFalse(ConfigSyncState.matchesCurrentRevision(REV_B, null, "{\"revision\":\"" + REV_A + "\",\"outcomes\":{}}"));
        assertTrue(ConfigSyncState.matchesCurrentRevision(REV_A, null, null));
        assertTrue(ConfigSyncState.matchesCurrentRevision(REV_A, "not-json", "plain text error"));
        assertFalse(ConfigSyncState.matchesCurrentRevision(null, "{\"revision\":\"" + REV_A + "\"}", null));
    }

    @Test
    public void outcomeHelpersHandleMalformedAndPlainTextDetailsSafely() {
        assertFalse(ConfigSyncState.hasFailedOutcome(null));
        assertFalse(ConfigSyncState.hasFailedOutcome(""));
        assertFalse(ConfigSyncState.hasFailedOutcome("plain text failed: error"));
        assertFalse(ConfigSyncState.hasDeferredOutcome("plain text \"deferred: x\""));
        assertTrue(ConfigSyncState.hasFailedOutcome("{\"outcomes\":{\"k\":\"failed\"}}"));
        assertTrue(ConfigSyncState.hasFailedOutcome("{\"outcomes\":{\"k\":\"failed: reason\"}}"));
        assertTrue(ConfigSyncState.hasDeferredOutcome("{\"outcomes\":{\"k\":\"deferred: only network\"}}"));
        assertFalse(ConfigSyncState.hasDeferredOutcome("{\"outcomes\":{\"k\":\"applied\"}}"));
    }
}
