/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.keyguard

import android.app.KeyguardManager
import android.os.Build
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.policy.wifi.DpmHandle

/** Platform surface for `keyguard` so [KeyguardPolicy] runs in plain JVM tests without Android stubs. */
interface KeyguardControl {
    fun isDeviceOwner(): Boolean
    fun isDeviceSecure(): Boolean
    fun setKeyguardDisabled(disabled: Boolean): Boolean
}

/**
 * [KeyguardControl] backed by [DevicePolicyManager] (via [com.mdmesh.devicepolicy.DpmWrites]) and [KeyguardManager].
 */
class DpmKeyguardControl(
    private val handle: DpmHandle,
    private val keyguard: KeyguardManager,
) : KeyguardControl {
    override fun isDeviceOwner(): Boolean = handle.dpm.isDeviceOwnerApp(handle.admin.packageName)
    override fun isDeviceSecure(): Boolean = keyguard.isDeviceSecure
    override fun setKeyguardDisabled(disabled: Boolean): Boolean = handle.writes.keyguardDisabled(disabled)
}

/**
 * `keyguard`: controls whether the device lock screen (keyguard) is disabled (#502). Device Owner only, API 24+.
 *
 *  - **Block (`false`)**: disables the swipe lock screen via `setKeyguardDisabled(true)`. AOSP refuses this call
 *    (returns `false`) whenever [KeyguardManager.isDeviceSecure] is `true`; in that case this policy returns
 *    [PolicyOutcome.Deferred] (never `Failed`) so the rest of `config.apply` succeeds and retries once the screen lock
 *    is removed.
 *  - **Allow (`true`)** and **Release (`Not managed` / absent)**: calls `setKeyguardDisabled(false)` to re-enable the
 *    lock screen cleanly.
 */
class KeyguardPolicy(
    private val control: KeyguardControl,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : TogglePolicy, ReleasablePolicy {

    override val capabilityKey: String = CAPABILITY_KEY

    /** Not wrapped: a throw reaches [com.mdmesh.policy.TogglePolicyResolver] as a probe error (fail closed). */
    override fun isSupported(): Boolean = sdkInt >= MIN_SDK && control.isDeviceOwner()

    override fun setEnabled(enabled: Boolean): PolicyOutcome = runCatching {
        if (!control.isDeviceOwner()) return@runCatching PolicyOutcome.Unsupported
        if (enabled) enableKeyguard() else disableKeyguard()
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "keyguard setEnabled failed") }

    override fun release(): PolicyOutcome = setEnabled(true)

    private fun disableKeyguard(): PolicyOutcome {
        if (control.isDeviceSecure()) {
            return PolicyOutcome.Deferred(DEVICE_SECURE)
        }
        return when {
            control.setKeyguardDisabled(true) -> PolicyOutcome.Applied
            control.isDeviceSecure() -> PolicyOutcome.Deferred(DEVICE_SECURE)
            else -> PolicyOutcome.Failed("Android refused to disable the lock screen")
        }
    }

    private fun enableKeyguard(): PolicyOutcome =
        if (control.setKeyguardDisabled(false)) {
            PolicyOutcome.Applied
        } else {
            PolicyOutcome.Failed("Android refused to re-enable the lock screen")
        }

    companion object {
        const val CAPABILITY_KEY = "keyguard"
        const val MIN_SDK = 24
        const val DEVICE_SECURE = "Lock screen stays enabled while a PIN, pattern, or password is set."
    }
}

/** Selects [KeyguardPolicy] when the agent is Device Owner on API 24+; null otherwise. */
object KeyguardPolicyFactory {
    fun create(
        control: KeyguardControl?,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): KeyguardPolicy? {
        control ?: return null
        return KeyguardPolicy(control, sdkInt).takeIf { it.isSupported() }
    }
}
