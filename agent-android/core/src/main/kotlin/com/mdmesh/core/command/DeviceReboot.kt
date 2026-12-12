package com.mdmesh.core.command

import android.os.DeadSystemException
import com.mdmesh.policy.wifi.DpmHandle

/** Reboots the device as Device Owner, inline. The call never returns on a reboot, so `before` must leave its record
 *  on disk. Only system_server dying under the accepted reboot keeps [Outcome.Rebooting]: what
 *  `RemoteException.rethrowFromSystemServer` throws for it, a RuntimeException caused by a [DeadSystemException]
 *  (up to API 32) or the hidden `DeadSystemRuntimeException` (from 33). Any other throw is a refusal, such as an
 *  [IllegalStateException] during a phone call. */
class DeviceReboot(private val isDeviceOwner: () -> Boolean, private val call: () -> Unit) {

    constructor(handle: DpmHandle) :
        this({ handle.dpm.isDeviceOwnerApp(handle.admin.packageName) }, { handle.dpm.reboot(handle.admin) })

    sealed interface Outcome {
        data object NotDeviceOwner : Outcome
        data object Rebooting : Outcome
        data class Failed(val cause: Throwable) : Outcome
    }

    fun reboot(before: () -> Unit): Outcome {
        if (!isDeviceOwner()) return Outcome.NotDeviceOwner
        before()
        val refusal = runCatching(call).exceptionOrNull()?.takeUnless(::isSystemDeath)
        return refusal?.let(Outcome::Failed) ?: Outcome.Rebooting
    }

    // DeadSystemRuntimeException (API 33+) carries a DeadSystemException cause too.
    private fun isSystemDeath(e: Throwable) = e.cause is DeadSystemException
}
