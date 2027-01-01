/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.policy.unknownsources

import android.os.Build
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.policy.UserRestrictions

/**
 * Capability-abstracted control over installing apps from unknown sources.
 *
 * Polarity follows [TogglePolicy] (`true = allowed`, `false = blocked`):
 *  - `setEnabled(false)` adds `DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY` on API 29+ (Android 10+) and
 *    `DISALLOW_INSTALL_UNKNOWN_SOURCES` on API 24–28. The Device Owner's own silent installs are unaffected.
 *  - `setEnabled(true)` and [release] clear the restriction.
 *
 * Coordinates with kiosk mode via [UnknownSourcesKioskHold] so kiosk mode can keep unknown sources blocked without
 * fighting this policy.
 */
interface InstallUnknownSourcesPolicy : TogglePolicy, ReleasablePolicy {

    override fun release(): PolicyOutcome = setEnabled(true)

    override fun setEnabled(enabled: Boolean): PolicyOutcome

    companion object {
        const val CAPABILITY_KEY = "installUnknownSources"
        const val MIN_SDK = 24
        const val GLOBAL_MIN_SDK = 29

        /** Restriction key used on [sdkInt]: global on Android 10+ (API 29), per-user on API 24–28. */
        fun restrictionKey(sdkInt: Int = Build.VERSION.SDK_INT): String =
            if (sdkInt >= GLOBAL_MIN_SDK) {
                UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY
            } else {
                UserRestrictions.DISALLOW_INSTALL_UNKNOWN_SOURCES
            }
    }
}

/**
 * Base [InstallUnknownSourcesPolicy] backed by [RestrictionAccess] with post-write readback.
 */
internal class InstallUnknownSourcesRestrictionPolicy(
    private val access: RestrictionAccess,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : InstallUnknownSourcesPolicy {

    override val capabilityKey: String = InstallUnknownSourcesPolicy.CAPABILITY_KEY

    private val key: String = InstallUnknownSourcesPolicy.restrictionKey(sdkInt)

    /** Not wrapped: a throw reaches [com.mdmesh.policy.TogglePolicyResolver] as a probe error (fail closed). */
    override fun isSupported(): Boolean =
        sdkInt >= InstallUnknownSourcesPolicy.MIN_SDK && access.isDeviceOwner()

    override fun setEnabled(enabled: Boolean): PolicyOutcome = runCatching {
        if (enabled) access.clearRestriction(key) else access.addRestriction(key)
        val blocked = access.hasRestriction(key)
        when {
            blocked == !enabled -> PolicyOutcome.Applied
            enabled -> PolicyOutcome.Deferred(
                "Install unknown apps: allowed, but another admin or the system still blocks it ($key)",
            )
            else -> PolicyOutcome.Deferred(
                "Install unknown apps: blocked, but Android didn't record it ($key)",
            )
        }
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "$capabilityKey setEnabled failed") }
}

/**
 * Selects [InstallUnknownSourcesPolicy] when the agent is Device Owner on API 24+; null otherwise.
 * Wraps the policy in [KioskHeldInstallUnknownSourcesPolicy] so kiosk mode keeps unknown sources blocked.
 */
object InstallUnknownSourcesPolicyFactory {
    fun create(
        access: RestrictionAccess,
        kiosk: UnknownSourcesKioskHold = UnknownSourcesKioskHold.None,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): InstallUnknownSourcesPolicy? =
        InstallUnknownSourcesRestrictionPolicy(access, sdkInt)
            .takeIf { it.isSupported() }
            ?.let { KioskHeldInstallUnknownSourcesPolicy(it, kiosk) }
}
