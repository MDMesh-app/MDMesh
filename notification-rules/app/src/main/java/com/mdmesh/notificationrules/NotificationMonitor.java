package com.mdmesh.notificationrules;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import org.json.JSONObject;
import org.json.JSONException;
import java.util.HashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;

public final class NotificationMonitor extends NotificationListenerService {
    private static final int MAX_DIAGNOSTIC_FIELDS = 32;
    private static final int MAX_DIAGNOSTIC_FIELD_CHARS = 512;
    private static final int MAX_DIAGNOSTIC_TEXT_CHARS = 4096;
    private final Map<String, String> observed = new HashMap<>();
    private final Map<String, Long> lastRun = new HashMap<>();
    static volatile boolean connected;
    private Store store;
    private ActiveSignalController signal;

    @Override public void onCreate() { super.onCreate(); store = new Store(this); signal = ActiveSignalController.get(this); }
    @Override public void onListenerConnected() {
        connected = true;
        observed.clear();
        try { for (StatusBarNotification sbn : getActiveNotifications()) observed.put(sbn.getKey(), content(sbn.getNotification())); }
        catch (SecurityException ignored) { }
    }
    @Override public void onListenerDisconnected() { connected = false; observed.clear(); }
    @Override public void onDestroy() { connected = false; signal.stop(); super.onDestroy(); }
    @Override public void onNotificationRemoved(StatusBarNotification sbn) { observed.remove(sbn.getKey()); }
    @Override public void onNotificationRemoved(StatusBarNotification sbn, RankingMap rankingMap, int reason) {
        observed.remove(sbn.getKey());
        if (sbn.getPackageName().equals(getPackageName()) && (reason == REASON_CLICK || reason == REASON_CANCEL))
            signal.stopIfNotification(sbn.getTag(), sbn.getId());
    }
    static void stopSignal(android.content.Context context) {
        ActiveSignalController.stop(context);
    }
    static void stopSignalForRule(android.content.Context context, String ruleId) {
        ActiveSignalController.get(context).stopIfRule(ruleId);
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn, RankingMap rankingMap) {
        if (sbn.getPackageName().equals(getPackageName())) return;
        Notification notification = sbn.getNotification();
        List<String> fields = contentFields(notification);
        String text = String.join("\n", fields);
        String previous = observed.put(sbn.getKey(), text);
        String event = previous == null ? "new" : previous.equals(text) ? "update" : "changed";
        String channel = notification.getChannelId() == null ? "" : notification.getChannelId();
        String channelName = "";
        Ranking ranking = new Ranking();
        if (rankingMap != null && rankingMap.getRanking(sbn.getKey(), ranking) && ranking.getChannel() != null)
            channelName = String.valueOf(ranking.getChannel().getName());
        if (store.diagnostic()) {
            try {
                JSONObject item = new JSONObject().put("package", sbn.getPackageName()).put("channel", channel)
                        .put("channelName", bounded(channelName, MAX_DIAGNOSTIC_FIELD_CHARS))
                        .put("text", diagnosticText(fields)).put("event", event).put("time", System.currentTimeMillis());
                store.addEvent("events", item, 50);
            } catch (Exception ignored) { }
        }
        List<Rule> rules = store.readRules();
        RuleSignalSelector signalSelector = new RuleSignalSelector();
        for (Rule rule : rules) {
            if (!rule.enabled()) continue;
            if (!RuleSourceMatcher.matches(rule.sourcePackage(), sbn.getPackageName())) continue;
            String id = rule.id();
            if (!RuleEventMatcher.matches(fields, rule.keyword(), rule.matchType(), rule.mode(), event)) continue;
            long now = android.os.SystemClock.elapsedRealtime();
            long cooldown = rule.cooldown() * 1000L;
            if (RuleCooldown.active(lastRun.get(id), now, cooldown)) {
                if (store.diagnostic()) log(rule, getString(R.string.rule_skipped_cooldown));
                continue;
            }
            lastRun.put(id, now);
            boolean runSignal = signalSelector.select(rule.sound(), rule.vibrate());
            if (!runSignal && store.diagnostic() && (rule.sound() || rule.vibrate()))
                log(rule, getString(R.string.rule_signal_skipped));
            alert(rule, runSignal);
        }
    }

    private String content(Notification n) {
        return String.join("\n", contentFields(n));
    }

