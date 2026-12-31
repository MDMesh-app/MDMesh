package com.mdmesh.core.config

import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.schedule.CheckInScheduleStore
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.policy.AppRuntimePermissions
import com.mdmesh.policy.PermissionGrantLock
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.organization.OrganizationControl
import com.mdmesh.policy.organization.UnsupportedOrganizationControl
import com.mdmesh.policy.password.PasswordPolicyControl
import com.mdmesh.policy.password.UnsupportedPasswordPolicyControl
import com.mdmesh.policy.privatedns.PrivateDnsControl
import com.mdmesh.policy.privatedns.UnsupportedPrivateDnsControl
import com.mdmesh.policy.systemsettings.SystemSettingsControl
import com.mdmesh.policy.systemsettings.UnsupportedSystemSettingsControl
import com.mdmesh.policy.systemupdate.SystemUpdateControl
import com.mdmesh.policy.systemupdate.UnsupportedSystemUpdateControl
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/** One document being applied, as a section sees it (`ConfigApplier.applyLocked`'s parameters and outcomes so far). */
class SectionRun(
    val doc: ConfigApplyPayload,
    val previous: List<ConfigApplyPayload>,
    val unreleased: Set<String>,
    val outcomes: MutableMap<String, String>,
) {
    /** The keys a section tried to release in this run, whether the release worked or not. */
    val released = mutableSetOf<String>()
}

/**
 * A section of the desired-state document that [ConfigApplier] applies after the toggles, the kiosk and Safe Mode,
 * written once: set what the document asks, lift what an earlier one set and this one doesn't, report both.
 * (Not the console's plugin `ConfigSection`.)
 */
interface ConfigSection {
    /** The document field, and the root of the section's outcome keys. */
    val name: String
    fun owns(key: String): Boolean = key == name || key.startsWith("$name.")
    /** Whether [doc] manages [key]. A failed key it doesn't manage is released again with the next document. */
    fun manages(doc: ConfigApplyPayload, key: String): Boolean
    fun apply(run: SectionRun)
    /** Whether [doc] has a rule for the app [pkg]. Pure: no write, no store read. */
    fun names(doc: ConfigApplyPayload, pkg: String): Boolean = false
    /**
     * Sets [doc]'s rules for the app [pkg] only, after its install, as outcome keys to outcomes. Releases nothing and
     * records nothing: the other apps' rules are untouched. Called only when [names] is true.
     */
    fun applyPackage(doc: ConfigApplyPayload, pkg: String): Map<String, String> = emptyMap()
    /** Sets [doc]'s entries for [keys] only, as [applyPackage] does; keys it doesn't own are skipped. */
    fun applyKeys(doc: ConfigApplyPayload, keys: Set<String>): Map<String, String> = emptyMap()
}

/**
 * A section made of entries, one outcome key each. [apply] sets every entry the document has, then releases every
 * entry a previous document, the [record] or a failed release had and this document doesn't. A released entry leaves
 * the record at once ([releasing]). Only a failed release is reported: it stays in `unreleased` and in the record, so
 * the next document retries it.
 */
// Every hook is one small question a section answers; together they are the whole contract.
@Suppress("TooManyFunctions")
abstract class KeyedSection<E : Any>(final override val name: String) : ConfigSection {
    /** The document's entries by outcome key. Null leaves the section alone: nothing set, nothing released. */
    abstract fun entries(doc: ConfigApplyPayload): Map<String, E>?
    /** Sets one entry. The section decides what a value it doesn't know is. */
    abstract fun set(key: String, entry: E): String
    /** Lifts one entry, or null when there is nothing to lift. [entry] is null when only its key is known. */
    abstract fun release(key: String, entry: E?): String?
    /** The entry an unreleased [key] stands for, when no document names it any more. */
    open fun entryOf(key: String): E? = null
    open fun packageOf(key: String, entry: E): String? = null
    /** What the section set and may still have to lift, kept across documents. */
    protected open fun record(): Map<String, E> = emptyMap()
    protected open fun saveRecord(record: Map<String, E>) = Unit
    /** Runs one release and the record write after it as one step, for a reader of the record that takes a lock. */
    protected open fun <T> releasing(block: () -> T): T = block()
    override fun manages(doc: ConfigApplyPayload, key: String): Boolean = entries(doc)?.containsKey(key) == true
    override fun names(doc: ConfigApplyPayload, pkg: String): Boolean =
        entries(doc).orEmpty().any { (key, entry) -> packageOf(key, entry) == pkg }

