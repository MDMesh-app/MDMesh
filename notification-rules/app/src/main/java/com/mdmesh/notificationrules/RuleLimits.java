package com.mdmesh.notificationrules;

/** User-configurable rule limits shared by editing, storage and backup validation. */
final class RuleLimits {
    static final int MAX_NAME_LENGTH = 100;
    static final int MAX_KEYWORD_LENGTH = 200;
    static final int MAX_MESSAGE_LENGTH = 200;
    static final int MAX_COOLDOWN_SECONDS = 120;
    static final int COOLDOWN_STEP_SECONDS = 5;
    static final int MAX_OTHER_TEXT_CHARS = 8192;

    private RuleLimits() { }

    static int maxTextLength(String key) {
        switch (key) {
            case "name": return MAX_NAME_LENGTH;
            case "keyword": return MAX_KEYWORD_LENGTH;
            case "message": return MAX_MESSAGE_LENGTH;
            default: return MAX_OTHER_TEXT_CHARS;
        }
    }

    static int characterCount(String value) {
        return value.codePointCount(0, value.length());
    }

    static boolean isValidCooldown(int seconds) {
        return seconds >= 0 && seconds <= MAX_COOLDOWN_SECONDS
                && seconds % COOLDOWN_STEP_SECONDS == 0;
    }
}
