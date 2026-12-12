package com.mdmesh.core.command.handlers

import com.mdmesh.core.command.CommandHandler
import com.mdmesh.core.command.CommandResults
import com.mdmesh.core.command.DeviceReboot
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandResult

/** `device.reboot` (Device Owner). A reboot never returns, so `done: rebooting` is [save]d to disk first and goes out
 *  on the first check-in after the boot; a refusal replaces it with `failed`. */
class DeviceRebootHandler(
    private val reboot: DeviceReboot,
    private val save: (CommandResult) -> Unit,
) : CommandHandler {

    override val type: String = "device.reboot"

    override suspend fun handle(command: CommandEnvelope): CommandResult {
        val rebooting = CommandResults.done(command, "rebooting")
        return when (val outcome = reboot.reboot(before = { save(rebooting) })) {
            DeviceReboot.Outcome.Rebooting -> rebooting
            DeviceReboot.Outcome.NotDeviceOwner -> CommandResults.unsupported(command, "reboot requires Device Owner")
            is DeviceReboot.Outcome.Failed -> CommandResults.failed(command, detail(outcome.cause)).also(save)
        }
    }

    private fun detail(cause: Throwable): String = when (cause) {
        is IllegalStateException -> "Android refused to reboot now, for example because a phone call is in progress."
        else -> cause.message ?: "reboot failed"
    }
}
