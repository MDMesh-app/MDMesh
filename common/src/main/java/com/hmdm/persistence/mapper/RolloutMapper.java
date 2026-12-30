/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence.mapper;

import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.AgentRollout;
import com.hmdm.persistence.domain.RolloutDeviceRow;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.SelectKey;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** MyBatis mapper for staged agent-APK rollouts. Auto-registered via the mapper package scan. */
public interface RolloutMapper {

    @Insert({"INSERT INTO agentRollout (customerId, targetVersion, packageName, apkUrl, apkSha256, apkVersionCode, stage, createdAt, updatedAt) " +
            "VALUES (#{customerId}, #{targetVersion}, #{packageName}, #{apkUrl}, #{apkSha256}, #{apkVersionCode}, #{stage}, #{createdAt}, #{updatedAt})"})
    @SelectKey(statement = "SELECT currval('agentrollout_id_seq')", keyColumn = "id", keyProperty = "id",
            before = false, resultType = int.class)
    void insertRollout(AgentRollout rollout);

    /** Skips a number no device of the rollout's customer has any more (deleted or recreated under another customer
     *  since the canary set was read). */
    @Insert({"INSERT INTO agentRolloutCanary (rolloutId, deviceNumber) SELECT #{rolloutId}, #{deviceNumber} " +
            "WHERE EXISTS (SELECT 1 FROM devices d JOIN agentRollout r ON r.id = #{rolloutId} " +
            "WHERE d.number = #{deviceNumber} AND d.customerId = r.customerId) ON CONFLICT DO NOTHING"})
    void insertCanary(@Param("rolloutId") int rolloutId, @Param("deviceNumber") String deviceNumber);

    @Select({"SELECT * FROM agentRollout WHERE customerId = #{customerId} AND stage IN ('canary','fleet') ORDER BY id DESC LIMIT 1"})
    AgentRollout findActiveByCustomer(@Param("customerId") int customerId);

    @Select({"SELECT * FROM agentRollout WHERE id = #{id}"})
    AgentRollout findById(@Param("id") int id);

    /** Moves the rollout to {@code to} only while it is still in {@code from}, so a concurrent promote, cancel or
     *  completion that got there first is never overwritten. @return rows changed, 0 or 1. */
    @Update({"UPDATE agentRollout SET stage = #{to}, updatedAt = #{updatedAt} WHERE id = #{id} AND stage = #{from}"})
    int moveStage(@Param("id") int id, @Param("from") String from, @Param("to") String to,
                  @Param("updatedAt") long updatedAt);

    /** Cancels the rollout while it is still running; a done or cancelled one keeps its stage. @return rows changed. */
    @Update({"UPDATE agentRollout SET stage = 'cancelled', updatedAt = #{updatedAt} " +
            "WHERE id = #{id} AND stage IN ('canary','fleet')"})
    int cancelActive(@Param("id") int id, @Param("updatedAt") long updatedAt);

    /** Locks the rollout's customer row in KEY SHARE mode (without locking {@code agentRollout}) so terminal rollout
     *  transitions that bulk-retire {@code agentCommand} rows serialize with {@code DELETE FROM customers} on the root
     *  {@code customers} row instead of locking {@code agentCommand} rows in opposite orders.
     *  @return the customer id while present, or null if the rollout or customer is already gone. */
    @Select({"SELECT c.id FROM customers c JOIN agentRollout r ON r.customerId = c.id " +
            "WHERE r.id = #{id} FOR KEY SHARE OF c"})
    Integer lockRolloutCustomerKeyShare(@Param("id") int id);

    /** Locks the rollout row in SHARE mode and returns its customerId, or null if absent. */
    @Select({"SELECT customerId FROM agentRollout WHERE id = #{id} FOR SHARE"})
    Integer lockRolloutCustomerShare(@Param("id") int id);

    /** Locks an active rollout row in SHARE mode so concurrent rollout command inserts serialize with
     *  {@link #cancelActive} and terminal {@link #moveStage} without blocking each other.
     *  @return the rollout's customerId while active, or null otherwise. */
    @Select({"SELECT customerId FROM agentRollout WHERE id = #{id} AND stage IN ('canary','fleet') FOR SHARE"})
    Integer lockActiveRolloutCustomerShare(@Param("id") int id);

    /** Locks the device row as a foreign key check does (FOR KEY SHARE) and returns its customerId, or null if absent. */
    @Select({"SELECT customerId FROM devices WHERE number = #{deviceNumber} FOR KEY SHARE"})
    Integer lockDeviceCustomerKeyShare(@Param("deviceNumber") String deviceNumber);

    /** Locks the device row in SHARE mode so rollout and configuration-app enqueues serialize against concurrent
     *  schedule activation ({@code devices FOR NO KEY UPDATE}), and returns its customerId, or null if absent. */
    @Select({"SELECT customerId FROM devices WHERE number = #{deviceNumber} FOR SHARE"})
    Integer lockDeviceCustomerShare(@Param("deviceNumber") String deviceNumber);

