/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.persistence.mapper.RolloutMapper;
import com.hmdm.testsupport.Fakes;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Ending a rollout's install once the device reports the target version: only the device's own app.install with the
 * rollout's payload (so not another app's, nor a manual install of the agent), queued since the rollout began, and
 * still pending or delivered, or the newest one when it expired after reaching the device without a reason (a result,
 * an expiry before delivery or with a reason, and an expired attempt a later one replaced, stay).
 */
public class RolloutInstallSqlTest {

    @Test
    public void onlyTheRolloutsOpenInstallsOnTheDeviceEnd() {
        String sql = Fakes.sqlOf(RolloutMapper.class, "completeOpenInstalls").replaceAll("\\s+", " ").trim();
        assertEquals("UPDATE agentCommand SET status = 'done', completedAt = #{now}, detail = #{detail} "
                + "WHERE deviceNumber = #{deviceNumber} AND type = 'app.install' AND payload = #{payload} "
                + "AND (status IN ('pending','delivered') OR (status = 'expired' AND deliveredAt IS NOT NULL "
                + "AND detail IS NULL AND NOT EXISTS (SELECT 1 FROM agentCommand n "
                + "WHERE n.deviceNumber = agentCommand.deviceNumber AND n.type = 'app.install' "
                + "AND n.payload = agentCommand.payload AND n.id > agentCommand.id))) "
                + "AND createdAt >= #{since}", sql);
    }

    @Test
    public void theDaoPassesItsArgumentsThrough() {
        Fakes.FakeMapper<RolloutMapper> fake = new Fakes.FakeMapper<>(RolloutMapper.class)
                .answer("completeOpenInstalls", a -> 2);
        RolloutDAO dao = new RolloutDAO(fake.mapper);

        assertEquals(2, dao.completeOpenInstalls("d1", "{\"packageName\":\"p\"}", 100L, 200L, "agent reports version 1"));
        assertEquals("[completeOpenInstalls[d1, {\"packageName\":\"p\"}, 100, 200, agent reports version 1]]",
                fake.calls.toString());
    }
}
