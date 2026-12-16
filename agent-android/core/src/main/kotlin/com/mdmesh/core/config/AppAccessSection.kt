package com.mdmesh.core.config

import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.policy.AppAccess
import com.mdmesh.proto.ConfigAppAccess
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome

/**
 * Hides or suspends apps by package name (`appAccess.<package>`). An absent or empty section means nothing is managed:
 * what this section hid or suspended is lifted, and nothing else.
 *
 * What it did is kept in [ConfigStateStore.appAccessRecord], as entries `hidden <package>` and `suspended <package>`.
 * An entry is saved before the device write, so a write that was cut short is lifted later, and removed only after the
 * restriction was lifted (or the app is gone, when the request to Android is withdrawn as well). An app that was
 * already hidden, or that enrollment still has to hide, gets no entry: it is applied, but never shown again by this
 * section.
 *
 * Never hidden or suspended: what [protectedApps] names for the apps in the document, reported as `deferred: kept:`
 * and tried again at the next trigger, so an app of the active kiosk is hidden again when the kiosk ends.
 *
 * @param protectedApps the apps among those asked that must stay available, with the reason. Asked once per pass.
 * @param hiddenElsewhere whether something else is about to hide the app (the enrollment hide still running).
 * @param installs the apps this check-in installs: a rule for one not installed yet is
 *   [AppPermissionsSection.INSTALL_PENDING].
 */
