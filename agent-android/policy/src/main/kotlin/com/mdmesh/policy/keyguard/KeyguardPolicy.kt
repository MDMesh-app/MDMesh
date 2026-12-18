package com.mdmesh.policy.keyguard

import android.os.Build
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.policy.wifi.DpmHandle

/**
 * The lock screen (keyguard). `setEnabled(true)` allows it; `setEnabled(false)` turns it off with
 * [android.app.admin.DevicePolicyManager.setKeyguardDisabled], so the screen wakes straight to the app. Some scanner
 * firmware only sends its scan broadcast while the keyguard is off. Android refuses to turn it off while a PIN,
 * pattern or password is set; that is reported as [PolicyOutcome.Deferred]. A configuration that stops managing the
 * key lifts it ([release] is an Allow). Device Owner only, API 23+.
 */
internal class KeyguardPolicy(private val handle: DpmHandle) : TogglePolicy, ReleasablePolicy {

    override val capabilityKey: String = CAPABILITY_KEY

    override fun isSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun setEnabled(enabled: Boolean): PolicyOutcome = runCatching {
        // DPM takes "disabled"; feature ON (enabled=true) => keyguard not disabled.
        val taken = handle.writes.keyguardDisabled(!enabled)
        if (taken || enabled) PolicyOutcome.Applied else PolicyOutcome.Deferred(SECURE_LOCK)
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "keyguard setEnabled failed") }

    override fun release(): PolicyOutcome = setEnabled(true)

    companion object {
        const val CAPABILITY_KEY = "keyguard"
        const val SECURE_LOCK = "The device has a PIN, pattern or password, so Android keeps the lock screen"
    }
}
