package com.mdmesh.core.command

import com.mdmesh.policy.wifi.DpmHandle

/** Reboots the device as Device Owner, inline. The call never returns on a reboot and refuses by throwing an
 *  [IllegalStateException] (a phone call) or [SecurityException], so `before` must leave its record on disk. Any
 *  other throw is system_server dying under an accepted reboot, so it stays [Outcome.Rebooting]. */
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
        val refusal = runCatching(call).exceptionOrNull()
            ?.takeIf { it is IllegalStateException || it is SecurityException }
        return refusal?.let(Outcome::Failed) ?: Outcome.Rebooting
    }
}
