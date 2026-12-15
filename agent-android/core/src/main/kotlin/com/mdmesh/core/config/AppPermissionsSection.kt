package com.mdmesh.core.config

import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.policy.AppPermissionOutcome
import com.mdmesh.policy.AppRuntimePermissions
import com.mdmesh.policy.PermissionGrantLock
import com.mdmesh.proto.ConfigAppPermissions
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome

/**
 * Per-app runtime permission rules, one outcome key per pair (`appPermissions.<package>.<permission>`). An omitted
 * section (an older server) leaves every rule alone; an explicit empty one releases them. The record is
 * [ConfigStateStore.activeAppPermissions], which the kiosk guard also reads.
 *
 * @param grantLock shared with the kiosk guard, the other writer of grant states ([PermissionGrantLock]).
 * @param installs the apps this check-in installs: a rule for one not installed yet is [INSTALL_PENDING], not failed.
 */
class AppPermissionsSection(
    private val store: ConfigStateStore,
    private val appPermissions: AppRuntimePermissions,
    private val grantLock: PermissionGrantLock,
    private val installs: PendingInstalls,
) : KeyedSection<AppPermissionsSection.Rule>(NAME) {
    data class Rule(val packageName: String, val permission: String, val state: String)

    override fun entries(doc: ConfigApplyPayload): Map<String, Rule>? = doc.appPermissions?.let(::rulesOf)

    /** A state this agent doesn't know (a newer server's) is unsupported, never applied as something else. */
    override fun set(key: String, entry: Rule): String =
        if (entry.state != AppRuntimePermissions.GRANT && entry.state != AppRuntimePermissions.DENY) {
            ConfigOutcome.UNSUPPORTED
        } else {
            val outcome = grantLock.withLock { appPermissions.set(entry.packageName, entry.permission, entry.state) }
            val onItsWay = outcome == AppPermissionOutcome.NotInstalled && entry.packageName in installs
            if (onItsWay) INSTALL_PENDING else outcomeOf(outcome)
        }

    /** A rule's release to default, under the same lock as its write ([releasing]). */
    override fun release(key: String, entry: Rule?): String? = entry?.let {
        outcomeOf(appPermissions.release(it.packageName, it.permission))
    }

    /** The release and the record write under one hold of the lock the kiosk guard reads the record under. */
    override fun <T> releasing(block: () -> T): T = grantLock.withLock(block)

    override fun entryOf(key: String): Rule? {
        val parts = key.removePrefix("$name.").split(".android.permission.", limit = 2)
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) return null
        return Rule(parts[0], "android.permission.${parts[1]}", AppRuntimePermissions.DEFAULT)
    }

    override fun packageOf(key: String, entry: Rule): String = entry.packageName
    override fun record(): Map<String, Rule> = rulesOf(store.activeAppPermissions)

    override fun saveRecord(record: Map<String, Rule>) {
        store.activeAppPermissions = record.values.groupBy { it.packageName }.map { (packageName, rules) ->
            ConfigAppPermissions(packageName, rules.associate { it.permission to it.state })
        }
    }

    private fun rulesOf(entries: List<ConfigAppPermissions>): Map<String, Rule> =
        entries.flatMap { entry ->
            entry.permissions.map { (permission, state) ->
                "$name.${entry.packageName}.$permission" to Rule(entry.packageName, permission, state)
            }
        }.toMap()

    private fun outcomeOf(outcome: AppPermissionOutcome): String = when (outcome) {
        AppPermissionOutcome.Applied -> ConfigOutcome.APPLIED
        AppPermissionOutcome.Unsupported -> ConfigOutcome.UNSUPPORTED
        AppPermissionOutcome.NotRequested -> "not-requested"
        AppPermissionOutcome.NotInstalled -> ConfigOutcome.failed("app not installed")
        AppPermissionOutcome.Hidden -> ConfigOutcome.deferred("app is hidden")
        is AppPermissionOutcome.Failed -> ConfigOutcome.failed(outcome.reason)
    }

    companion object {
        const val NAME = "appPermissions"

        /**
         * The document is reported stale until applied again: at the end of the batch (CheckInCoordinator), or else by
         * the server's re-send.
         */
        val INSTALL_PENDING = ConfigOutcome.deferred("install pending")
    }
}