    override fun apply(run: SectionRun) {
        val desired = entries(run.doc) ?: return
        desired.forEach { (key, entry) -> run.outcomes[key] = section(key) { set(key, entry) } }
        val prior = LinkedHashMap<String, E?>(record())
        run.previous.forEach { doc -> entries(doc).orEmpty().forEach { (key, entry) -> prior.putIfAbsent(key, entry) } }
        run.unreleased.filter(::owns).forEach { key -> prior.putIfAbsent(key, entryOf(key)) }
        val releases = prior - desired.keys
        run.released += releases.keys
        val kept = LinkedHashMap<String, E>(desired)
        releases.forEach { (key, entry) -> if (entry != null) kept[key] = entry }
        releases.forEach { (key, entry) ->
            releasing {
                val failed = section(key) { release(key, entry) }?.takeIf(ConfigOutcome::isFailed)
                if (failed != null) run.outcomes[key] = failed else if (kept.remove(key) != null) saveRecord(kept)
            }
        }
        saveRecord(kept)
    }

    override fun applyPackage(doc: ConfigApplyPayload, pkg: String): Map<String, String> =
        applyKeys(doc, entries(doc).orEmpty().filter { (key, entry) -> packageOf(key, entry) == pkg }.keys)

    override fun applyKeys(doc: ConfigApplyPayload, keys: Set<String>): Map<String, String> =
        entries(doc).orEmpty().filterKeys { it in keys }.mapValues { (key, entry) -> section(key) { set(key, entry) } }
}

/** A section with one value, keyed by its name. Absent from the document = not managed: lift only what was set. */
abstract class ValueSection<T : Any>(name: String) : KeyedSection<T>(name) {
    abstract fun desired(doc: ConfigApplyPayload): T?
    abstract fun set(value: T): PolicyOutcome
    /** Lifts what [set] set, once a document no longer has it. Null (the default) = nothing to lift. */
    open fun release(): PolicyOutcome? = null
    final override fun entries(doc: ConfigApplyPayload): Map<String, T> =
        desired(doc)?.let { mapOf(name to it) } ?: emptyMap()
    final override fun set(key: String, entry: T): String = toOutcome(set(entry))
    final override fun release(key: String, entry: T?): String? = release()?.let(::toOutcome)
}

/** The one list and order: the app and the tests both build it here. */
@Suppress("LongParameterList")
fun standardSections(
    setLocationMode: (String) -> Unit,
    setPowerMode: (String) -> Unit,
    store: ConfigStateStore,
    appPermissions: AppRuntimePermissions,
    grantLock: PermissionGrantLock,
    installs: PendingInstalls,
    systemUpdate: SystemUpdateControl = UnsupportedSystemUpdateControl,
    organization: OrganizationControl = UnsupportedOrganizationControl,
    systemSettings: SystemSettingsControl = UnsupportedSystemSettingsControl,
    passwordPolicy: PasswordPolicyControl = UnsupportedPasswordPolicyControl,
    privateDns: PrivateDnsControl = UnsupportedPrivateDnsControl,
    checkInSchedule: CheckInScheduleStore = CheckInScheduleStore.inMemory(),
): List<ConfigSection> = listOf(
    LocationSection(setLocationMode),
    ConnectivitySection(setPowerMode),
    AppPermissionsSection(store, appPermissions, grantLock, installs),
    SystemUpdateSection(systemUpdate),
    OrganizationSection(organization),
    SystemSettingsSection(systemSettings, onTimeZoneApplied = checkInSchedule::notifyEnvironmentChanged),
    PasswordPolicySection(passwordPolicy),
    PrivateDnsSection(privateDns),
    CheckInScheduleSection(checkInSchedule),
)

/**
 * Runs one section of the document. One that throws (a storage error in the kiosk state, a policy's own bug) is
 * that section's failure, reported and retried with the re-sent document; the sections after it still apply and
 * the result still reaches the server. Thrown out instead, it ended the document midway, after it was recorded
 * as delivered (#220). Its own timeout is its failure too ([rethrowCancellation]).
 */
// T is String or String?: a failed outcome is either. Exceptions only: an Error (out of memory) is not a section's.
@Suppress("UNCHECKED_CAST", "TooGenericExceptionCaught")
internal inline fun <T : String?> section(what: String, apply: () -> T): T = try {
    apply()
} catch (e: Exception) {
    rethrowCancellation(e)
    ConfigOutcome.failed(e.message ?: "$what threw ${e.javaClass.simpleName}") as T
}

/**
 * A section's `withTimeout` that expires is that section's failure: thrown on, it would end the document midway.
 * It can only be the section's own, since the caller's cancellation doesn't reach a body under the configuration
 * lock. Any other cancellation propagates.
 */
internal fun rethrowCancellation(e: Exception) {
    if (e is CancellationException && e !is TimeoutCancellationException) throw e
}

internal fun toOutcome(o: PolicyOutcome?): String = when (o) {
    null, PolicyOutcome.Unsupported -> ConfigOutcome.UNSUPPORTED
    PolicyOutcome.Applied -> ConfigOutcome.APPLIED
    is PolicyOutcome.Failed -> ConfigOutcome.failed(o.reason)
    is PolicyOutcome.Deferred -> ConfigOutcome.deferred(o.reason)
}
