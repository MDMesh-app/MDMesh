package com.mdmesh.policy.accounts

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.UserRestrictions
import com.mdmesh.policy.wifi.DpmHandle

/**
 * Account strategy via the `DISALLOW_MODIFY_ACCOUNTS` user restriction (API 18, below the module floor).
 *
 * Only a Device Owner sets it for the whole device, so [isSupported] requires Device Owner, as the other
 * restriction strategies do. It is releasable: when a configuration stops managing the key after a block, the
 * block is lifted, so Not managed never leaves a device unable to sign in to an account.
 */
internal class ModifyAccountsRestrictionPolicy(
    private val handle: DpmHandle,
) : ModifyAccountsPolicy, ReleasablePolicy {

    override val capabilityKey: String = ModifyAccountsPolicy.CAPABILITY_KEY

    private val restrictions: Set<String> =
        UserRestrictions.forKey(ModifyAccountsPolicy.CAPABILITY_KEY).orEmpty()

    override fun isSupported(): Boolean = handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun setEnabled(enabled: Boolean): PolicyOutcome = runCatching {
        // Feature ON (enabled=true) => account changes allowed => restriction cleared; OFF => blocked => added.
        restrictions.forEach { key ->
            if (enabled) {
                handle.dpm.clearUserRestriction(handle.admin, key)
            } else {
                handle.dpm.addUserRestriction(handle.admin, key)
            }
        }
        PolicyOutcome.Applied
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "modifyAccounts setEnabled failed") }

    override fun release(): PolicyOutcome = setEnabled(true)
}