    /** Locks all listed devices still belonging to {@code customerId} in one deterministic {@code ORDER BY number}
     *  statement (FOR KEY SHARE) so batch rollout completion acquires every {@code devices} lock upfront before
     *  updating any {@code agentCommand} row. */
    @Select({"SELECT number FROM devices WHERE customerId = #{customerId} " +
            "AND number = ANY(#{deviceNumbers,typeHandler=org.apache.ibatis.type.ArrayTypeHandler}) " +
            "ORDER BY number FOR KEY SHARE"})
    List<String> lockCustomerDevicesKeyShare(@Param("customerId") int customerId,
                                             @Param("deviceNumbers") String[] deviceNumbers);

    /** Retires only this rollout's still-pending commands so a cancelled or finished rollout stops offering its APK
     *  and frees the one-open-install slot for a replacement rollout. Locks candidate rows in deterministic {@code id}
     *  order. Delivered/done/failed rows, pre-migration untagged rows ({@code rolloutId IS NULL}) and unrelated installs
     *  stay untouched. @return rows retired. */
    @Update({"WITH target AS (SELECT id FROM agentCommand WHERE rolloutId = #{rolloutId} AND status = 'pending' " +
            "ORDER BY id FOR NO KEY UPDATE) " +
            "UPDATE agentCommand SET status = 'expired', completedAt = #{now}, detail = #{detail} " +
            "FROM target WHERE agentCommand.id = target.id AND agentCommand.status = 'pending'"})
    int retirePendingByRollout(@Param("rolloutId") int rolloutId, @Param("now") long now,
                               @Param("detail") String detail);

    @Select({"SELECT deviceNumber FROM agentRolloutCanary WHERE rolloutId = #{rolloutId}"})
    List<String> listCanaryNumbers(@Param("rolloutId") int rolloutId);

    /** The customer's devices a rollout counts. Not wiped ones: they never check in again, so they'd never finish. */
    @Select({"SELECT d.number AS deviceNumber, s.agentVersion AS agentVersion, d.agentCapabilities AS capabilitiesJson " +
            "FROM devices d LEFT JOIN device_state s ON s.deviceNumber = d.number WHERE d.customerId = #{customerId} " +
            "AND d.wipedAt IS NULL"})
    List<RolloutDeviceRow> listCustomerDevices(@Param("customerId") int customerId);

    @Select({"SELECT c.* FROM agentCommand c JOIN devices d ON d.number = c.deviceNumber " +
            "WHERE d.customerId = #{customerId} AND c.type = 'app.install' AND c.status IN ('pending','delivered')"})
    List<AgentCommand> listInFlightInstalls(@Param("customerId") int customerId);

    @Select({"SELECT d.number AS deviceNumber, s.agentVersion AS agentVersion, d.agentCapabilities AS capabilitiesJson, " +
            "s.quietFrom AS quietFrom, s.quietUntil AS quietUntil, s.updatedAt AS stateUpdatedAt, " +
            "d.scheduleRevokedAt AS scheduleRevokedAt " +
            "FROM devices d LEFT JOIN device_state s ON s.deviceNumber = d.number WHERE d.number = #{deviceNumber}"})
    RolloutDeviceRow findDeviceRow(@Param("deviceNumber") String deviceNumber);

    @Select({"SELECT COUNT(*) > 0 FROM agentRolloutCanary WHERE rolloutId = #{rolloutId} AND deviceNumber = #{deviceNumber}"})
    boolean isCanary(@Param("rolloutId") int rolloutId, @Param("deviceNumber") String deviceNumber);

    /** Queues {@code cmd} unless the same command, or an app.install of the same app, is already pending or delivered
     *  to the device. When {@code cmd.rolloutId} is set, also requires that rollout to still be active
     *  ({@code canary}/{@code fleet}) and to belong to the same customer as {@code cmd.deviceNumber}, so neither a
     *  cancelled/finished rollout nor a device number deleted and reused under another tenant can receive a rollout
     *  command. Two at the same instant both pass NOT EXISTS (READ COMMITTED): the one-open-install index
     *  (agentCommand_one_open_app_install) then makes the second wait for the first and insert nothing.
     *  @return rows inserted, 0 or 1. */
    @Insert({"INSERT INTO agentCommand (deviceNumber, type, payload, requiresCapability, status, createdAt, " +
            "origin, createdBy, createdByLogin, createdAs, rolloutId, pendingExpiresAt, configManaged) " +
            "SELECT #{deviceNumber}, #{type}, #{payload}, #{requiresCapability}, #{status}, #{createdAt}, " +
            "#{origin}, #{createdBy}, #{createdByLogin}, #{createdAs}, #{rolloutId,jdbcType=INTEGER}, " +
            "#{pendingExpiresAt}, FALSE " +
            "WHERE (#{rolloutId,jdbcType=INTEGER} IS NULL OR EXISTS (" +
            "SELECT 1 FROM agentRollout r JOIN devices d ON d.number = #{deviceNumber} " +
            "WHERE r.id = #{rolloutId,jdbcType=INTEGER} AND r.stage IN ('canary','fleet') " +
            "AND d.customerId = r.customerId)) " +
            "AND NOT EXISTS (SELECT 1 FROM agentCommand WHERE deviceNumber = #{deviceNumber} AND type = #{type} " +
            "AND payload = #{payload} AND status IN ('pending','delivered')) " +
            "ON CONFLICT (deviceNumber, mdmesh_install_package(payload)) " +
            "WHERE type = 'app.install' AND status IN ('pending','delivered') DO NOTHING"})
    int insertIfNotInFlight(AgentCommand cmd);

