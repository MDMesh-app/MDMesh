package com.mdmesh.core.config

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.password.PasswordPolicyControl
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigPasswordPolicy

/**
 * Screen-lock password policy (`config.apply.passwordPolicy`, protocol 1.14).
 *
 * Absent = not managed: leaves any unmanaged device untouched, and resets password complexity to `none` (API 31+)
 * and maximum time to lock to `0` when a configuration stops managing it.
 */
class PasswordPolicySection(
    private val control: PasswordPolicyControl,
) : ValueSection<ConfigPasswordPolicy>(NAME) {

    override fun desired(doc: ConfigApplyPayload): ConfigPasswordPolicy? = doc.passwordPolicy

    override fun set(value: ConfigPasswordPolicy): PolicyOutcome = control.apply(value)

    override fun release(): PolicyOutcome = control.release()

    companion object {
        const val NAME = "passwordPolicy"
    }
}
