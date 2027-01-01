package com.mdmesh.core.config

import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.proto.CheckInScheduleValidator
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigCheckInSchedule

/**
 * Connectivity check-in schedule section (`config.apply.checkInSchedule`, protocol 1.15).
 *
 * Persists the validated canonical schedule durably via [CheckInScheduleStore] (mirrored
 * SharedPreferences with monotonic generation) and clears both copies when a document stops
 * managing `checkInSchedule`. Invalid or malformed payloads return [PolicyOutcome.Failed] so
 * unrelated configuration sections still apply cleanly.
 */
class CheckInScheduleSection(
    private val store: CheckInScheduleStore,
) : ValueSection<ConfigCheckInSchedule>(NAME) {

    override fun desired(doc: ConfigApplyPayload): ConfigCheckInSchedule? = doc.checkInSchedule

    override fun record(): Map<String, ConfigCheckInSchedule> =
        store.currentScheduleOrNull()?.let { mapOf(NAME to it) } ?: emptyMap()

    override fun set(value: ConfigCheckInSchedule): PolicyOutcome {
        val canonical = CheckInScheduleValidator.canonicalize(value)
            ?: return PolicyOutcome.Failed(INVALID_REASON)
        return if (store.set(canonical)) {
            PolicyOutcome.Applied
        } else {
            PolicyOutcome.Failed(SAVE_FAILED_REASON)
        }
    }

    override fun release(): PolicyOutcome =
        if (store.clear()) {
            PolicyOutcome.Applied
        } else {
            PolicyOutcome.Failed(RELEASE_FAILED_REASON)
        }

    companion object {
        const val NAME = "checkInSchedule"
        const val INVALID_REASON = "invalid check-in schedule"
        const val SAVE_FAILED_REASON = "failed to save check-in schedule"
        const val RELEASE_FAILED_REASON = "failed to clear check-in schedule"
    }
}