// Every hook is one small question the section answers, as in KeyedSection.
@Suppress("TooManyFunctions")
class AppAccessSection(
    private val store: ConfigStateStore,
    private val access: AppAccess,
    private val protectedApps: (Set<String>) -> Map<String, String>,
    private val hiddenElsewhere: (String) -> Boolean,
    private val installs: PendingInstalls,
) : KeyedSection<ConfigAppAccess>(NAME) {
    /** The protection check of the pass in progress; a failed one fails each rule instead of hiding unchecked. */
    private var protection: Result<Map<String, String>>? = null

    override fun entries(doc: ConfigApplyPayload): Map<String, ConfigAppAccess> =
        doc.appAccess.orEmpty().associateBy { "$name.${it.packageName}" }

    override fun packageOf(key: String, entry: ConfigAppAccess): String = entry.packageName

    override fun record(): Map<String, ConfigAppAccess> = store.appAccessRecord.mapNotNull(::parse)
        .associate { (state, pkg) -> "$name.$pkg" to ConfigAppAccess(pkg, state) }

    // The calls are serialized by ConfigApplier's lock, so the field is never shared.
    override fun apply(run: SectionRun) = checked(run.doc) { super.apply(run) }

    override fun applyKeys(doc: ConfigApplyPayload, keys: Set<String>): Map<String, String> =
        checked(doc) { super.applyKeys(doc, keys) }

    private inline fun <T> checked(doc: ConfigApplyPayload, block: () -> T): T {
        val asked = doc.appAccess.orEmpty().map { it.packageName }.toSet()
        // The whole set, as the last-launcher rule needs it, even when only some of the rules are set now.
        protection = if (asked.isEmpty() || !access.supported) null else runCatching { protectedApps(asked) }
        try {
            return block()
        } finally {
            protection = null
        }
    }

    @Suppress("ReturnCount") // The checks of the design, in order; each one ends the rule.
    override fun set(key: String, entry: ConfigAppAccess): String {
        val pkg = entry.packageName
        val state = entry.state
        if (!access.supported || (state != ConfigAppAccess.HIDDEN && state != ConfigAppAccess.SUSPENDED)) {
            return ConfigOutcome.UNSUPPORTED
        }
        if (!access.installed(pkg)) {
            forget(pkg, recorded(pkg))
            return if (pkg in installs) AppPermissionsSection.INSTALL_PENDING else ConfigOutcome.NOT_INSTALLED
        }
        val kept = (protection ?: error("app access rules set without their protection check")).getOrThrow()[pkg]
        if (kept != null) {
            lift(pkg)
            return ConfigOutcome.deferred("kept: $kept")
        }
        val liftedOther = recorded(pkg).any { it != state } && lift(pkg, except = state)
        // Hidden already: by this section, or by something else, which then stays in charge of it (no entry).
        if (state == ConfigAppAccess.HIDDEN && access.isHidden(pkg)) return ConfigOutcome.APPLIED
        return restrict(pkg, state, liftedOther)
    }

    /** Records the restriction, then asks Android for it; a refusal is withdrawn and reported. */
    private fun restrict(pkg: String, state: String, liftedOther: Boolean): String {
        val record = state == ConfigAppAccess.SUSPENDED || !hiddenElsewhere(pkg)
        val recordedBefore = state in recorded(pkg)
        val added = record && !recordedBefore
        if (added && !store.saveAppAccessRecord(store.appAccessRecord + "$state $pkg")) {
            return ConfigOutcome.failed("couldn't save the app access record")
        }
        // Recorded but not hidden: a reinstalled app, for which Android may still hold the old request.
        if (state == ConfigAppAccess.HIDDEN && recordedBefore) withdraw(pkg, state)
        return if (write(state, pkg, on = true)) ConfigOutcome.APPLIED else refused(pkg, state, added, liftedOther)
    }

    private fun refused(pkg: String, state: String, added: Boolean, liftedOther: Boolean): String {
        if (withdraw(pkg, state) && added) drop(pkg, listOf(state))
        val what = if (state == ConfigAppAccess.HIDDEN) "hiding" else "suspending"
        val shown = if (liftedOther) " (it is no longer restricted)" else ""
        return ConfigOutcome.refused("Android doesn't allow $what this app$shown")
    }

    /**
     * Takes back the request for [state]. Android 15 and 16 keep a request on file after a refusal and after an
     * uninstall, and apply it at the next restart. False when the call threw, so the request may still be there: the
     * entry then stays, and the next apply tries again. Never fails the document.
     */
    private fun withdraw(pkg: String, state: String): Boolean =
        runCatching { write(state, pkg, on = false) }.isSuccess // its answer is false for an app that is gone

    /** Withdraws each of [states] and drops the entries that were: the app is gone, so nothing is left to lift. */
    private fun forget(pkg: String, states: List<String>) = drop(pkg, states.filter { withdraw(pkg, it) })

    /** Lifts what this section did to the app, once the document no longer asks for it. Null: nothing to report. */
    override fun release(key: String, entry: ConfigAppAccess?): String? {
        if (!access.supported) return null
        lift(key.removePrefix("$name."))
        return null
    }

    /**
     * Lifts the recorded restrictions of [pkg] (but not [except]), dropping each entry once lifted, or at once when the
     * app is gone. False when Android refused one: its entry stays, and the next apply or boot tries again.
     */
    private fun lift(pkg: String, except: String? = null): Boolean {
        val states = recorded(pkg).filter { it != except }
        if (!access.installed(pkg)) {
            forget(pkg, states)
            return true
        }
        val lifted = states.filter { write(it, pkg, on = false) }
        drop(pkg, lifted)
        return lifted.size == states.size
    }

    private fun write(state: String, pkg: String, on: Boolean): Boolean =
        if (state == ConfigAppAccess.HIDDEN) access.setHidden(pkg, on) else access.setSuspended(pkg, on)

    private fun recorded(pkg: String): List<String> =
        store.appAccessRecord.mapNotNull(::parse).filter { it.second == pkg }.map { it.first }

    /** Removes [states]' entries of [pkg]; a failed save leaves a harmless entry, lifted again later. */
    private fun drop(pkg: String, states: List<String>) {
        if (states.isNotEmpty()) store.saveAppAccessRecord(store.appAccessRecord - states.map { "$it $pkg" }.toSet())
    }

    companion object {
        const val NAME = "appAccess"

        /** The packages with an entry in the record. */
        fun recordedPackages(store: ConfigStateStore): Set<String> =
            store.appAccessRecord.mapNotNull(::parse).map { it.second }.toSet()

        private fun parse(entry: String): Pair<String, String>? =
            entry.substringBefore(' ').takeIf { ' ' in entry }?.let { it to entry.substringAfter(' ') }
    }
}
