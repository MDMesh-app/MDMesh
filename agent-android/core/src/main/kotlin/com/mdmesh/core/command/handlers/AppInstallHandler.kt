package com.mdmesh.core.command.handlers

import com.mdmesh.core.command.CommandHandler
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.command.CommandResults
import com.mdmesh.core.install.ApkPart
import com.mdmesh.core.install.InstallManager
import com.mdmesh.core.install.InstallOutcome
import com.mdmesh.core.install.InstallRequest
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.ProtocolJson
import kotlinx.serialization.Serializable

/**
 * `app.install` — silently install (or upgrade) an app as Device Owner. Payload:
 * `{ url, packageName, versionCode?, sha256?, runAfterInstall?, parts? }`. A `parts` list (`[{url, sha256?}]`)
 * installs a split-APK bundle (base + splits) in one session; without it the single `url`/`localPath` is used.
 * A hex `sha256` that is present is always verified; it is required only while the server says it sends one with
 * every install ([com.mdmesh.core.install.InstallIntegrityPolicy]). Version gating, downgrade-blocking and the
 * install itself are delegated to [InstallManager].
 *
 * @param afterInstall called with the package after a successful install or update, before the result is reported:
 *   the configuration's permission rules for it are applied then (ConfigApplier.applyAfterInstall). Its failure never
 *   fails the install.
 */
class AppInstallHandler(
    private val installManager: InstallManager,
    private val afterInstall: suspend (packageName: String) -> Unit = {},
) : CommandHandler {

    override val type: String = TYPE

    @Serializable
    private data class PartPayload(
        val url: String? = null,
        val localPath: String? = null,
        val sha256: String? = null,
    )

    @Serializable
    private data class Payload(
        val url: String? = null,
        val localPath: String? = null,
        val packageName: String,
        val versionCode: Long? = null,
        val sha256: String? = null,
        val runAfterInstall: Boolean = false,
        val parts: List<PartPayload> = emptyList(),
    )

    override suspend fun handle(command: CommandEnvelope): CommandResult = handleWithPrefetch(command, null)

    /** Installs [command] while staging the immediately following compatible app command, if any. */
    suspend fun handleWithPrefetch(command: CommandEnvelope, next: CommandEnvelope?): CommandResult {
        val request = request(command).getOrElse {
            val detail = if (command.payload == null) "app.install requires a payload" else "bad payload: ${it.message}"
            return CommandResults.failed(command, detail)
        }
        val nextRequest = next?.takeIf { it.type == type }?.let { request(it).getOrNull() }
        val outcome = installManager.install(request, nextRequest)
        return result(command, request.packageName, outcome)
    }

    fun discardPrefetch() = installManager.discardPrefetch()

    private fun request(command: CommandEnvelope): Result<InstallRequest> = runCatching {
        val payload = requireNotNull(command.payload) { "app.install requires a payload" }
        val p =
            ProtocolJson.json.decodeFromJsonElement(Payload.serializer(), payload)
        InstallRequest(
            url = p.url, localPath = p.localPath, packageName = p.packageName, versionCode = p.versionCode,
            sha256 = p.sha256, runAfterInstall = p.runAfterInstall,
            parts = p.parts.map { ApkPart(url = it.url, localPath = it.localPath, sha256 = it.sha256) },
        )
    }

    private suspend fun result(command: CommandEnvelope, packageName: String, outcome: InstallOutcome): CommandResult {
        return when (outcome) {
            InstallOutcome.Success -> {
                // The install succeeded whatever the follow-up does; the server's re-send applies the rules later.
                runCatching { afterInstall(packageName) }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                CommandResults.done(command)
            }
            is InstallOutcome.Skipped -> CommandResults.done(command, "skipped: ${outcome.reason}")
            is InstallOutcome.Failure -> CommandResults.failed(command, outcome.reason)
        }
    }

    companion object {
        const val TYPE = "app.install"

        /**
         * The agent's after-install steps: [rules] (the configuration's permission rules for the app), then the kiosk
         * guard, so a kiosk app installed while in kiosk is protected now; each runs whatever the other does.
         */
        fun afterInstall(rules: suspend (packageName: String) -> Unit, kiosk: KioskApplier): suspend (String) -> Unit =
            each(rules, { kiosk.reconcileGuard() })

        /**
         * [steps] as one [afterInstall], each run whatever the one before did (a step that throws is logged and the
         * next still runs): the permission rules failing must never skip protecting a kiosk app, or the reverse.
         */
        fun each(vararg steps: suspend (packageName: String) -> Unit): suspend (String) -> Unit = { pkg ->
            steps.forEach { step ->
                runCatching { step(pkg) }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    runCatching { android.util.Log.w("AppInstallHandler", "after-install step failed", it) }
                }
            }
        }
    }
}
