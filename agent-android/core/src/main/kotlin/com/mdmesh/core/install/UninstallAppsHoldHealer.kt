/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.mdmesh.core.install

import android.util.Log
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.UserRestrictions
import com.mdmesh.policy.uninstallapps.UninstallAppsHold
import kotlinx.coroutines.CancellationException

/**
 * Startup / worker self-heal for a persisted [UninstallAppsHold] left behind by process death or reboot mid-uninstall.
 * Modeled on `KioskApplier.releaseStaleVolumeLock()` and `FactoryResetWipeHold` recovery.
 */
class UninstallAppsHoldHealer(
    private val hold: UninstallAppsHold,
    private val restrictions: RestrictionAccess,
    private val configuredUninstallApps: () -> Boolean?,
    private val markConfigStale: () -> Unit = {},
    private val exclusive: suspend (suspend () -> Unit) -> Unit = { it() },
) {
    /**
     * Checks for a stale persisted hold under [exclusive]. If one exists (no uninstall is active in this process),
     * consumes it and restores `DISALLOW_UNINSTALL_APPS` when the configuration blocks uninstalls (`false`) or when
     * the policy is unmanaged (`null`) and the restriction was active before the interrupted uninstall.
     *
     * @return `true` if a stale hold was found and healed.
     */
    suspend fun healIfStale(): Boolean {
        var healed = false
        try {
            exclusive {
                val stale = hold.consumeStaleHold() ?: return@exclusive
                healed = true
                if (!restrictions.isDeviceOwner()) return@exclusive
                val configured = configuredUninstallApps()
                val shouldBlock = configured == false || (configured == null && stale.wasBlocked)
                try {
                    if (shouldBlock) {
                        restrictions.addRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS)
                    }
                } finally {
                    if (configured == false) {
                        runCatching(markConfigStale)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.w(TAG, "stale uninstall hold heal failed", e)
        }
        return healed
    }

    private companion object {
        const val TAG = "UninstallAppsHoldHealer"
    }
}
