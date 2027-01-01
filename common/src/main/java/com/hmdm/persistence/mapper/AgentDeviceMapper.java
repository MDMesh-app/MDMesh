/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence.mapper;

import com.hmdm.persistence.domain.DeviceLocation;
import com.hmdm.persistence.domain.DeviceSyncRow;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * <p>Minimal mapper for the agent v1 capability column on the {@code devices} table. Kept separate
 * from {@link DeviceMapper} so the agent feature touches the shared device mapper as little as
 * possible.</p>
 */
public interface AgentDeviceMapper {

    @Update({"UPDATE devices SET agentCapabilities = #{capabilitiesJson} WHERE number = #{deviceNumber}"})
    void updateDeviceCapabilities(@Param("deviceNumber") String deviceNumber,
                                  @Param("capabilitiesJson") String capabilitiesJson);

    @Select({"SELECT agentCapabilities FROM devices WHERE number = #{deviceNumber}"})
    String getDeviceCapabilities(@Param("deviceNumber") String deviceNumber);

    @Select({"SELECT capabilitiesUpdatedAt FROM devices WHERE number = #{deviceNumber}"})
    Long getCapabilitiesUpdatedAt(@Param("deviceNumber") String deviceNumber);

    @Select({"SELECT scheduleRevokedAt FROM devices WHERE number = #{deviceNumber}"})
    Long getScheduleRevokedAt(@Param("deviceNumber") String deviceNumber);

    /** Updates capabilities, monotonic capability timestamp, and schedule revocation marker under {@code devices FOR NO KEY UPDATE}. */
    @Update({"UPDATE devices SET agentCapabilities = #{capabilitiesJson}, capabilitiesUpdatedAt = #{updatedAt}, " +
            "scheduleRevokedAt = #{scheduleRevokedAt} WHERE number = #{deviceNumber}"})
    void updateDeviceCapabilitiesAndSchedule(@Param("deviceNumber") String deviceNumber,
                                             @Param("capabilitiesJson") String capabilitiesJson,
                                             @Param("updatedAt") long updatedAt,
                                             @Param("scheduleRevokedAt") Long scheduleRevokedAt);

    /** As {@link DeviceStateMapper#rewindUpdatedAt}, for the capabilities' and the revocation's timestamps. */
    @Update({"UPDATE devices SET " +
            "capabilitiesUpdatedAt = CASE WHEN capabilitiesUpdatedAt > #{latest} THEN #{before} " +
            "                             ELSE capabilitiesUpdatedAt END, " +
            "scheduleRevokedAt = CASE WHEN scheduleRevokedAt > #{latest} THEN #{before} ELSE scheduleRevokedAt END " +
            "WHERE number = #{deviceNumber}"})
    void rewindReportTimes(@Param("deviceNumber") String deviceNumber, @Param("latest") long latest,
                           @Param("before") long before);

    /** As {@link DeviceStateMapper#rewindUpdatedAt}, for fixes that got the server's time ({@link #insertLocation}). */
    @Update({"UPDATE device_location SET capturedAt = #{before} " +
            "WHERE deviceNumber = #{deviceNumber} AND capturedAt > #{latest}"})
    void rewindLocations(@Param("deviceNumber") String deviceNumber, @Param("latest") long latest,
                         @Param("before") long before);

    /** Clears schedule revocation once a fresh valid schedule window is confirmed by a capable agent. */
    @Update({"UPDATE devices SET scheduleRevokedAt = NULL WHERE number = #{deviceNumber} AND scheduleRevokedAt IS NOT NULL"})
    void clearScheduleRevokedAt(@Param("deviceNumber") String deviceNumber);

    /** Locks the device's row as a foreign key check does (FOR KEY SHARE). @return 1, or null when there is none */
    @Select({"SELECT 1 FROM devices WHERE number = #{deviceNumber} FOR KEY SHARE"})
    Integer lockDeviceKeyShare(@Param("deviceNumber") String deviceNumber);

