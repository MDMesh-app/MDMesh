package com.mdmesh.notificationrules;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** Immutable domain model for a notification rule. JSON is used only at storage and backup boundaries. */
final class Rule {
    static final String MODE_CHANGED = "changed";
    static final String MODE_NEW = "new";
    static final String MODE_ALL = "all";
    static final String DEFAULT_MODE = MODE_ALL;
    private static final Set<String> MATCH_TYPES = new HashSet<>(Arrays.asList("contains", "exact", "starts", "ends"));
    private static final Set<String> MODES = new HashSet<>(Arrays.asList(MODE_CHANGED, MODE_NEW, MODE_ALL));
    private static final Set<String> FIELDS = new HashSet<>(Arrays.asList(
            "id", "name", "keyword", "sourcePackage", "message", "soundUri", "matchType", "mode",
            "enabled", "sound", "vibrate", "show", "cooldown", "soundDuration", "revision"));

    private final String id;
    private final String name;
    private final String keyword;
    private final String sourcePackage;
    private final String message;
    private final String soundUri;
    private final String matchType;
    private final String mode;
    private final boolean enabled;
    private final boolean sound;
    private final boolean vibrate;
    private final boolean show;
    private final int cooldown;
    private final int soundDuration;
    private final int revision;

    private Rule(String id, String name, String keyword, String sourcePackage, String message, String soundUri,
                 String matchType, String mode, boolean enabled, boolean sound, boolean vibrate,
                 boolean show, int cooldown, int soundDuration, int revision) {
        this.id = id;
        this.name = name;
        this.keyword = keyword;
        this.sourcePackage = sourcePackage;
        this.message = message;
        this.soundUri = soundUri;
        this.matchType = matchType;
        this.mode = mode;
        this.enabled = enabled;
        this.sound = sound;
        this.vibrate = vibrate;
        this.show = show;
        this.cooldown = cooldown;
        this.soundDuration = soundDuration;
        this.revision = revision;
    }

    static Rule fromJson(JSONObject json) throws JSONException {
        if (json == null) throw new JSONException("Rule is required");
        Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!FIELDS.contains(key)) throw new JSONException("Unknown rule field: " + key);
        }

        String id = requiredText(json, "id");
        if (!id.equals(json.getString("id"))) throw new JSONException("Rule ID must be trimmed");
        String name = requiredText(json, "name");
        String keyword = requiredText(json, "keyword");
        String sourcePackage = optionalText(json, "sourcePackage", "");
        if (!sourcePackage.equals(sourcePackage.trim()) || sourcePackage.indexOf('\u0000') >= 0)
            throw new JSONException("Invalid source package");
        String matchType = optionalText(json, "matchType", "contains");
        String mode = optionalText(json, "mode", DEFAULT_MODE);
        if (!MATCH_TYPES.contains(matchType)) throw new JSONException("Invalid match type");
        if (!MODES.contains(mode)) throw new JSONException("Invalid rule mode");
        int cooldown = optionalNumber(json, "cooldown", 10, 0, RuleLimits.MAX_COOLDOWN_SECONDS);
        if (!RuleLimits.isValidCooldown(cooldown)) throw new JSONException("Invalid cooldown");

        return new Rule(id, name, keyword, sourcePackage,
                optionalText(json, "message", ""), optionalText(json, "soundUri", ""),
                matchType, mode,
                optionalBoolean(json, "enabled", true), optionalBoolean(json, "sound", true),
                optionalBoolean(json, "vibrate", true), optionalBoolean(json, "show", true),
                cooldown,
                optionalNumber(json, "soundDuration", SignalDuration.DEFAULT_SECONDS,
                        SignalDuration.MIN_SECONDS, SignalDuration.MAX_SECONDS),
                optionalNumber(json, "revision", 1, 1, Integer.MAX_VALUE));
    }

    JSONObject toJson() throws JSONException {
        return new JSONObject().put("id", id).put("name", name).put("keyword", keyword)
                .put("sourcePackage", sourcePackage)
                .put("message", message).put("soundUri", soundUri).put("matchType", matchType)
                .put("mode", mode).put("enabled", enabled).put("sound", sound)
                .put("vibrate", vibrate).put("show", show).put("cooldown", cooldown)
                .put("soundDuration", soundDuration).put("revision", revision);
    }

    Rule withEnabled(boolean value) {
        return new Rule(id, name, keyword, sourcePackage, message, soundUri, matchType, mode,
                value, sound, vibrate, show, cooldown, soundDuration, revision);
    }

    private static String requiredText(JSONObject json, String key) throws JSONException {
        Object value = json.opt(key);
        if (!(value instanceof String)) throw new JSONException("Missing or invalid " + key);
        String text = (String) value;
        if (text.trim().isEmpty() || RuleLimits.characterCount(text) > RuleLimits.maxTextLength(key))
            throw new JSONException("Invalid " + key);
        return text;
    }

    private static String optionalText(JSONObject json, String key, String fallback) throws JSONException {
        if (!json.has(key)) return fallback;
        Object value = json.opt(key);
        if (!(value instanceof String)
                || RuleLimits.characterCount((String) value) > RuleLimits.maxTextLength(key))
            throw new JSONException("Invalid " + key);
        return (String) value;
    }

    private static boolean optionalBoolean(JSONObject json, String key, boolean fallback) throws JSONException {
        if (!json.has(key)) return fallback;
        Object value = json.opt(key);
        if (!(value instanceof Boolean)) throw new JSONException("Invalid " + key);
        return (Boolean) value;
    }

    private static int optionalNumber(JSONObject json, String key, int fallback, int min, int max) throws JSONException {
        if (!json.has(key)) return fallback;
        Object value = json.opt(key);
        if (!(value instanceof Number)) throw new JSONException("Invalid " + key);
        double number = ((Number) value).doubleValue();
        if (!Double.isFinite(number) || number != Math.rint(number) || number < min || number > max)
            throw new JSONException("Invalid " + key);
        return (int) number;
    }

    String id() { return id; }
    String name() { return name; }
    String keyword() { return keyword; }
    String sourcePackage() { return sourcePackage; }
    String message() { return message; }
    String soundUri() { return soundUri; }
    String matchType() { return matchType; }
    String mode() { return mode; }
    boolean enabled() { return enabled; }
    boolean sound() { return sound; }
    boolean vibrate() { return vibrate; }
    boolean show() { return show; }
    int cooldown() { return cooldown; }
    int soundDuration() { return soundDuration; }
    int revision() { return revision; }
}
