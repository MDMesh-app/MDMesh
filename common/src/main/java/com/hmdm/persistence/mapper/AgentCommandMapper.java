/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence.mapper;

import com.hmdm.persistence.domain.AgentCommand;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.SelectKey;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * <p>MyBatis mapper for the opaque agent v1 command queue ({@link AgentCommand}). The server never
 * interprets {@code type}/{@code payload}; this mapper only stores and forwards them.</p>
 */
public interface AgentCommandMapper {

    @Insert({"INSERT INTO agentCommand (deviceNumber, type, payload, requiresCapability, status, createdAt, deliveredAt, " +
            "completedAt, detail, agentVersion, origin, createdBy, createdByLogin, createdAs, configured) " +
            "VALUES (#{deviceNumber}, #{type}, #{payload}, #{requiresCapability}, #{status}, #{createdAt}, #{deliveredAt}, " +
            "#{completedAt}, #{detail}, #{agentVersion}, #{origin}, #{createdBy}, #{createdByLogin}, #{createdAs}, " +
            "#{configured})"})
    @SelectKey(statement = "SELECT currval('agentcommand_id_seq')", keyColumn = "id", keyProperty = "id",
            before = false, resultType = int.class)
    void insert(AgentCommand command);

    /** Ends the device's open app.install of the app {@code payload} installs as 'expired' with {@code detail}: a
     *  late device result still overwrites it ({@link #markResultWithTime}). @return rows ended, 0 or 1. */
    @Update({"UPDATE agentCommand SET status = 'expired', completedAt = #{now}, detail = #{detail} " +
            "WHERE deviceNumber = #{deviceNumber} AND type = 'app.install' AND status IN ('pending','delivered') " +
            "AND mdmesh_install_package(payload) = mdmesh_install_package(#{payload})"})
    int supersedeOpenInstall(@Param("deviceNumber") String deviceNumber, @Param("payload") String payload,
                             @Param("now") long now, @Param("detail") String detail);

    @Select({"SELECT * FROM agentCommand WHERE deviceNumber = #{deviceNumber} AND status = 'pending' ORDER BY id"})
    List<AgentCommand> listPending(@Param("deviceNumber") String deviceNumber);

    /** Whether {@link #listPending} would return any row, without reading the rows (one index probe). */
    @Select({"SELECT EXISTS(SELECT 1 FROM agentCommand WHERE deviceNumber = #{deviceNumber} AND status = 'pending')"})
    boolean hasPending(@Param("deviceNumber") String deviceNumber);

    @Select({"SELECT * FROM agentCommand WHERE deviceNumber = #{deviceNumber} AND id = #{id}"})
    AgentCommand findByDeviceAndId(@Param("deviceNumber") String deviceNumber, @Param("id") Integer id);

    /** Locks an active rollout row in SHARE mode before claiming one of its commands, in the same lock order
     *  ({@code agentRollout} before {@code agentCommand}) as rollout cancellation so the two serialize without
     *  deadlocking. @return the rollout id while active, or null once done/cancelled/absent. */
    @Select({"SELECT id FROM agentRollout WHERE id = #{id} AND stage IN ('canary','fleet') FOR SHARE"})
    Integer lockActiveRolloutShare(@Param("id") int id);

    /** Locks the customer's active rollout row (if any) in SHARE mode before locking {@code devices} and superseding
     *  an open {@code app.install}, strictly obeying the {@code customers -> agentRollout -> devices -> agentCommand}
     *  lock order. {@code FOR SHARE OF r} locks only {@code agentRollout}, not {@code devices}, so a manual install
     *  queued while a rollout is finishing waits for atomic completion + retirement instead of superseding the
     *  rollout's command before version evidence is recorded. @return the active rollout id, or null if none/gone. */
    @Select({"SELECT r.id FROM agentRollout r JOIN devices d ON d.customerId = r.customerId " +
            "WHERE d.number = #{deviceNumber} AND r.stage IN ('canary','fleet') FOR SHARE OF r"})
    Integer lockActiveRolloutForDeviceShare(@Param("deviceNumber") String deviceNumber);

    /**
     * Atomically claim a pending command for delivery. Returns the row as THIS caller claimed it, or null if a
     * concurrent check-in already did — so a command is delivered to exactly one check-in, with the payload it held when
     * claimed. A rollout-owned command is claimed only while its rollout is still active. A select that writes:
     * affectData marks the session dirty, so the transaction commits it.
     */
    @Select(affectData = true, value = {"UPDATE agentCommand SET status = 'delivered', deliveredAt = #{deliveredAt} " +
            "WHERE id = #{id} AND status = 'pending' " +
            "AND (rolloutId IS NULL OR EXISTS (SELECT 1 FROM agentRollout " +
            "WHERE id = agentCommand.rolloutId AND stage IN ('canary','fleet'))) " +
            "RETURNING *"})
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    AgentCommand claimForDelivery(@Param("id") Integer id, @Param("deliveredAt") Long deliveredAt);