    /** Locks the device's row in SHARE mode so enqueues and delivery claims serialize against check-in state
     *  activation and device reassignment (which take FOR NO KEY UPDATE on {@code devices}). @return 1, or null */
    @Select({"SELECT 1 FROM devices WHERE number = #{deviceNumber} FOR SHARE"})
    Integer lockDeviceShare(@Param("deviceNumber") String deviceNumber);

    /** Locks the device's row in FOR NO KEY UPDATE mode so check-in capability/state updates and schedule activation
     *  serialize against concurrent command enqueues (FOR SHARE). @return 1, or null when the device is gone */
    @Select({"SELECT 1 FROM devices WHERE number = #{deviceNumber} FOR NO KEY UPDATE"})
    Integer lockDeviceNoKeyUpdate(@Param("deviceNumber") String deviceNumber);

    /** Locks the device's row in SHARE mode and loads its current assignment fields for delivery-time revalidation. */
    @Select({"SELECT id, number, configurationId, customerId, wipedAt, hardwareid AS hardwareId " +
            "FROM devices WHERE number = #{deviceNumber} FOR SHARE"})
    com.hmdm.persistence.domain.Device lockDeviceShareAndLoad(@Param("deviceNumber") String deviceNumber);

    @Select({"SELECT agentSecretHash FROM devices WHERE number = #{deviceNumber}"})
    String getDeviceSecretHash(@Param("deviceNumber") String deviceNumber);

    /**
     * Completes an agent enrollment, inside its transaction ({@link com.hmdm.persistence.AgentEnrollmentDAO}): the
     * secret hash that lets the device authenticate, its capabilities, its hardware id (an absent one keeps what is
     * there), last-seen and the enrollment time (kept when already set), and the attempt that may resume it.
     *
     * @return rows updated: 1, or 0 when the device row is gone
     */
    @Update({"UPDATE devices SET agentSecretHash = #{secretHash}, agentCapabilities = #{capabilitiesJson}, " +
            "hardwareid = COALESCE(#{hardwareId}, hardwareid), lastUpdate = #{ts}, " +
            "enrollTime = COALESCE(enrollTime, #{ts}), agentEnrollAttemptHash = #{attemptHash} " +
            "WHERE number = #{deviceNumber}"})
    int completeEnrollment(@Param("deviceNumber") String deviceNumber,
                           @Param("secretHash") String secretHash,
                           @Param("capabilitiesJson") String capabilitiesJson,
                           @Param("hardwareId") String hardwareId,
                           @Param("attemptHash") String attemptHash,
                           @Param("ts") long ts);

    /**
     * The device an enroll attempt created, while that enrollment can still be retried: completed (it has a secret),
     * not checked in since ({@link #markCheckedIn} clears the hash) and enrolled at or after {@code since}.
     */
    @Select({"SELECT number FROM devices WHERE agentEnrollAttemptHash = #{attemptHash} AND enrollTime >= #{since} " +
            "AND agentSecretHash IS NOT NULL LIMIT 1"})
    String findEnrollRetry(@Param("attemptHash") String attemptHash, @Param("since") long since);

    /**
     * The secret of a resumed enrollment, stored when it differs from the stored one (the enrollment key changed in the
     * window); only while the attempt still owns the device (no check-in yet). Last-seen is left at the enrollment time:
     * the device has not checked in.
     */
    @Update({"UPDATE devices SET agentSecretHash = #{secretHash} " +
            "WHERE number = #{deviceNumber} AND agentEnrollAttemptHash = #{attemptHash} AND agentSecretHash IS NOT NULL"})
    int reissueSecret(@Param("deviceNumber") String deviceNumber,
                      @Param("attemptHash") String attemptHash,
                      @Param("secretHash") String secretHash);

    /** The customer's device limit as the console applies it: 0 (none) for a master customer; null when not found. */
    @Select({"SELECT CASE WHEN master THEN 0 ELSE deviceLimit END FROM customers WHERE id = #{customerId}"})
    Integer customerDeviceLimit(@Param("customerId") int customerId);

