package com.mdmesh.policy.appuninstall

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.UserRestrictions
import com.mdmesh.policy.wifi.DpmHandle

internal class AppUninstallRestrictionPolicy(
    private val handle: DpmHandle,
) : AppUninstallPolicy {

    override val capabilityKey: String = AppUninstallPolicy.CAPABILITY_KEY

    private val restrictions: Set<String> =
        UserRestrictions.forKey(AppUninstallPolicy.CAPABILITY_KEY).orEmpty()

    override fun isSupported(): Boolean =
        handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun setEnabled(enabled: Boolean): PolicyOutcome = runCatching {
        restrictions.forEach { key ->
            if (enabled) {
                handle.dpm.clearUserRestriction(handle.admin, key)
            } else {
                handle.dpm.addUserRestriction(handle.admin, key)
            }
        }
        PolicyOutcome.Applied
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "appUninstall setEnabled failed") }
    
    override fun release(): PolicyOutcome = setEnabled(true)
}

