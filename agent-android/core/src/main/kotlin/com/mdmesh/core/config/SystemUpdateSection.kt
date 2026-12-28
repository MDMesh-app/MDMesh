package com.mdmesh.core.config

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.systemupdate.SystemUpdateControl
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigSystemUpdate

/**
 * Android OS system update policy (`config.apply.systemUpdate`, protocol 1.14).
 *
 * Absent = not managed: leaves any unmanaged device untouched, and clears the Device Owner system update policy
 * (`setSystemUpdatePolicy(null)`) when a configuration stops managing it.
 */
class SystemUpdateSection(
    private val control: SystemUpdateControl,
) : ValueSection<ConfigSystemUpdate>("systemUpdate") {

    override fun desired(doc: ConfigApplyPayload): ConfigSystemUpdate? = doc.systemUpdate

    override fun set(value: ConfigSystemUpdate): PolicyOutcome = control.apply(value)

    override fun release(): PolicyOutcome = control.release()
}
