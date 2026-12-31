package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.security.Actor;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class CommandHistoryViewTest {

    private static AgentCommand cmd(String type, String payload) {
        AgentCommand c = new AgentCommand();
        c.setId(7); c.setDeviceNumber("dev-1"); c.setType(type); c.setPayload(payload);
        c.setRequiresCapability("device.configApply");
        c.setStatus("done"); c.setCreatedAt(10L); c.setDeliveredAt(20L); c.setCompletedAt(30L); c.setDetail("ok");
        return c;
    }

    @Test public void copies_lifecycle_fields() {
        CommandHistoryView v = CommandHistoryView.from(cmd("device.lock", "{}"), false);
        assertEquals(Integer.valueOf(7), v.getId());
        assertEquals("device.lock", v.getType());
        assertEquals("done", v.getStatus());
        assertEquals("ok", v.getDetail());
        assertEquals(Long.valueOf(10L), v.getCreatedAt());
        assertEquals(Long.valueOf(20L), v.getDeliveredAt());
        assertEquals(Long.valueOf(30L), v.getCompletedAt());
        assertNull(v.getSubject());
    }

    @Test public void serialises_exactly_the_view_fields_and_never_the_payload() throws Exception {
        String secret = "{\"kiosk\":{\"password\":\"SECRET-HASH\"},\"revision\":\"abc\"}";
        String json = new ObjectMapper().writeValueAsString(CommandHistoryView.from(cmd("config.apply", secret), true));
        assertFalse(json, json.contains("SECRET-HASH"));
        List<String> keys = new java.util.ArrayList<String>();
        new ObjectMapper().readTree(json).fieldNames().forEachRemaining(keys::add);
        Collections.sort(keys);
        // no payload, deviceNumber or requiresCapability key; null subject omitted (not "subject":null)
        assertEquals(Arrays.asList("completedAt", "createdAt", "deliveredAt", "detail", "id", "status", "type"), keys);
    }

    @Test public void a_return_to_configured_kiosk_adds_only_configured() throws Exception {
        AgentCommand c = cmd("kiosk.enter", "{\"mode\":\"launcher\",\"password\":\"SECRET\"}");
        c.setConfigured(true);
        c.setDeliveredKioskGeneration(3L);
        String json = new ObjectMapper().writeValueAsString(CommandHistoryView.from(c, true));
        List<String> keys = new java.util.ArrayList<String>();
        new ObjectMapper().readTree(json).fieldNames().forEachRemaining(keys::add);
        Collections.sort(keys);
        assertEquals(Arrays.asList("completedAt", "configured", "createdAt", "deliveredAt", "detail", "id", "status",
                "type"), keys);
        assertTrue(json, json.contains("\"configured\":true"));
    }

    @Test public void subject_is_the_package_for_app_commands() {
        assertEquals("com.example", CommandHistoryView.subjectOf("app.install", "{\"packageName\":\"com.example\",\"url\":\"https://x/a.apk\"}"));
        assertEquals("com.example", CommandHistoryView.subjectOf("app.uninstall", "{\"packageName\":\"com.example\"}"));
        String json;
        try {
            json = new ObjectMapper().writeValueAsString(CommandHistoryView.from(cmd("app.uninstall", "{\"packageName\":\"com.example\"}"), false));
        } catch (Exception e) { throw new AssertionError(e); }
        assertTrue(json, json.contains("\"subject\":\"com.example\""));
    }

    @Test public void subject_null_for_other_types_even_with_packageName() {
        assertNull(CommandHistoryView.subjectOf("app.launch", "{\"packageName\":\"com.example\"}"));
        assertNull(CommandHistoryView.subjectOf("App.Install", "{\"packageName\":\"com.example\"}"));
        assertNull(CommandHistoryView.subjectOf(" app.install", "{\"packageName\":\"com.example\"}"));
        assertNull(CommandHistoryView.subjectOf(null, "{\"packageName\":\"com.example\"}"));
    }

    @Test public void subject_null_when_the_payload_has_no_usable_package() {
        // Full parsing rules are pinned in CommandPayloadsTest; here: the view delegates and never throws.
        assertNull(CommandHistoryView.subjectOf("app.install", null));
        assertNull(CommandHistoryView.subjectOf("app.install", "not json"));
        assertNull(CommandHistoryView.subjectOf("app.install", "{\"packageName\":42}"));
        assertNull(CommandHistoryView.from(cmd("app.install", "{broken"), false).getSubject());
    }

    @Test public void fromAll_maps_in_order_and_handles_empty_and_null() {
        assertEquals(Collections.emptyList(), CommandHistoryView.fromAll(null, false));
        assertEquals(Collections.emptyList(), CommandHistoryView.fromAll(Collections.<AgentCommand>emptyList(), false));
        List<CommandHistoryView> out = CommandHistoryView.fromAll(Arrays.asList(
                cmd("app.uninstall", "{\"packageName\":\"com.a\"}"), cmd("device.lock", null)), false);
        assertEquals(2, out.size());
        assertEquals("com.a", out.get(0).getSubject());
        assertEquals("device.lock", out.get(1).getType());
        assertNull(out.get(1).getSubject());
    }

    private static AgentCommand by(Actor a) {
        AgentCommand c = cmd("device.lock", "{}");
        c.recordActor(a);
        return c;
    }

    private static Map<String, Object> whoKeys(AgentCommand c, boolean showLogins) {
        Map<String, Object> m = new ObjectMapper().convertValue(CommandHistoryView.from(c, showLogins),
                new TypeReference<Map<String, Object>>() { });
        m.keySet().retainAll(Arrays.asList("origin", "createdBy", "createdByLogin", "createdAs"));
        return m;
    }

    private static Map<String, Object> who(String... keysAndValues) {
        Map<String, Object> m = new HashMap<String, Object>();
        for (int i = 0; i < keysAndValues.length; i += 2) m.put(keysAndValues[i], keysAndValues[i + 1]);
        return m;
    }

    @Test public void without_logins_only_the_origin_shows_and_support_reads_as_a_user() {
        assertEquals(who("origin", "user"), whoKeys(by(new Actor("user", 9, "bob", "alice")), false));
        assertEquals(who("origin", "user"), whoKeys(by(new Actor("support", 1, "admin", "alice")), false));
        assertEquals(who("origin", "server"), whoKeys(by(new Actor("server", null, null, null)), false));
    }

    @Test public void with_logins_support_keeps_its_login_to_itself_and_the_id_never_shows() {
        assertEquals(who("origin", "user", "createdByLogin", "bob", "createdAs", "alice"),
                whoKeys(by(new Actor("user", 9, "bob", "alice")), true));
        assertEquals(who("origin", "user", "createdByLogin", "bob"),
                whoKeys(by(new Actor("user", 9, "bob", null)), true));
        assertEquals(who("origin", "support", "createdAs", "alice"),
                whoKeys(by(new Actor("support", 1, "admin", "alice")), true));
    }

    @Test public void a_row_from_before_says_nothing_of_who() {
        assertEquals(who(), whoKeys(cmd("device.lock", "{}"), true));
    }

    @Test public void pending_row_computes_expiresAt_from_default_pending_ttl() throws Exception {
        AgentCommand c = cmd("device.lock", "{}");
        c.setStatus("pending");
        c.setCreatedAt(1_700_000_000_000L);
        c.setDeliveredAt(null);
        c.setCompletedAt(null);
        c.setDetail(null);

        CommandHistoryView v = CommandHistoryView.from(c, false);
        long expected = 1_700_000_000_000L + AgentCommandDAO.DEFAULT_PENDING_TTL_MS;
        assertEquals(Long.valueOf(expected), v.getExpiresAt());
        String json = new ObjectMapper().writeValueAsString(v);
        assertTrue(json, json.contains("\"expiresAt\":" + expected));

        c.setCreatedAt(null);
        assertNull(CommandHistoryView.from(c, false).getExpiresAt());
    }

    @Test public void pending_row_prefers_explicit_pendingExpiresAt_over_default_ttl() throws Exception {
        AgentCommand c = cmd("device.lock", "{}");
        c.setStatus("pending");
        c.setCreatedAt(1_700_000_000_000L);
        long sevenDayExpiry = 1_700_000_000_000L + AgentCommandDAO.SCHEDULED_PENDING_TTL_MS;
        c.setPendingExpiresAt(sevenDayExpiry);
        c.setDeliveredAt(null);
        c.setCompletedAt(null);
        c.setDetail(null);

        CommandHistoryView v = CommandHistoryView.from(c, false);
        assertEquals(Long.valueOf(sevenDayExpiry), v.getExpiresAt());
        String json = new ObjectMapper().writeValueAsString(v);
        assertTrue(json, json.contains("\"expiresAt\":" + sevenDayExpiry));
    }

    @Test public void non_pending_rows_omit_expiresAt() throws Exception {
        for (String status : Arrays.asList("delivered", "accepted", "done", "failed", "expired", "unsupported")) {
            AgentCommand c = cmd("device.lock", "{}");
            c.setStatus(status);
            CommandHistoryView v = CommandHistoryView.from(c, false);
            assertNull("status " + status, v.getExpiresAt());
            String json = new ObjectMapper().writeValueAsString(v);
            assertFalse("status " + status + ": " + json, json.contains("expiresAt"));
        }
    }
}
