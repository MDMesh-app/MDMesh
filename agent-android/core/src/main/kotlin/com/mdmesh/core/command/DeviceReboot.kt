package com.mdmesh.core.command

import com.mdmesh.policy.wifi.DpmHandle

/** Reboots the device as Device Owner, inline. The call never returns on a reboot and refuses by throwing (an
 *  [IllegalStateException] during a phone call), so `before` must leave its record on disk. */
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
        return runCatching(call).fold({ Outcome.Rebooting }, Outcome::Failed)
    }
}
