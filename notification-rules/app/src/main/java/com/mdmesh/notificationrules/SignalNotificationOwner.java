package com.mdmesh.notificationrules;

/** Tracks the notification associated with the currently playing rule signal. */
final class SignalNotificationOwner {
    private Integer notificationId;
    private String ruleId;

    void set(Integer id) { set(id, null); }
    void set(Integer id, String ruleId) { notificationId = id; this.ruleId = ruleId; }
    void clear() { notificationId = null; ruleId = null; }
    boolean matches(String tag, int id) {
        return tag == null && notificationId != null && notificationId == id;
    }
    boolean matchesRule(String id) { return id != null && id.equals(ruleId); }
}
