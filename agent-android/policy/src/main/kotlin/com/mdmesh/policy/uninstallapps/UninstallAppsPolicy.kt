/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.uninstallapps

import android.os.Build
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.policy.UserRestrictions

/**
 * `uninstallApps`: controls whether users may uninstall apps (`UserManager.DISALLOW_UNINSTALL_APPS`).
 *
 * Polarity follows [TogglePolicy] (`true = allowed`, `false = blocked`). MDMesh-initiated app uninstalls hold the
 * block lifted temporarily via [UninstallAppsHold] so managed uninstalls succeed even when the policy blocks user
 * uninstalls.
 */
interface UninstallAppsPolicy : TogglePolicy, ReleasablePolicy {

    override fun release(): PolicyOutcome = setEnabled(true)

    override fun setEnabled(enabled: Boolean): PolicyOutcome

    companion object {
        const val CAPABILITY_KEY = "uninstallApps"
        const val MIN_SDK = 24
    }
}

internal class UninstallAppsRestrictionPolicy(
    private val access: RestrictionAccess,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : UninstallAppsPolicy {

    override val capabilityKey: String = UninstallAppsPolicy.CAPABILITY_KEY

    /** Not wrapped: a throw reaches [com.mdmesh.policy.TogglePolicyResolver] as a probe error (fail closed). */
    override fun isSupported(): Boolean =
        sdkInt >= UninstallAppsPolicy.MIN_SDK && access.isDeviceOwner()

    override fun setEnabled(enabled: Boolean): PolicyOutcome = runCatching {
        val key = UserRestrictions.DISALLOW_UNINSTALL_APPS
        if (enabled) access.clearRestriction(key) else access.addRestriction(key)
        val blocked = access.hasRestriction(key)
        when {
            blocked == !enabled -> PolicyOutcome.Applied
            enabled -> PolicyOutcome.Deferred(
                "App uninstalls: allowed, but another admin or the system still blocks it ($key)",
            )
            else -> PolicyOutcome.Deferred(
                "App uninstalls: blocked, but Android didn't record it ($key)",
            )
        }
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "$capabilityKey setEnabled failed") }
}

/**
 * Selects [UninstallAppsPolicy] when the agent is Device Owner on API 24+; null otherwise.
 * Wraps the policy in [HeldUninstallAppsPolicy] so an in-progress managed uninstall is never re-blocked mid-flight.
 */
object UninstallAppsPolicyFactory {
    fun create(
        access: RestrictionAccess,
        hold: UninstallAppsHold = UninstallAppsHold(),
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): UninstallAppsPolicy? =
        UninstallAppsRestrictionPolicy(access, sdkInt)
            .takeIf { it.isSupported() }
            ?.let { HeldUninstallAppsPolicy(it, hold) }
}
