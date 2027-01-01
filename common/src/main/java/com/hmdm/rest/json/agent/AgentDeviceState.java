package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.JsonNode;

/** Wire DTO for the compact device-state snapshot the agent piggybacks on each check-in. */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgentDeviceState {
    private Integer battery;
    private Boolean charging;
    private Boolean locked;
    private Boolean kioskActive;
    private String androidRelease;
    private Long lastBootAt;
    private String agentVersion;
    private String powerMode;
    private String appliedConfigRevision;
    /** 1.15: seconds until the next scheduled quiet period starts (0 while closed); null when absent/null/malformed. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Long quietInSec;
    /** 1.15: seconds until the next effective scheduled opening (> quietInSec, <= 691200); null when absent/null/malformed. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Long quietForSec;
    private boolean quietInSecPresent;
    private boolean quietInSecMalformed;
    private boolean quietForSecPresent;
    private boolean quietForSecMalformed;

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
    public String getAgentVersion() { return agentVersion; }
    public void setAgentVersion(String v) { this.agentVersion = v; }
    public String getPowerMode() { return powerMode; }
    public void setPowerMode(String v) { this.powerMode = v; }
    public String getAppliedConfigRevision() { return appliedConfigRevision; }
    public void setAppliedConfigRevision(String v) { this.appliedConfigRevision = v; }

    @JsonGetter("quietInSec")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public Long getQuietInSec() { return quietInSec; }

    @JsonIgnore
    public void setQuietInSec(Long v) {
        this.quietInSec = v;
        this.quietInSecPresent = v != null;
        this.quietInSecMalformed = false;
    }

    /** Non-throwing, non-coercing wire decoder: only strict integral JSON numbers fitting in {@code long} populate {@link #quietInSec}. */
    @JsonSetter("quietInSec")
    void setQuietInSecRaw(JsonNode node) {
        this.quietInSecPresent = true;
        if (node == null || node.isNull()) {
            this.quietInSec = null;
            this.quietInSecMalformed = false;
        } else if (node.isIntegralNumber() && node.canConvertToLong()) {
            this.quietInSec = node.longValue();
            this.quietInSecMalformed = false;
        } else {
            this.quietInSec = null;
            this.quietInSecMalformed = true;
        }
    }

    @JsonIgnore
    public boolean isQuietInSecPresent() { return quietInSecPresent; }

    @JsonIgnore
    public boolean isQuietInSecMalformed() { return quietInSecMalformed; }

    @JsonGetter("quietForSec")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public Long getQuietForSec() { return quietForSec; }

    @JsonIgnore
    public void setQuietForSec(Long v) {
        this.quietForSec = v;
        this.quietForSecPresent = v != null;
        this.quietForSecMalformed = false;
    }

    /** Non-throwing, non-coercing wire decoder: only strict integral JSON numbers fitting in {@code long} populate {@link #quietForSec}. */
    @JsonSetter("quietForSec")
    void setQuietForSecRaw(JsonNode node) {
        this.quietForSecPresent = true;
        if (node == null || node.isNull()) {
            this.quietForSec = null;
            this.quietForSecMalformed = false;
        } else if (node.isIntegralNumber() && node.canConvertToLong()) {
            this.quietForSec = node.longValue();
            this.quietForSecMalformed = false;
        } else {
            this.quietForSec = null;
            this.quietForSecMalformed = true;
        }
    }

    @JsonIgnore
    public boolean isQuietForSecPresent() { return quietForSecPresent; }

    @JsonIgnore
    public boolean isQuietForSecMalformed() { return quietForSecMalformed; }
}
