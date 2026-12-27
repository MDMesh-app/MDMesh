package com.hmdm.persistence.domain;

import lombok.Getter;
import lombok.Setter;

/**
 * One row per device of a customer, joined with its last-reported applied config revision — used
 * to reconcile desired state against what each device last acknowledged.
 */
@Getter
@Setter
public class DeviceSyncRow {
    private String deviceNumber;
    private Integer configurationId;
    private String capabilitiesJson;
    private String appliedConfigRevision;
    /** Status of the latest config.apply command for this device (null if none). */
    private String lastApplyStatus;
    /** Result detail of the latest config.apply command (null if none). */
    private String lastApplyDetail;
    /** Payload JSON of the latest config.apply command, carrying its target revision (null if none). */
    private String lastApplyPayload;
    /** devices.wipedAt is set: the device erased itself and can't report a new revision. */
    private boolean wiped;
}