    /**
     * Serialises the device-limit check of one customer until the transaction ends ({@link
     * com.hmdm.persistence.CustomerDeviceLimit#LOCK_SQL}, which console and on-demand device creation take too).
     */
    @Select({com.hmdm.persistence.CustomerDeviceLimit.LOCK_SQL})
    Integer lockCustomerEnrollments(@Param("customerId") int customerId);

    /** The customer's devices, as on-demand creation counts them (UnsecureDAO.createNewDeviceOnDemand). */
    @Select({"SELECT COUNT(*) FROM devices WHERE customerId = #{customerId}"})
    long countCustomerDevices(@Param("customerId") int customerId);

    /** Whether the install has customers beyond the first: device limits apply only then, as for on-demand creation. */
    @Select({"SELECT EXISTS (SELECT 1 FROM customers WHERE id > 1)"})
    boolean hasSeveralCustomers();

    /**
     * The customer's devices enrolled at or after {@code since} that the user may see, newest first, at most
     * {@code limit} (the Enroll page). Access is filtered here, before the LIMIT, with the console's rule
     * ({@link DeviceMapper#USER_DEVICE_ACCESS}; a super admin sees all). Uses the (customerId, enrollTime) index.
     */
    @Select({"SELECT devices.id, devices.number, devices.description, devices.customerId, devices.enrollTime, " +
            "devices.lastUpdate FROM devices INNER JOIN users ON users.id = #{userId} " +
            "WHERE devices.customerId = #{customerId} AND devices.enrollTime >= #{since} " +
            "AND (#{superAdmin} OR " + DeviceMapper.USER_DEVICE_ACCESS + ") " +
            "ORDER BY devices.enrollTime DESC LIMIT #{limit}"})
    List<com.hmdm.persistence.domain.Device> listEnrolledSince(@Param("customerId") int customerId,
                                                              @Param("userId") int userId,
                                                              @Param("superAdmin") boolean superAdmin,
                                                              @Param("since") long since,
                                                              @Param("limit") int limit);

    /**
     * An authenticated check-in: last-seen, and the device has its credentials, so its enrollment can no longer be
     * retried.
     */
    @Update({"UPDATE devices SET lastUpdate = #{ts}, agentEnrollAttemptHash = NULL WHERE number = #{deviceNumber}"})
    void markCheckedIn(@Param("deviceNumber") String deviceNumber, @Param("ts") long ts);

    /**
     * The console's "Wiped": when the latest device.wipe was delivered. {@code ts} is also that command's deliveredAt,
     * which is how {@link #clearWipedForCommand} tells the wipe that set the mark from an earlier one.
     */
    @Update({"UPDATE devices SET wipedAt = #{ts} WHERE number = #{deviceNumber}"})
    void markWiped(@Param("deviceNumber") String deviceNumber, @Param("ts") long ts);

    /**
     * Clears "Wiped" when the result just reported for {@code commandId} is for the device.wipe that set the mark: one
     * of this device's, delivered no earlier than the mark. A late or repeated failure of an earlier wipe leaves a
     * later wipe's mark alone.
     */
    @Update({"UPDATE devices SET wipedAt = NULL WHERE number = #{deviceNumber} AND wipedAt IS NOT NULL " +
            "AND EXISTS (SELECT 1 FROM agentCommand c WHERE c.id = #{commandId} AND c.deviceNumber = #{deviceNumber} " +
            "AND c.type = 'device.wipe' AND c.deliveredAt >= devices.wipedAt)"})
    int clearWipedForCommand(@Param("deviceNumber") String deviceNumber, @Param("commandId") Integer commandId);

    /** Clears "Wiped" set before {@code cutoff}. */
    @Update({"UPDATE devices SET wipedAt = NULL WHERE number = #{deviceNumber} AND wipedAt < #{cutoff}"})
    int clearWipedBefore(@Param("deviceNumber") String deviceNumber, @Param("cutoff") long cutoff);

    @Update({"UPDATE devices SET hardwareid = #{hardwareId} WHERE number = #{deviceNumber}"})
    void updateHardwareId(@Param("deviceNumber") String deviceNumber,
                          @Param("hardwareId") String hardwareId);