    /**
     * Record a terminal result, but only if the command isn't already GENUINELY terminal — first
     * real result wins; a late/duplicate ack can't overwrite a done/failed (+ its detail). A
     * device-reported result DOES overwrite 'expired': expiry is the server's guess, the device's
     * report is the truth (a slow install may complete after the lazy expiry flipped it).
     * Ownership rides the WHERE (id + deviceNumber) so no pre-SELECT is needed.
     */
    @Update({"UPDATE agentCommand SET status = #{status}, detail = #{detail}, completedAt = #{completedAt} " +
            "WHERE id = #{id} AND deviceNumber = #{deviceNumber} " +
            "AND status NOT IN ('done','failed','unsupported')"})
    void markResultWithTime(@Param("deviceNumber") String deviceNumber, @Param("id") Integer id,
                            @Param("status") String status, @Param("detail") String detail,
                            @Param("completedAt") Long completedAt);

    /**
     * The server refuses a command it has not handed out: 'failed' with the reason, but only while it is still pending.
     * One a concurrent check-in already delivered ({@link #claimForDelivery}) is on the device, whose result counts.
     */
    @Update({"UPDATE agentCommand SET status = 'failed', detail = #{detail}, completedAt = #{completedAt} " +
            "WHERE id = #{id} AND deviceNumber = #{deviceNumber} AND status = 'pending'"})
    int failPending(@Param("deviceNumber") String deviceNumber, @Param("id") Integer id,
                    @Param("detail") String detail, @Param("completedAt") Long completedAt);

    /**
     * Two-tier lazy expiry: PENDING ages by creation time, but DELIVERED ages by delivery time
     * with its own (longer) leash — the device already holds a delivered command, and expiring it
     * by createdAt was killing slow in-flight installs at the 60-minute mark. A pending one held back because the
     * device's agent doesn't report its requiresCapability (not among {@code tokens}) gets {@code missing} and that
     * capability as its detail.
     */
    @Update({"UPDATE agentCommand SET status = 'expired', completedAt = #{now}, " +
            "detail = CASE WHEN status = 'pending' AND requiresCapability <> '' AND NOT (requiresCapability = " +
            "ANY(#{tokens,typeHandler=org.apache.ibatis.type.ArrayTypeHandler})) " +
            "THEN #{missing} || requiresCapability ELSE detail END " +
            "WHERE deviceNumber = #{deviceNumber} AND (" +
            "(status = 'pending' AND createdAt < #{pendingCutoff}) OR " +
            "(status = 'delivered' AND deliveredAt IS NOT NULL AND deliveredAt < #{deliveredCutoff}))"})
    void expireStale(@Param("deviceNumber") String deviceNumber, @Param("pendingCutoff") long pendingCutoff,
                     @Param("deliveredCutoff") long deliveredCutoff, @Param("now") long now,
                     @Param("tokens") String[] tokens, @Param("missing") String missing);

    /**
     * End the device's DELIVERED commands of {@code type} handed out before {@code deliveredBefore} (the arrival of
     * a check-in that carried no result for them): see {@code ConfigReconcileDecision.ABANDONED_DETAIL}. 'expired',
     * so a late device result still overwrites it ({@link #markResultWithTime}).
     */
    @Update({"UPDATE agentCommand SET status = 'expired', completedAt = #{now}, detail = #{detail} " +
            "WHERE deviceNumber = #{deviceNumber} AND type = #{type} AND status = 'delivered' " +
            "AND deliveredAt IS NOT NULL AND deliveredAt < #{deliveredBefore}"})
    int abandonDelivered(@Param("deviceNumber") String deviceNumber, @Param("type") String type,
                         @Param("deliveredBefore") long deliveredBefore, @Param("now") long now,
                         @Param("detail") String detail);

    @Select({"SELECT * FROM agentCommand WHERE deviceNumber = #{deviceNumber} AND createdAt >= #{since} " +
            "ORDER BY id DESC LIMIT #{limit}"})
    List<AgentCommand> listHistory(@Param("deviceNumber") String deviceNumber,
                                   @Param("since") long since, @Param("limit") int limit);

    @Select({"SELECT COUNT(*) FROM agentCommand WHERE deviceNumber = #{deviceNumber} AND type = #{type} AND status IN ('pending','delivered')"})
    int countOpenOfType(@Param("deviceNumber") String deviceNumber, @Param("type") String type);

    /** Only a pending row: one already delivered ({@link #claimForDelivery}) is never changed under the device. */
    @Update({"UPDATE agentCommand SET payload = #{payload} WHERE deviceNumber = #{deviceNumber} AND type = #{type} " +
            "AND status = 'pending' AND payload IS DISTINCT FROM #{payload}"})
    int refreshPending(@Param("deviceNumber") String deviceNumber, @Param("type") String type,
                       @Param("payload") String payload);

    @Select({"SELECT * FROM agentCommand WHERE deviceNumber = #{deviceNumber} AND type = #{type} ORDER BY id DESC LIMIT 1"})
    AgentCommand findLatestOfType(@Param("deviceNumber") String deviceNumber, @Param("type") String type);

    @Select({"SELECT * FROM agentCommand WHERE deviceNumber = #{deviceNumber} AND type = #{type} ORDER BY id DESC LIMIT #{limit}"})
    List<AgentCommand> listLatestOfType(@Param("deviceNumber") String deviceNumber, @Param("type") String type,
                                        @Param("limit") int limit);

    @Select({"SELECT * FROM agentCommand WHERE deviceNumber = #{deviceNumber} AND type IN ('app.install','app.uninstall') " +
            "ORDER BY id DESC LIMIT #{limit}"})
    List<AgentCommand> listLatestAppCommands(@Param("deviceNumber") String deviceNumber, @Param("limit") int limit);
}
