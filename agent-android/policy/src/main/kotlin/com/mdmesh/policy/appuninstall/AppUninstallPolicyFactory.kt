package com.mdmesh.policy.appuninstall

import com.mdmesh.policy.wifi.DpmHandle

object AppUninstallPolicyFactory {

    fun create(handle: DpmHandle): AppUninstallPolicy? =
        listOf(AppUninstallRestrictionPolicy(handle)).firstOrNull { it.isSupported() }
}

