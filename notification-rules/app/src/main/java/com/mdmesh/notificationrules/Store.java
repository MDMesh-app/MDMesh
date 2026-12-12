package com.mdmesh.notificationrules;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

final class Store {
    private static final Object LOCK = new Object();
    private final SharedPreferences prefs;

    Store(Context context) { this(context.getSharedPreferences("rules", Context.MODE_PRIVATE)); }
    Store(SharedPreferences prefs) { this.prefs = prefs; }

    List<Rule> readRules() {
        synchronized (LOCK) {
            try { return parseRules(prefs.getString("rules", "[]")); }
            catch (JSONException | ClassCastException | IllegalArgumentException e) { return Collections.emptyList(); }
        }
    }

    boolean rulesReadable() {
        synchronized (LOCK) {
            try { parseRules(prefs.getString("rules", "[]")); return true; }
            catch (JSONException | ClassCastException | IllegalArgumentException e) { return false; }
        }
    }

    void writeRules(List<Rule> rules) {
        synchronized (LOCK) {
            if (!rulesReadable()) throw new IllegalStateException("Stored rules are unreadable");
            JSONArray json = toJson(rules);
            try { parseRules(json.toString()); }
            catch (JSONException e) { throw new IllegalArgumentException("Invalid rules", e); }
            prefs.edit().putString("rules", json.toString()).apply();
        }
    }

    private List<Rule> parseRules(String data) throws JSONException {
        JSONArray source = new JSONArray(data);
        List<Rule> rules = new ArrayList<>(source.length());
        JSONArray normalized = new JSONArray();
        Set<String> ids = new HashSet<>();
        Set<String> keywords = new HashSet<>();
        boolean migrated = false;
        for (int i = 0; i < source.length(); i++) {
            if (!(source.opt(i) instanceof JSONObject)) throw new JSONException("Invalid rule");
            JSONObject stored = source.getJSONObject(i);
            JSONObject candidate = new JSONObject(stored.toString());
            Object storedId = candidate.opt("id");
            if (storedId == null || storedId == JSONObject.NULL
                    || storedId instanceof String && ((String) storedId).isEmpty()) {
                candidate.put("id", UUID.randomUUID().toString());
                migrated = true;
            } else if (!(storedId instanceof String)) {
                throw new JSONException("Invalid rule ID");
            }
            if (candidate.has("soundVolume")) {
                candidate.remove("soundVolume");
                migrated = true;
            }
            Rule rule = Rule.fromJson(candidate);
            if (!ids.add(rule.id()) || !keywords.add(normalizedKeyword(rule.keyword())))
                throw new JSONException("Duplicate rule identity or search text");
            rules.add(rule);
            normalized.put(candidate);
        }
        if (migrated && !prefs.edit().putString("rules", normalized.toString()).commit()) {
            throw new JSONException("Could not migrate stored rules");
        }
        return rules;
    }

    private JSONArray toJson(List<Rule> rules) {
        if (rules == null) throw new IllegalArgumentException("Rules are required");
        JSONArray result = new JSONArray();
        Set<String> ids = new HashSet<>();
        Set<String> keywords = new HashSet<>();
        for (Rule rule : rules) {
            if (rule == null || !ids.add(rule.id())
                    || !keywords.add(normalizedKeyword(rule.keyword())))
                throw new IllegalArgumentException("Rules must have unique IDs and search text");
            try { result.put(rule.toJson()); }
            catch (JSONException e) { throw new IllegalArgumentException("Invalid rule", e); }
        }
        return result;
    }

    private String normalizedKeyword(String keyword) {
        return keyword.trim().toLowerCase(Locale.ROOT);
    }

    JSONArray read(String key) {
        if ("rules".equals(key)) throw new IllegalArgumentException("Use readRules for rule data");
        synchronized (LOCK) {
            try { return new JSONArray(prefs.getString(key, "[]")); }
            catch (JSONException | ClassCastException e) { return new JSONArray(); }
        }
    }

    void write(String key, JSONArray value) {
        if ("rules".equals(key)) throw new IllegalArgumentException("Use writeRules for rule data");
        synchronized (LOCK) { prefs.edit().putString(key, value.toString()).apply(); }
    }

    boolean setRuleEnabled(String id, String name, String keyword, boolean enabled) {
        synchronized (LOCK) {
            if (!rulesReadable()) throw new IllegalStateException("Stored rules are unreadable");
            List<Rule> rules = readRules();
            for (int i = 0; i < rules.size(); i++) {
                Rule rule = rules.get(i);
                if (rule.id().equals(id)) {
                    if (!sameText(name, rule.name()) || !sameText(keyword, rule.keyword())) return false;
                    if (rule.enabled() != enabled) {
                        rules.set(i, rule.withEnabled(enabled));
                        writeRules(rules);
                    }
                    return true;
                }
            }
            return false;
        }
    }

    boolean deleteRule(String id, String name, String keyword) {
        synchronized (LOCK) {
            if (!rulesReadable()) throw new IllegalStateException("Stored rules are unreadable");
            List<Rule> rules = readRules();
            for (int i = 0; i < rules.size(); i++) {
                Rule rule = rules.get(i);
                if (rule.id().equals(id)) {
                    if (!sameText(name, rule.name()) || !sameText(keyword, rule.keyword())) return false;
                    rules.remove(i);
                    writeRules(rules);
                    return true;
                }
            }
            return false;
        }
    }

    private boolean sameText(String expected, String actual) {
        return expected == null ? actual.isEmpty() : expected.equals(actual);
    }

    void importRulesIntoEmpty(List<Rule> rules) {
        synchronized (LOCK) {
            if (!rulesReadable() || !readRules().isEmpty()) throw new IllegalStateException("Rules are not empty or unreadable");
            writeRules(rules);
        }
    }

    void addEvent(String key, JSONObject event, int limit) {
        synchronized (LOCK) {
            if (key.equals("events") && !diagnostic()) return;
            JSONArray old = read(key), next = new JSONArray();
            next.put(event);
            for (int i = 0; i < old.length() && next.length() < limit; i++) next.put(old.optJSONObject(i));
            write(key, next);
        }
    }

    boolean diagnostic() { return prefs.getBoolean("diagnostic", false); }

    void diagnostic(boolean enabled) {
        synchronized (LOCK) {
            SharedPreferences.Editor editor = prefs.edit().putBoolean("diagnostic", enabled);
            if (!enabled) editor.putString("events", new JSONArray().toString());
            editor.apply();
        }
    }
}
