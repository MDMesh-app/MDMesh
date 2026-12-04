package com.hmdm.persistence.mapper;

import com.hmdm.persistence.domain.DeviceState;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * MyBatis mapper for the latest agent-reported device snapshot ({@link DeviceState}).
 * One row per device number; {@link #upsert} replaces the prior snapshot.
 */
public interface DeviceStateMapper {

    @Insert({"INSERT INTO device_state " +
            "(deviceNumber, battery, charging, locked, kioskActive, androidRelease, lastBootAt, updatedAt, agentVersion, powerMode, telemetry, reportedImeis, appliedConfigRevision, appliedConfigAt) " +
            "VALUES (#{deviceNumber}, #{battery}, #{charging}, #{locked}, #{kioskActive}, " +
            "#{androidRelease}, #{lastBootAt}, #{updatedAt}, #{agentVersion}, #{powerMode}, #{telemetry}, " +
            "#{reportedImeis,jdbcType=ARRAY,typeHandler=org.apache.ibatis.type.ArrayTypeHandler}, #{appliedConfigRevision}, #{appliedConfigAt}) " +
            "ON CONFLICT (deviceNumber) DO UPDATE SET " +
            "battery = EXCLUDED.battery, charging = EXCLUDED.charging, locked = EXCLUDED.locked, " +
            "kioskActive = EXCLUDED.kioskActive, androidRelease = EXCLUDED.androidRelease, " +
            "lastBootAt = EXCLUDED.lastBootAt, updatedAt = EXCLUDED.updatedAt, " +
            "agentVersion = EXCLUDED.agentVersion, powerMode = EXCLUDED.powerMode, telemetry = EXCLUDED.telemetry, " +
            "reportedImeis = EXCLUDED.reportedImeis, " +
            // Keep the last known applied revision when a check-in omits it (state without config info).
            "appliedConfigRevision = COALESCE(EXCLUDED.appliedConfigRevision, device_state.appliedConfigRevision), " +
            "appliedConfigAt = CASE WHEN EXCLUDED.appliedConfigRevision IS NULL THEN device_state.appliedConfigAt " +
            "                       WHEN EXCLUDED.appliedConfigRevision IS DISTINCT FROM device_state.appliedConfigRevision THEN EXCLUDED.updatedAt " +
            "                       ELSE COALESCE(device_state.appliedConfigAt, EXCLUDED.updatedAt) END"})
    void upsert(DeviceState state);

    @Select({"SELECT deviceNumber, battery, charging, locked, kioskActive, androidRelease, lastBootAt, updatedAt, agentVersion, powerMode, telemetry, appliedConfigRevision, appliedConfigAt, configAgentVersion, appsRevision, kioskGeneration, kioskReturnGeneration " +
            "FROM device_state WHERE deviceNumber = #{deviceNumber}"})
    DeviceState findByDeviceNumber(@Param("deviceNumber") String deviceNumber);

    /**
     * Advance the server-owned kiosk order and invalidate any earlier local-return evidence, and stamp the new generation
     * on the command whose delivery advanced it ({@code agentCommand.deliveredKioskGeneration}), in one statement.
     */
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

    /**
     * A command came back done: when it is a configured kiosk.enter delivered at the device's current kiosk generation,
     * record that the device returned to its configured kiosk. A later kiosk command advanced the generation, so its
     * done marks nothing. Gated on the stored status, so a resent done marks it once more and no failed one does.
     */
    @Update({"UPDATE device_state s SET kioskReturnGeneration = s.kioskGeneration " +
            "FROM agentCommand c WHERE c.id = #{commandId} AND c.deviceNumber = #{deviceNumber} AND c.configured " +
            "AND c.status = 'done' AND s.deviceNumber = c.deviceNumber " +
            "AND s.kioskGeneration = c.deliveredKioskGeneration"})
    void recordConfiguredKioskDone(@Param("deviceNumber") String deviceNumber, @Param("commandId") Integer commandId);
}
