package com.mdmesh.policy.appuninstall

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.TogglePolicy

interface AppUninstallPolicy : TogglePolicy, ReleasablePolicy {
    override fun setEnabled(enabled: Boolean): PolicyOutcome
    companion object {
        const val CAPABILITY_KEY = "appUninstall"
    }
}

