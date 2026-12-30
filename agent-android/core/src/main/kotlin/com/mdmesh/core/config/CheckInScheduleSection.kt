package com.mdmesh.core.config

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigCheckInSchedule

/**
 * Connectivity check-in schedule section (`config.apply.checkInSchedule`, protocol 1.15).
 *
 * PR 1 contract scaffold: wired into [standardSections] so the ledger and contract tests stay aligned,
 * while returning [PolicyOutcome.Unsupported] and NOT advertising `device.connectivitySchedule` yet.
 * PR 2 replaces this stub with schedule enforcement and enables capability advertisement.
 */
class CheckInScheduleSection : ValueSection<ConfigCheckInSchedule>(NAME) {

    override fun desired(doc: ConfigApplyPayload): ConfigCheckInSchedule? = doc.checkInSchedule

    override fun set(value: ConfigCheckInSchedule): PolicyOutcome = PolicyOutcome.Unsupported

    companion object {
        const val NAME = "checkInSchedule"
    }
}
