package com.mdmesh.core.command.handlers

import android.util.Log
import com.mdmesh.core.command.CommandHandler
import com.mdmesh.core.command.CommandResults
import com.mdmesh.core.install.InstallManager
import com.mdmesh.core.install.InstallOutcome
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.UserRestrictions
import com.mdmesh.policy.uninstallapps.UninstallAppsHold
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.ProtocolJson
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * `app.uninstall` — silently uninstall a package as Device Owner. Payload: `{ packageName }`.
 *
 * An app of the kiosk the device is in can't be uninstalled ([inKiosk]: the kiosk guard blocks it); the admin takes
 * it out of the kiosk first, which lifts the block.
 *
 * When `uninstallApps: false` (`DISALLOW_UNINSTALL_APPS`) is active, this handler temporarily lifts the restriction
 * behind a persisted [UninstallAppsHold] before calling [InstallManager.uninstall], and restores it cleanly afterward.
 * `ConfigApplier.mutex` ([exclusive]) is held ONLY for the brief lift/restore steps — NEVER across
 * [InstallManager.uninstall].
 */
@Suppress("LongParameterList")
class AppUninstallHandler(
    private val uninstall: suspend (packageName: String) -> InstallOutcome,
    private val inKiosk: (packageName: String) -> Boolean = { false },
    private val hold: UninstallAppsHold = UninstallAppsHold(),
    private val restrictions: RestrictionAccess? = null,
    private val configuredUninstallApps: () -> Boolean? = { null },
    private val markConfigStale: () -> Unit = {},
    private val exclusive: suspend (suspend () -> Unit) -> Unit = { it() },
) : CommandHandler {

    @Suppress("LongParameterList")
    constructor(
        installManager: InstallManager,
        inKiosk: (packageName: String) -> Boolean = { false },
        hold: UninstallAppsHold = UninstallAppsHold(),
        restrictions: RestrictionAccess? = null,
        configuredUninstallApps: () -> Boolean? = { null },
        markConfigStale: () -> Unit = {},
        exclusive: suspend (suspend () -> Unit) -> Unit = { it() },
    ) : this(
        installManager::uninstall,
        inKiosk,
        hold,
        restrictions,
        configuredUninstallApps,
        markConfigStale,
        exclusive,
    )

    override val type: String = "app.uninstall"

    @Serializable
    private data class Payload(val packageName: String)

    override suspend fun handle(command: CommandEnvelope): CommandResult {
        val payload = command.payload
            ?: return CommandResults.failed(command, "app.uninstall requires a payload")
        val p = runCatching {
            ProtocolJson.json.decodeFromJsonElement(Payload.serializer(), payload)
        }.getOrElse { return CommandResults.failed(command, "bad payload: ${it.message}") }

        if (inKiosk(p.packageName)) return CommandResults.failed(command, IN_KIOSK)
        return executeUninstall(command, p.packageName)
    }

    private suspend fun executeUninstall(command: CommandEnvelope, packageName: String): CommandResult {
        var held = false
        val activeRestrictions = restrictions?.takeIf { runCatching { it.isDeviceOwner() }.getOrDefault(false) }
        if (activeRestrictions != null) {
            val liftFailure = acquireHoldAndLift(activeRestrictions)
            if (liftFailure != null) {
                return CommandResults.failed(command, liftFailure)
            }
            held = true
        }

        // ConfigApplier.mutex is NOT held across installManager.uninstall(pkg).
        val outcome = try {
            uninstall(packageName)
        } finally {
            if (held && activeRestrictions != null) {
                withContext(NonCancellable) {
                    releaseHoldAndRestore(activeRestrictions)
                }
            }
        }

        return when (outcome) {
            InstallOutcome.Success -> CommandResults.done(command)
            is InstallOutcome.Skipped -> CommandResults.done(command, "skipped: ${outcome.reason}")
            is InstallOutcome.Failure -> CommandResults.failed(command, outcome.reason)
        }
    }

    private suspend fun acquireHoldAndLift(activeRestrictions: RestrictionAccess): String? {
        var failure: String? = null
        exclusive {
            val wasBlocked = runCatching {
                activeRestrictions.holdsRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS)
            }.getOrDefault(false)
            hold.hold(wasBlocked)
            if (wasBlocked) {
                runCatching {
                    activeRestrictions.clearRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS)
                }.onFailure { e ->
                    hold.release()
                    failure = "could not temporarily lift DISALLOW_UNINSTALL_APPS: ${e.message}"
                }
            }
        }
        return failure
    }

    private suspend fun releaseHoldAndRestore(activeRestrictions: RestrictionAccess) {
        exclusive {
            val release = hold.release()
            if (!release.ended) return@exclusive
            val configured = configuredUninstallApps()
            val shouldBlock = configured == false || (configured == null && release.wasBlocked)
            var restoreFailed = false
            if (shouldBlock) {
                runCatching {
                    activeRestrictions.addRestriction(UserRestrictions.DISALLOW_UNINSTALL_APPS)
                }.onFailure { e ->
                    restoreFailed = true
                    Log.w(TAG, "failed to restore DISALLOW_UNINSTALL_APPS after uninstall", e)
                }
            }
            if (configured == false && (release.wasDeferred || restoreFailed)) {
                runCatching(markConfigStale)
            }
        }
    }

    companion object {
        private const val TAG = "AppUninstallHandler"
        const val IN_KIOSK = "This app is part of the device's kiosk. Take it out of the kiosk first."
    }
}
