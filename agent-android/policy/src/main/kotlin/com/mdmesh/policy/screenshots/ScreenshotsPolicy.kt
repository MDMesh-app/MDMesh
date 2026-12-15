package com.mdmesh.policy.screenshots

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.TogglePolicy

/**
 * Capability-abstracted screenshot / screen-capture control.
 *
 * `setEnabled(true)` allows screenshots; `setEnabled(false)` blocks them. Backed
 * by [android.app.admin.DevicePolicyManager.setScreenCaptureDisabled], whose
 * argument is inverted (it takes *disabled*). The single concrete strategy
 * ([ScreenCaptureDisablePolicy]) is selected by [ScreenshotsPolicyFactory]. A configuration that stops
 * managing the key lifts the block ([release] is an Allow).
 */
interface ScreenshotsPolicy : TogglePolicy, ReleasablePolicy {

    override fun release(): PolicyOutcome = setEnabled(true)

    override fun setEnabled(enabled: Boolean): PolicyOutcome

    companion object {
        const val CAPABILITY_KEY = "screenshots"
    }
}
