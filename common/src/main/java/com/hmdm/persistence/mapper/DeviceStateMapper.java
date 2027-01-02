package com.hmdm.persistence.mapper;

import com.hmdm.persistence.domain.DeviceState;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * MyBatis mapper for the latest agent-reported device snapshot ({@link DeviceState}).
 * One row per device number; {@link #upsert} replaces the prior snapshot, keeping the parts a check-in didn't report.
 */
public interface DeviceStateMapper {

    @Insert({"INSERT INTO device_state " +
            "(deviceNumber, battery, charging, locked, kioskActive, androidRelease, lastBootAt, updatedAt, agentVersion, powerMode, telemetry, telemetryAt, reportedImeis, appliedConfigRevision, appliedConfigAt, quietFrom, quietUntil) " +
            "VALUES (#{deviceNumber}, #{battery}, #{charging}, #{locked}, #{kioskActive}, " +
            "#{androidRelease}, #{lastBootAt}, #{updatedAt}, #{agentVersion}, #{powerMode}, #{telemetry}, " +
            "CASE WHEN CAST(#{telemetry} AS TEXT) IS NULL THEN NULL ELSE CAST(#{updatedAt} AS BIGINT) END, " +
            "#{reportedImeis,jdbcType=ARRAY,typeHandler=org.apache.ibatis.type.ArrayTypeHandler}, #{appliedConfigRevision}, #{appliedConfigAt}, #{quietFrom}, #{quietUntil}) " +
            "ON CONFLICT (deviceNumber) DO UPDATE SET " +
            "battery = EXCLUDED.battery, charging = EXCLUDED.charging, locked = EXCLUDED.locked, " +
            "kioskActive = EXCLUDED.kioskActive, androidRelease = EXCLUDED.androidRelease, " +
            "lastBootAt = EXCLUDED.lastBootAt, updatedAt = EXCLUDED.updatedAt, " +
            "agentVersion = EXCLUDED.agentVersion, powerMode = EXCLUDED.powerMode, " +
            // No telemetry (the agent's snapshot failed, or it was too big to store) says nothing new: keep the last
            // one and when it was reported. A row an older server wrote has telemetry but no telemetryAt; its telemetry
            // came with its last check-in. IMEIs are kept only when the check-in brought neither telemetry nor IMEIs.
            // An oversized snapshot's IMEIs (AgentResource reads them before dropping it) replace them. One that names
            // none looks here like a check-in without a snapshot, so the stored IMEIs stay. Stored telemetry without
            // IMEIs clears them.
            "telemetry = COALESCE(EXCLUDED.telemetry, device_state.telemetry), " +
            "telemetryAt = CASE WHEN EXCLUDED.telemetry IS NOT NULL THEN EXCLUDED.updatedAt " +
            "                   WHEN device_state.telemetry IS NULL THEN NULL " +
            "                   ELSE COALESCE(device_state.telemetryAt, device_state.updatedAt) END, " +
            "reportedImeis = CASE WHEN EXCLUDED.telemetry IS NULL AND EXCLUDED.reportedImeis IS NULL " +
            "                     THEN device_state.reportedImeis ELSE EXCLUDED.reportedImeis END, " +
            // Keep the last known applied revision when a check-in omits it (state without config info).
            "appliedConfigRevision = COALESCE(EXCLUDED.appliedConfigRevision, device_state.appliedConfigRevision), " +
            "appliedConfigAt = CASE WHEN EXCLUDED.appliedConfigRevision IS NULL THEN device_state.appliedConfigAt " +
            "                       WHEN EXCLUDED.appliedConfigRevision IS DISTINCT FROM device_state.appliedConfigRevision THEN EXCLUDED.updatedAt " +
            "                       ELSE COALESCE(device_state.appliedConfigAt, EXCLUDED.updatedAt) END, " +
            // Both quiet bounds are always written together from the validated snapshot (or cleared together to NULL).
            "quietFrom = EXCLUDED.quietFrom, " +
            "quietUntil = EXCLUDED.quietUntil " +
            // Monotonic guard: an out-of-order older report never overwrites a newer snapshot.
            "WHERE device_state.updatedAt IS NULL OR EXCLUDED.updatedAt IS NULL OR EXCLUDED.updatedAt >= device_state.updatedAt"})
    void upsert(DeviceState state);

    @Select({"SELECT deviceNumber, battery, charging, locked, kioskActive, androidRelease, lastBootAt, updatedAt, agentVersion, powerMode, telemetry, telemetryAt, appliedConfigRevision, appliedConfigAt, configAgentVersion, appsRevision, kioskGeneration, kioskReturnGeneration, quietFrom, quietUntil " +
            "FROM device_state WHERE deviceNumber = #{deviceNumber}"})
    DeviceState findByDeviceNumber(@Param("deviceNumber") String deviceNumber);

    /** A snapshot stamped after {@code latest}, by a server clock that ran ahead, counts as from {@code before}. */
    @Update({"UPDATE device_state SET updatedAt = #{before} " +
            "WHERE deviceNumber = #{deviceNumber} AND updatedAt > #{latest}"})
    void rewindUpdatedAt(@Param("deviceNumber") String deviceNumber, @Param("latest") long latest,
                         @Param("before") long before);

    /** Advance the server-owned kiosk order, invalidate earlier local-return evidence, stamp it on the command. */
    @Update({"WITH g AS (INSERT INTO device_state (deviceNumber, updatedAt, kioskGeneration) " +
            "VALUES (#{deviceNumber}, #{now}, 1) " +
            "ON CONFLICT (deviceNumber) DO UPDATE SET kioskGeneration = device_state.kioskGeneration + 1, " +
            "kioskReturnGeneration = NULL RETURNING kioskGeneration) " +
            "UPDATE agentCommand SET deliveredKioskGeneration = g.kioskGeneration FROM g WHERE id = #{commandId}"})
    void advanceKioskGeneration(@Param("deviceNumber") String deviceNumber, @Param("now") long now,
                                @Param("commandId") Integer commandId);

    /** Persist an on-device kiosk return at the current server-owned kiosk generation. */
    @Update({"INSERT INTO device_state (deviceNumber, updatedAt, kioskGeneration, kioskReturnGeneration) " +
            "VALUES (#{deviceNumber}, #{now}, 0, 0) " +
            "ON CONFLICT (deviceNumber) DO UPDATE SET kioskReturnGeneration = device_state.kioskGeneration"})
    void recordKioskReturn(@Param("deviceNumber") String deviceNumber, @Param("now") long now);

    /** Not part of {@link #upsert}: only the config reconciler moves it. */
    @Update({"UPDATE device_state SET configAgentVersion = #{version} WHERE deviceNumber = #{deviceNumber}"})
    void updateConfigAgentVersion(@Param("deviceNumber") String deviceNumber, @Param("version") String version);

    /** Not part of {@link #upsert}: only the app reconciler moves it. */
    @Update({"UPDATE device_state SET appsRevision = #{revision} WHERE deviceNumber = #{deviceNumber}"})
    void updateAppsRevision(@Param("deviceNumber") String deviceNumber, @Param("revision") String revision);

    /**
     * A command came back done: when it is a config.apply, record the agent version it was queued for. Its result can
     * arrive from a newer agent (the agent updated itself in between), which has not applied it and must still get a
     * config.apply of its own. A command queued before that version was stored falls back to the reporting agent
     * (device_state.agentVersion is upserted earlier in the same check-in).
     */
    @Update({"UPDATE device_state ds SET configAgentVersion = COALESCE(c.agentVersion, ds.agentVersion) " +
            "FROM agentCommand c WHERE ds.deviceNumber = #{deviceNumber} AND c.id = #{commandId} " +
            "AND c.deviceNumber = #{deviceNumber} AND c.type = 'config.apply' " +
            "AND COALESCE(c.agentVersion, ds.agentVersion) IS NOT NULL"})
    void recordConfigApplyDone(@Param("deviceNumber") String deviceNumber, @Param("commandId") Integer commandId);

    /** A configured kiosk.enter came back done, delivered at the current kiosk generation: the device returned to its
     *  configured kiosk. After a later kiosk command (a newer generation) or a failed result, it marks nothing. */
    @Update({"UPDATE device_state s SET kioskReturnGeneration = s.kioskGeneration " +
            "FROM agentCommand c WHERE c.id = #{commandId} AND c.deviceNumber = #{deviceNumber} AND c.configured " +
            "AND c.status = 'done' AND s.deviceNumber = c.deviceNumber " +
            "AND s.kioskGeneration = c.deliveredKioskGeneration"})
    void recordConfiguredKioskDone(@Param("deviceNumber") String deviceNumber, @Param("commandId") Integer commandId);
}
