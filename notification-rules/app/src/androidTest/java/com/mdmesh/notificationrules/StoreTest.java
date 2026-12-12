package com.mdmesh.notificationrules;

import android.content.Context;
import android.content.SharedPreferences;
import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class StoreTest extends AndroidTestCase {
    public void testCorruptRulesAreNotOverwritten() throws Exception {
        SharedPreferences prefs = getContext().getSharedPreferences("store_test", Context.MODE_PRIVATE);
        try {
            prefs.edit().putString("rules", "not json").commit();
            Store store = new Store(prefs);
            assertFalse(store.rulesReadable());
            assertTrue(store.readRules().isEmpty());
            try {
                store.writeRules(new java.util.ArrayList<>());
                fail("Corrupt rules must not be replaced");
            } catch (IllegalStateException expected) { }
            assertEquals("not json", prefs.getString("rules", null));
        } finally {
            prefs.edit().clear().commit();
        }
    }

    public void testNonObjectRuleIsNotOverwritten() throws Exception {
        SharedPreferences prefs = getContext().getSharedPreferences("store_invalid_rule_test", Context.MODE_PRIVATE);
        String original = "[{\"keyword\":\"valid\"},null,42]";
        try {
            prefs.edit().putString("rules", original).commit();
            Store store = new Store(prefs);
            assertFalse(store.rulesReadable());
            try {
                store.writeRules(new java.util.ArrayList<>());
                fail("Invalid rule list must not be replaced");
            } catch (IllegalStateException expected) { }
            assertEquals(original, prefs.getString("rules", null));
        } finally {
            prefs.edit().clear().commit();
        }
    }

    public void testConcurrentStoresKeepAllHistoryEntries() throws Exception {
        SharedPreferences prefs = getContext().getSharedPreferences("store_concurrent_test", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?>[] workers = new Future<?>[8];
            for (int i = 0; i < workers.length; i++) {
                final int worker = i;
                workers[i] = pool.submit(() -> {
                    Store store = new Store(prefs);
                    start.await();
                    for (int j = 0; j < 10; j++)
                        store.addEvent("history", new JSONObject().put("id", worker * 10 + j), 100);
                    return null;
                });
            }
            start.countDown();
            for (Future<?> worker : workers) worker.get();
            JSONArray history = new Store(prefs).read("history");
            assertEquals(80, history.length());
            Set<Integer> ids = new HashSet<>();
            for (int i = 0; i < history.length(); i++) ids.add(history.getJSONObject(i).getInt("id"));
            assertEquals(80, ids.size());
        } finally {
            pool.shutdownNow();
            prefs.edit().clear().commit();
        }
    }

    public void testDisablingDiagnosticsRejectsLateEvent() throws Exception {
        SharedPreferences prefs = getContext().getSharedPreferences("store_diagnostic_test", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        try {
            Store first = new Store(prefs), second = new Store(prefs);
            first.diagnostic(true);
            second.addEvent("events", new JSONObject().put("id", 1), 50);
            first.diagnostic(false);
            second.addEvent("events", new JSONObject().put("id", 2), 50);
            assertEquals(0, first.read("events").length());
        } finally {
            prefs.edit().clear().commit();
        }
    }

    public void testInlineToggleFindsRuleByStableId() throws Exception {
        SharedPreferences prefs = getContext().getSharedPreferences("store_rule_toggle_test", Context.MODE_PRIVATE);
        try {
            prefs.edit().clear().commit();
            Store store = new Store(prefs);
            store.writeRules(java.util.Arrays.asList(rule("first", "First", "one", true),
                    rule("second", "Second", "two", true, false)));

            assertTrue(store.setRuleEnabled("second", "Second", "two", false));

            java.util.List<Rule> rules = store.readRules();
            assertTrue(rules.get(0).enabled());
            assertFalse(rules.get(1).enabled());
            assertFalse(rules.get(1).sound());
        } finally { prefs.edit().clear().commit(); }
    }

    public void testStaleStableIdDoesNotToggleDifferentRuleAtCapturedIndex() throws Exception {
        SharedPreferences prefs = getContext().getSharedPreferences("store_stale_toggle_test", Context.MODE_PRIVATE);
        try {
            prefs.edit().clear().commit();
            Store store = new Store(prefs);
            store.writeRules(java.util.Collections.singletonList(rule("replacement", "New rule", "new", true)));

            assertFalse(store.setRuleEnabled("removed", "Old rule", "old", false));
            assertFalse(store.setRuleEnabled("replacement", "Old rule", "old", false));
            assertTrue(store.readRules().get(0).enabled());
        } finally { prefs.edit().clear().commit(); }
    }

    public void testLegacyRulesAreMigratedWithoutLosingRuleSettings() throws Exception {
        SharedPreferences prefs = getContext().getSharedPreferences("store_legacy_toggle_test", Context.MODE_PRIVATE);
        try {
            prefs.edit().clear().commit();
            JSONObject legacy = new JSONObject().put("name", "Legacy").put("keyword", "old")
                    .put("enabled", true).put("soundDuration", 12).put("soundVolume", 40);
            prefs.edit().putString("rules", new JSONArray().put(legacy).toString()).commit();
            Store store = new Store(prefs);
            assertTrue(store.rulesReadable());
            java.util.List<Rule> rules = store.readRules();
            assertEquals(1, rules.size());
            assertFalse(rules.get(0).id().isEmpty());
            assertEquals("Legacy", rules.get(0).name());
            assertEquals("old", rules.get(0).keyword());
            assertTrue(rules.get(0).enabled());
            assertEquals(12, rules.get(0).soundDuration());
            String migrated = prefs.getString("rules", "");
            assertTrue(migrated.contains(rules.get(0).id()));
            assertFalse(migrated.contains("soundVolume"));
        } finally { prefs.edit().clear().commit(); }
    }

    public void testDeleteRuleUsesStableIdInsteadOfCapturedIndex() throws Exception {
        SharedPreferences prefs = getContext().getSharedPreferences("store_rule_delete_test", Context.MODE_PRIVATE);
        try {
            prefs.edit().clear().commit();
            Store store = new Store(prefs);
            store.writeRules(java.util.Arrays.asList(rule("first", "First", "one", true),
                    rule("second", "Second", "two", true)));

            assertTrue(store.deleteRule("second", "Second", "two"));

            java.util.List<Rule> rules = store.readRules();
            assertEquals(1, rules.size());
            assertEquals("first", rules.get(0).id());
        } finally { prefs.edit().clear().commit(); }
    }

    public void testUnreadableRulesRejectInlineToggleAndDelete() throws Exception {
        SharedPreferences prefs = getContext().getSharedPreferences("store_unreadable_rule_action_test", Context.MODE_PRIVATE);
        String original = "not json";
        try {
            prefs.edit().putString("rules", original).commit();
            Store store = new Store(prefs);
            try { store.setRuleEnabled("id", "Name", "keyword", false); fail("Unreadable rules must not be changed"); }
            catch (IllegalStateException expected) { }
            try { store.deleteRule("id", "Name", "keyword"); fail("Unreadable rules must not be changed"); }
            catch (IllegalStateException expected) { }
            assertEquals(original, prefs.getString("rules", null));
        } finally { prefs.edit().clear().commit(); }
    }

    private Rule rule(String id, String name, String keyword, boolean enabled) throws Exception {
        return Rule.fromJson(new JSONObject().put("id", id).put("name", name).put("keyword", keyword)
                .put("enabled", enabled));
    }

    private Rule rule(String id, String name, String keyword, boolean enabled, boolean sound) throws Exception {
        return Rule.fromJson(new JSONObject().put("id", id).put("name", name).put("keyword", keyword)
                .put("enabled", enabled).put("sound", sound));
    }
}