    private List<String> contentFields(Notification n) {
        List<String> result = new ArrayList<>();
        Bundle b = n.extras;
        if (b == null) return result;
        for (String key : new String[]{Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT, Notification.EXTRA_SUB_TEXT, Notification.EXTRA_SUMMARY_TEXT}) {
            CharSequence value = b.getCharSequence(key);
            if (value != null && value.length() > 0) result.add(value.toString().trim());
        }
        CharSequence[] lines = b.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null) for (CharSequence line : lines) if (line != null && line.length() > 0) result.add(line.toString().trim());
        return result;
    }

    private String diagnosticText(List<String> fields) {
        StringBuilder result = new StringBuilder(Math.min(MAX_DIAGNOSTIC_TEXT_CHARS, fields.size() * 64));
        int count = Math.min(fields.size(), MAX_DIAGNOSTIC_FIELDS);
        boolean truncated = fields.size() > count;
        for (int i = 0; i < count && result.length() < MAX_DIAGNOSTIC_TEXT_CHARS; i++) {
            boolean separator = result.length() > 0;
            int remaining = MAX_DIAGNOSTIC_TEXT_CHARS - result.length() - (separator ? 1 : 0);
            if (remaining <= 0) { truncated = true; break; }
            if (separator) result.append('\n');
            int limit = Math.min(MAX_DIAGNOSTIC_FIELD_CHARS, remaining);
            String field = fields.get(i);
            if (field.length() > limit) truncated = true;
            field = bounded(field, limit);
            result.append(field);
        }
        if (result.length() == MAX_DIAGNOSTIC_TEXT_CHARS && fields.size() > count) truncated = true;
        if (truncated) {
            if (result.length() >= MAX_DIAGNOSTIC_TEXT_CHARS) result.setLength(MAX_DIAGNOSTIC_TEXT_CHARS - 1);
            result.append('\u2026');
        }
        return result.toString();
    }

    private String bounded(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) return value == null ? "" : value;
        if (maxChars <= 0) return "";
        if (maxChars <= 1) return "\u2026";
        return value.substring(0, maxChars - 1) + "\u2026";
    }

    private void log(JSONObject rule, String result) {
        try { store.addEvent("history", new JSONObject().put("name", rule.optString("name")).put("time", System.currentTimeMillis()).put("result", result), 100); }
        catch (Exception ignored) { }
    }

    private void log(Rule rule, String result) {
        try { log(rule.toJson(), result); }
        catch (JSONException ignored) { }
    }

    private void alert(Rule rule, boolean runSignal) {
        JSONObject ruleData;
        try { ruleData = rule.toJson(); }
        catch (JSONException e) { return; }
        NotificationManager manager = getSystemService(NotificationManager.class);
        AudioManager audio = getSystemService(AudioManager.class);
        boolean soundAllowed = manager.getCurrentInterruptionFilter() == NotificationManager.INTERRUPTION_FILTER_ALL
                && audio.getRingerMode() == AudioManager.RINGER_MODE_NORMAL && audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION) > 0;
        Integer notificationId = null;
        if (rule.show()) {
            String channelId = RuleChannels.id(ruleData);
            NotificationChannel channel = RuleChannels.ensure(this, ruleData);
            if (!manager.areNotificationsEnabled() || channel == null || channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                log(rule, getString(R.string.own_notification_disabled));
            } else {
                Intent intent = new Intent(this, MainActivity.class);
                intent.setData(new android.net.Uri.Builder().scheme("notify-rules").authority("rule")
                        .appendPath(rule.id()).build());
                intent.putExtra(MainActivity.EXTRA_OPEN_RULE_ID, rule.id());
                intent.putExtra(MainActivity.EXTRA_STOP_SIGNAL, true);
                intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                PendingIntent pending = PendingIntent.getActivity(this, rule.id().hashCode(), intent,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                Intent stopIntent = new Intent(this, StopSignalReceiver.class);
                PendingIntent stopPending = PendingIntent.getBroadcast(this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                Notification.Builder builder = new Notification.Builder(this, channelId).setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle(rule.name().isEmpty() ? getString(R.string.app_name) : rule.name())
                        .setContentText(rule.message().isEmpty() ? getString(R.string.rule_notification_default) : rule.message())
                        .setContentIntent(pending).setAutoCancel(false)
                        .addAction(new Notification.Action.Builder(null, getString(R.string.stop), stopPending).build());
                try {
                    notificationId = rule.id().hashCode();
                    manager.notify(notificationId, builder.build());
                    log(rule, getString(R.string.notification_posted));
                } catch (SecurityException e) {
                    notificationId = null;
                    log(rule, getString(R.string.notification_permission_denied_stop));
                }
            }
        }
        if (runSignal) signal.apply(ruleData, soundAllowed, notificationId, result -> log(rule, result));
    }
}
