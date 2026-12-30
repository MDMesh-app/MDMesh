package com.mdmesh.core.config

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigCheckInSchedule

/**
 * Connectivity check-in schedule section (`config.apply.checkInSchedule`, protocol 1.15).
 *
 * PR 1 contract scaffold: wired into [standardSections] so the ledger and contract tests stay aligned,
 * while returning [PolicyOutcome.Unsupported] for any present payload (valid or malformed) and NOT
 * advertising `device.connectivitySchedule` yet. Because [ConfigCheckInSchedule] isolates decode errors
 * at the wrapper boundary, malformed `checkInSchedule` JSON never blocks unrelated config sections.
 * PR 2 replaces this stub with schedule enforcement, malformed-payload failure reporting, and capability
 * advertisement.
 */
class CheckInScheduleSection : ValueSection<ConfigCheckInSchedule>(NAME) {

    override fun desired(doc: ConfigApplyPayload): ConfigCheckInSchedule? = doc.checkInSchedule

    override fun set(value: ConfigCheckInSchedule): PolicyOutcome = PolicyOutcome.Unsupported

    companion object {
        const val NAME = "checkInSchedule"
    }
}
