package com.mdmesh.core.command

import com.mdmesh.core.command.handlers.PolicyApplyHandler
import com.mdmesh.core.command.handlers.AppInstallHandler
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.DeviceAction
import kotlinx.coroutines.CancellationException

/**
 * Routes a [CommandEnvelope] to the [CommandHandler] registered for its `type`.
 *
 * Core compatibility guarantees (see `proto/VERSIONING.md`):
 *  - **Unknown type -> `unsupported`.** This is how an old agent tells a new server
 *    it doesn't know a command, instead of crashing.
 *  - **Expired -> `expired`.** Commands past their TTL are dropped politely.
 *  - **Thrown error -> `failed`.** A handler exception never escapes the loop. Cancellation does:
 *    the command is not reported and not counted as run.
 *
 * Idempotency: the dispatcher dedupes by `commandId` for this process's lifetime, so a command
 * fetched twice (e.g. a push wake and the reconcile floor racing within the delivered->done
 * window) runs its handler exactly once; the duplicate returns `done` without re-running.
 *
 * Wiping: once a wipe is accepted ([wiping], the per-boot `FactoryResetWipeHold`), only
 * [RUN_WHILE_WIPING] runs until the device reboots or the hold ends; the rest is reported `expired`
 * (not run), not `failed` (#222). `config.apply` and `policy.apply` run: the factory reset policy
 * defers Block itself while the hold lasts, and the document is kept as the newest delivered one
 * (saved or not), so the re-apply at the hold's end puts it in force (an Allow sent meanwhile isn't
 * lost). A Block sent by `policy.apply` meanwhile is reported deferred and is not re-applied at the
 * hold's end: a `policy.apply` lasts only until the next `config.apply`, and that re-apply is one.
 * Another `device.wipe` runs: a lost device is always wiped.
 */
class CommandDispatcher(
    handlers: List<CommandHandler>,
    private val nowEpochSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    private val wiping: () -> Boolean = { false },
) {

    private val handlersByType: Map<String, CommandHandler> = handlers.associateBy { it.type }
    private val executed: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    suspend fun dispatch(command: CommandEnvelope): CommandResult {
        if (isExpired(command)) {
            return CommandResults.expired(command, "command past ttl")
        }
        if (command.type !in RUN_WHILE_WIPING && wiping()) {
            return CommandResults.expired(command, NOT_RUN_WIPING)
        }

        // Run each command id at most once per process (defence over server delivered-marking).
        if (!executed.add(command.commandId)) {
            return CommandResults.done(command, "duplicate ignored")
        }

        val handler = handlersByType[command.type]
            ?: return CommandResults.unsupported(command, "unknown command type: ${command.type}")

        return runCatching { handler.handle(command) }.getOrElse {
            if (it is CancellationException) {
                // Cut off (a stopped check-in): no result to report, and a re-fetch runs it rather than ignoring it.
                executed.remove(command.commandId)
                throw it
            }
            CommandResults.failed(command, it.message ?: "handler threw")
        }
    }

    /**
     * Dispatches a server batch serially; adjacent app installs may overlap only download of the following APK.
     *
     * [onResult] runs before the following command starts. The coordinator uses that boundary to persist a terminal
     * result immediately: an agent update or cancellation during the following command must not lose earlier work.
     */
    // Preserve dispatch(): a handler bug is a failed command, not a crashed loop.
    @Suppress("TooGenericExceptionCaught")
    suspend fun dispatchBatch(
        commands: List<CommandEnvelope>,
        onResult: suspend (CommandResult) -> Unit = {},
    ): List<CommandResult> {
        val results = ArrayList<CommandResult>(commands.size)
        try {
            commands.forEachIndexed { index, command ->
                val handler = handlersByType[command.type]
                val result = if (handler is AppInstallHandler && command.type == handler.type) {
                // Let normal dispatch retain expiry/wipe/dedupe behaviour; only the actual install path gets a hint.
                if (isExpired(command) || (command.type !in RUN_WHILE_WIPING && wiping())) dispatch(command)
                else if (!executed.add(command.commandId)) CommandResults.done(command, "duplicate ignored")
                else try {
                    handler.handleWithPrefetch(command, prefetchCandidate(commands.getOrNull(index + 1)))
                } catch (error: CancellationException) {
                    // Same contract as [dispatch]: an interrupted install is not terminal and may run on re-fetch.
                    executed.remove(command.commandId)
                    throw error
                } catch (error: Throwable) {
                    CommandResults.failed(command, error.message ?: "handler threw")
                }
                } else {
                    dispatch(command)
                }
                onResult(result)
                results += result
            }
        } finally {
            handlersByType.values.filterIsInstance<AppInstallHandler>().forEach { it.discardPrefetch() }
        }
        return results
    }

    private fun isExpired(command: CommandEnvelope): Boolean {
        val ttl = command.ttlSeconds ?: return false
        if (ttl <= 0) return false
        val issuedAtEpoch = runCatching {
            java.time.Instant.parse(command.issuedAt).epochSecond
        }.getOrNull() ?: return false
        return nowEpochSeconds() - issuedAtEpoch > ttl
    }

    /** A staged APK must still be a command the following dispatch would be allowed to run. */
    private fun prefetchCandidate(command: CommandEnvelope?): CommandEnvelope? = command?.takeIf {
        it.type == AppInstallHandler.TYPE && !isExpired(it) &&
            (it.type in RUN_WHILE_WIPING || !wiping()) && it.commandId !in executed
    }

    companion object {
        const val NOT_RUN_WIPING = "not run: a factory reset is under way"
        val RUN_WHILE_WIPING = setOf(DeviceAction.WIPE, DeviceAction.CONFIG_APPLY, PolicyApplyHandler.TYPE)
    }
}
