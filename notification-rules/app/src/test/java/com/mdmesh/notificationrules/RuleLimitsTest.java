package com.mdmesh.notificationrules;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public final class RuleLimitsTest {
    @Test public void countsUnicodeCodePointsRatherThanUtf16Units() {
        assertEquals(1, RuleLimits.characterCount("😀"));
        assertEquals(3, RuleLimits.characterCount("A😀Б"));
    }

    @Test public void definesLimitsForUserEnteredRuleText() {
        assertEquals(100, RuleLimits.MAX_NAME_LENGTH);
        assertEquals(200, RuleLimits.MAX_KEYWORD_LENGTH);
        assertEquals(200, RuleLimits.MAX_MESSAGE_LENGTH);
        assertEquals(120, RuleLimits.MAX_COOLDOWN_SECONDS);
        assertEquals(5, RuleLimits.COOLDOWN_STEP_SECONDS);
    }

    @Test public void cooldownChoicesUseFiveSecondSteps() {
        for (int seconds = 0; seconds <= RuleLimits.MAX_COOLDOWN_SECONDS; seconds++) {
            assertEquals(seconds % RuleLimits.COOLDOWN_STEP_SECONDS == 0,
                    RuleLimits.isValidCooldown(seconds));
        }
        assertEquals(false, RuleLimits.isValidCooldown(-5));
        assertEquals(false, RuleLimits.isValidCooldown(125));
    }
}