    /**
     * Queues a configuration-reconciler {@code app.install} command with hardcoded {@code configManaged = TRUE} and
     * {@code rolloutId = NULL}, deduplicated by the one-open-install index. Exclusively used by {@code AppReconciler}.
     */
    @Insert({"INSERT INTO agentCommand (deviceNumber, type, payload, requiresCapability, status, createdAt, " +
            "origin, createdBy, createdByLogin, createdAs, rolloutId, pendingExpiresAt, configManaged) " +
            "SELECT #{deviceNumber}, 'app.install', #{payload}, #{requiresCapability}, #{status}, #{createdAt}, " +
            "#{origin}, #{createdBy}, #{createdByLogin}, #{createdAs}, NULL, #{pendingExpiresAt}, TRUE " +
            "WHERE #{type} = 'app.install' " +
            "AND NOT EXISTS (SELECT 1 FROM agentCommand WHERE deviceNumber = #{deviceNumber} AND type = 'app.install' " +
            "AND payload = #{payload} AND status IN ('pending','delivered')) " +
            "ON CONFLICT (deviceNumber, mdmesh_install_package(payload)) " +
            "WHERE type = 'app.install' AND status IN ('pending','delivered') DO NOTHING"})
    int insertConfigManagedInstallIfNotInFlight(AgentCommand cmd);

    @Select({"SELECT * FROM agentCommand WHERE deviceNumber = #{deviceNumber} AND type = 'app.install' " +
            "AND createdAt >= #{since} ORDER BY id DESC"})
    List<AgentCommand> listInstallsSince(@Param("deviceNumber") String deviceNumber, @Param("since") long since);

    /** Ends the device's pending or delivered app.install belonging to {@code rolloutId} with exactly {@code payload},
     *  created at or after {@code since}, as 'done' with {@code detail}. Also ends the newest such command when it
     *  expired after reaching the device without a reason (the 6 h expiry: the server's guess, as with
     *  {@link AgentCommandMapper#markResultWithTime}), checking for any newer attempt of the same rollout regardless of
     *  JSON key order so a replacement rollout with the same payload cannot suppress evidence for this rollout and a
     *  newer retry of this rollout with reordered JSON never causes a duplicate {@code done} row.
     *
     *  <p>Strictly requires {@code agentCommand.rolloutId = #{rolloutId}} and
     *  {@code devices.customerId = agentRollout.customerId = customerId}. Pre-migration rows keep
     *  {@code rolloutId IS NULL} so ambiguous historical manual/configuration installs are never claimed, cancelled,
     *  or completed by a rollout, and cross-tenant reused device numbers are never touched.</p>
     *
     *  @return rows ended. */
    @Update({"UPDATE agentCommand SET status = 'done', completedAt = #{now}, detail = #{detail} " +
            "WHERE deviceNumber = #{deviceNumber} AND type = 'app.install' AND payload = #{payload} " +
            "AND rolloutId = #{rolloutId} " +
            "AND EXISTS (SELECT 1 FROM agentRollout r JOIN devices d ON d.number = agentCommand.deviceNumber " +
            "WHERE r.id = #{rolloutId} AND r.customerId = #{customerId} AND d.customerId = r.customerId) " +
            "AND (status IN ('pending','delivered') OR (status = 'expired' AND deliveredAt IS NOT NULL " +
            "AND detail IS NULL AND NOT EXISTS (SELECT 1 FROM agentCommand n " +
            "WHERE n.deviceNumber = agentCommand.deviceNumber AND n.type = 'app.install' " +
            "AND n.rolloutId = agentCommand.rolloutId AND n.id > agentCommand.id))) " +
            "AND createdAt >= #{since}"})
    int completeOpenInstalls(@Param("rolloutId") int rolloutId, @Param("customerId") int customerId,
                             @Param("deviceNumber") String deviceNumber, @Param("payload") String payload,
                             @Param("since") long since, @Param("now") long now, @Param("detail") String detail);
}
