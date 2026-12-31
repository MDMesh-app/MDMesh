package com.hmdm.persistence.domain;

import java.io.Serializable;

/** Latest agent-reported device snapshot (one row per device number). */
public class DeviceState implements Serializable {
    private static final long serialVersionUID = 1L;
    private String deviceNumber;
    private Integer battery;
    private Boolean charging;
    private Boolean locked;
    private Boolean kioskActive;
    private String androidRelease;
    private Long lastBootAt;
    private Long updatedAt;
    private String agentVersion;
    private String powerMode;
    private String telemetry;
    /** When {@link #telemetry} was reported: a check-in without telemetry keeps the last one, so this can be older. */
    private Long telemetryAt;
    /**
     * The IMEIs the device last reported (telemetry's identity.imei), kept apart so the device search needs no JSON.
     * After an oversized snapshot they are its IMEIs, newer than the kept {@link #telemetry}.
     */
    private String[] reportedImeis;
    private String appliedConfigRevision;
    private Long appliedConfigAt;
    /** Server-owned sequence for kiosk-changing commands queued for this device. */
    private Long kioskGeneration;
    /** Generation at which the agent last reported an on-device return to its configured kiosk. */
    private Long kioskReturnGeneration;
    /**
     * Agent versionName a completed config.apply was queued for (or the first one seen). While the device reports a
     * different version, config.apply is re-sent until one comes back done.
     */
    private String configAgentVersion;
    /**
     * The configuration install set (sorted version ids) the device's apps were last reconciled to
     * (AppReconcileDecision), as configurationId:ids. Seeded for enrolled devices by the update that added the column;
     * null for a device enrolled since, until its first check-in has decided its whole set.
     */
    private String appsRevision;
    /** Server-clock epoch ms when the current or next scheduled quiet window starts (null when unscheduled). */
    private Long quietFrom;
    /** Server-clock epoch ms when the current or next scheduled quiet window ends (null when unscheduled). */
    private Long quietUntil;

    public String getDeviceNumber() { return deviceNumber; }
    public void setDeviceNumber(String v) { this.deviceNumber = v; }
    public Integer getBattery() { return battery; }
    public void setBattery(Integer v) { this.battery = v; }
    public Boolean getCharging() { return charging; }
    public void setCharging(Boolean v) { this.charging = v; }
    public Boolean getLocked() { return locked; }
    public void setLocked(Boolean v) { this.locked = v; }
    public Boolean getKioskActive() { return kioskActive; }
    public void setKioskActive(Boolean v) { this.kioskActive = v; }
    public String getAndroidRelease() { return androidRelease; }
    public void setAndroidRelease(String v) { this.androidRelease = v; }
    public Long getLastBootAt() { return lastBootAt; }
    public void setLastBootAt(Long v) { this.lastBootAt = v; }
    public Long getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Long v) { this.updatedAt = v; }
    public String getAgentVersion() { return agentVersion; }
    public void setAgentVersion(String v) { this.agentVersion = v; }
    public String getPowerMode() { return powerMode; }
    public void setPowerMode(String v) { this.powerMode = v; }
    public String getTelemetry() { return telemetry; }
    public Long getTelemetryAt() { return telemetryAt; }
    public void setTelemetryAt(Long v) { this.telemetryAt = v; }
    public void setTelemetry(String v) { this.telemetry = v; }
    public String[] getReportedImeis() { return reportedImeis; }
    public void setReportedImeis(String[] v) { this.reportedImeis = v; }
    public String getAppliedConfigRevision() { return appliedConfigRevision; }
    public void setAppliedConfigRevision(String v) { this.appliedConfigRevision = v; }
    public Long getAppliedConfigAt() { return appliedConfigAt; }
    public void setAppliedConfigAt(Long v) { this.appliedConfigAt = v; }
    public Long getKioskGeneration() { return kioskGeneration; }
    public void setKioskGeneration(Long v) { this.kioskGeneration = v; }
    public Long getKioskReturnGeneration() { return kioskReturnGeneration; }
    public void setKioskReturnGeneration(Long v) { this.kioskReturnGeneration = v; }
    public String getConfigAgentVersion() { return configAgentVersion; }
    public void setConfigAgentVersion(String v) { this.configAgentVersion = v; }
    public String getAppsRevision() { return appsRevision; }
    public void setAppsRevision(String v) { this.appsRevision = v; }
    public Long getQuietFrom() { return quietFrom; }
    public void setQuietFrom(Long v) { this.quietFrom = v; }
    public Long getQuietUntil() { return quietUntil; }
    public void setQuietUntil(Long v) { this.quietUntil = v; }
}
