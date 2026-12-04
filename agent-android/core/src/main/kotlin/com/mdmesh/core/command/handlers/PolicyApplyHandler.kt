package com.mdmesh.core.command.handlers

import com.mdmesh.core.command.CommandHandler
import com.mdmesh.core.command.CommandResults
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ResolvedToggles
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.ProtocolJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `policy.apply` — applies a single toggle policy to a value. Payload (per
 * `proto/registry.md`): `{ "policy": "wifi", "value": false }`.
 *
 * Routing is fully data-driven: the policy key is looked up in [toggles] (the device's
 * supported strategies in the capability-abstraction layer, read per command, never kept:
 * Device-Owner status flips to true partway through QR provisioning, #76). There is no
 * per-policy `when` — adding a policy means registering its strategy, not editing here.
 * Unknown / unsupported keys degrade to `unsupported`, mirroring the open-registry contract;
 * a key whose support check threw fails the command instead.
 *
 * [exclusive] (`ConfigApplier.exclusive`) keeps applies out while the toggle changes and reads back, so a re-apply's
 * release can't land in between.
 */
class PolicyApplyHandler(
    private val toggles: () -> ResolvedToggles,
    private val exclusive: suspend (suspend () -> CommandResult) -> CommandResult = { it() },
) : CommandHandler {

    override val type: String = TYPE

    @Serializable
    private data class Payload(
        val policy: String,
        @SerialName("value") val enabled: Boolean,
    )

    override suspend fun handle(command: CommandEnvelope): CommandResult {
        val payload = command.payload
            ?: return CommandResults.failed(command, "policy.apply requires a payload")

        val parsed = runCatching {
            ProtocolJson.json.decodeFromJsonElement(Payload.serializer(), payload)
        }.getOrElse { return CommandResults.failed(command, "bad payload: ${it.message}") }

        return exclusive { apply(command, parsed) }
    }

    private fun apply(command: CommandEnvelope, parsed: Payload): CommandResult {
        val resolved = toggles()
        // Fail closed: a check that threw fails the command (retryable), it does not make the key unsupported.
        val error = resolved.errors[parsed.policy]
        val toggle = resolved[parsed.policy]
        return when {
            error != null -> CommandResults.failed(command, error.reason)
            toggle == null -> CommandResults.unsupported(command, "policy not supported: ${parsed.policy}")
            else -> outcomeResult(command, toggle.setEnabled(parsed.enabled))
        }
    }

    private fun outcomeResult(command: CommandEnvelope, outcome: PolicyOutcome): CommandResult =
        when (outcome) {
            PolicyOutcome.Applied -> CommandResults.done(command)
            PolicyOutcome.Unsupported -> CommandResults.unsupported(command)
            is PolicyOutcome.Failed -> CommandResults.failed(command, outcome.reason)
            // Not a failure, as in config.apply: skipped on purpose for now (e.g. Wi-Fi radio Off on the only network).
            is PolicyOutcome.Deferred -> CommandResults.done(command, ConfigOutcome.deferred(outcome.reason))
        }

    companion object {
        const val TYPE = "policy.apply"
    }
}
