package com.mdmesh.core.command.handlers

import com.mdmesh.core.command.CommandHandler
import com.mdmesh.core.command.CommandResults
import com.mdmesh.core.power.PowerModeStore
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.DeviceAction
import com.mdmesh.proto.ProtocolJson
import kotlinx.serialization.Serializable

/** `device.powerMode` — switch connectivity between battery-saving "adaptive" and "alwaysOn". */
class DevicePowerModeHandler(
    private val store: PowerModeStore,
) : CommandHandler {

    override val type: String = DeviceAction.POWER_MODE

    @Serializable
    private data class Payload(val mode: String)

    override suspend fun handle(command: CommandEnvelope): CommandResult = runCatching {
        val p = command.payload?.let { ProtocolJson.json.decodeFromJsonElement(Payload.serializer(), it) }
            ?: return CommandResults.failed(command, "device.powerMode requires { mode }")
        store.set(p.mode)
        // The wake socket follows the store's mode at once (CredentialsFollower), not at the next screen-on.
        CommandResults.done(command, "power mode = ${store.get()}")
    }.getOrElse { CommandResults.failed(command, it.message ?: "power mode failed") }
}