    /**
     * Store the Android version into infojson (the device list reads
     * {@code devices.infojson ->> 'androidVersion'}; our agent reports it via telemetry/state).
     */
    @Update({"UPDATE devices SET infojson = jsonb_set(COALESCE(infojson, '{}'::jsonb), " +
            "'{androidVersion}', to_jsonb(#{androidVersion}::text), true) WHERE number = #{deviceNumber}"})
    void updateAndroidVersion(@Param("deviceNumber") String deviceNumber,
                              @Param("androidVersion") String androidVersion);

    // --- Location breadcrumb trail (device_location) ---

    /**
     * Append a fix ONLY when it's newer than everything stored — dedupe and insert in one
     * statement, so two concurrent check-ins carrying the same fix can't both slip past a
     * separate read-then-insert check. When the device's {@code capturedAt} was invalid and
     * clamped to server receive time ({@code capturedAtClamped}), also skip if the latest stored
     * fix already has the exact same coordinates, accuracy and provider so repeated cached fixes
     * from a skewed clock cannot flood the breadcrumb trail.
     */
    @Insert({"INSERT INTO device_location (deviceNumber, lat, lon, accuracy, provider, capturedAt, recordedAt) " +
            "SELECT #{deviceNumber}, #{lat}, #{lon}, #{accuracy}, #{provider}, #{capturedAt}, #{recordedAt} " +
            "WHERE NOT EXISTS (SELECT 1 FROM device_location " +
            "WHERE deviceNumber = #{deviceNumber} AND capturedAt >= #{capturedAt}) " +
            "AND (NOT #{capturedAtClamped} OR NOT EXISTS (" +
            "SELECT 1 FROM (SELECT lat, lon, accuracy, provider FROM device_location " +
            "WHERE deviceNumber = #{deviceNumber} ORDER BY capturedAt DESC, id DESC LIMIT 1) latest " +
            "WHERE latest.lat = #{lat} AND latest.lon = #{lon} " +
            "AND latest.accuracy IS NOT DISTINCT FROM CAST(#{accuracy} AS REAL) " +
            "AND latest.provider IS NOT DISTINCT FROM CAST(#{provider} AS VARCHAR)))"})
    void insertLocation(DeviceLocation location);

    @Select({"SELECT * FROM device_location WHERE deviceNumber = #{deviceNumber} AND capturedAt >= #{since} " +
            "ORDER BY capturedAt DESC LIMIT #{limit}"})
    List<DeviceLocation> listLocations(@Param("deviceNumber") String deviceNumber,
                                       @Param("since") long since, @Param("limit") int limit);

    @Select({"SELECT number FROM devices WHERE configurationId = #{configurationId}"})
    List<String> listDeviceNumbersByConfigurationId(@Param("configurationId") int configurationId);

    /**
     * One row per device of the customer with its configuration + last applied revision (LEFT JOIN: never-reported
     * devices included), and its latest config.apply command status/detail/payload via one LATERAL index lookup per
     * device on the agentCommand (deviceNumber, type, id) index. A wiped device stays in, marked: it can never report
     * a new revision, but it still blocks deleting its configuration (ConfigurationMapper.getUsage), so the summary
     * counts it apart.
     */
    @Select({"SELECT d.number AS deviceNumber, d.configurationId AS configurationId, d.agentCapabilities AS capabilitiesJson, " +
            "s.appliedConfigRevision AS appliedConfigRevision, d.wipedAt IS NOT NULL AS wiped, " +
            "lc.status AS lastApplyStatus, lc.detail AS lastApplyDetail, lc.payload AS lastApplyPayload " +
            "FROM devices d " +
            "LEFT JOIN device_state s ON s.deviceNumber = d.number " +
            "LEFT JOIN LATERAL (" +
            "  SELECT c.status, c.detail, c.payload FROM agentCommand c " +
            "  WHERE c.deviceNumber = d.number AND c.type = 'config.apply' ORDER BY c.id DESC LIMIT 1" +
            ") lc ON true " +
            "WHERE d.customerId = #{customerId} AND d.configurationId IS NOT NULL"})
    List<DeviceSyncRow> listDevicesForSync(@Param("customerId") int customerId);
}
