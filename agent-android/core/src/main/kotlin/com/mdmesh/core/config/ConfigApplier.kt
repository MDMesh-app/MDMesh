package com.mdmesh.core.config

import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.UserSetup
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.store.configuredKiosk
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.ResolvedToggles
import com.mdmesh.policy.factoryreset.FactoryResetPolicy
import com.mdmesh.policy.privatedns.PrivateDnsControl
import com.mdmesh.policy.safeboot.SafeBootPolicy
import com.mdmesh.policy.unknownsources.InstallUnknownSourcesPolicy
import com.mdmesh.policy.wifi.ScheduleSelfHealContext
import com.mdmesh.policy.wifi.WifiRadioPolicy
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigApplyResult
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Converges the device to a desired-state document. Each present section is applied through the code that
 * already serves the imperative commands (toggle strategies, [KioskApplier], the [sections]), so `config.apply` adds
 * no new device behavior — only orchestration and reporting.
 *
 * Idempotent: applying the same document twice is a no-op at the OS level. The document is persisted (and its
 * revision reported to the server) only when no section failed; `unsupported` is final and `deferred` (1.4) is
 * deliberate, so neither blocks.
 *
 * Serialized: a boot re-apply ([reapplyPersisted]) and a freshly delivered `config.apply` never interleave —
 * otherwise an older persisted document could finish last and overwrite the newer one. Each runs to the end once it
 * holds the lock, even when its caller is cancelled ([locked]), so a section must not wait without bound: one that
 * waits on something outside (a download, a person) bounds the wait with `withTimeout`, and a timeout is that
 * section's failure ([section]).
 *
 * @param toggles the toggle policies supported right now (`CapabilityRegistry.togglePolicies`), read once per
 *   operation and never kept: Device-Owner status flips to true partway through QR provisioning, after this
 *   singleton may have been built (#76). A key whose check threw ([ResolvedToggles.errors]) is reported failed,
 *   never unsupported, so the document is not saved and the server re-sends it; it is never applied or released.
 * @param sections the sections after Safe Mode, in order ([standardSections]).
 * @param userSetup the setup wizard, which a configuration's kiosk waits for ([UserSetup]). The default is for tests.
 */
/**
 * Schedules or cancels the periodic 30-minute Private DNS retry while `privateDns` is deferred with
 * `host_not_serving`, and nudges a check-in once a deferred retry converges so the server clears `in_sync_deferred`.
 */
interface PrivateDnsRetryScheduler {
    fun schedule()
    fun cancel()
    fun onRecovered()

    companion object {
        val NoOp: PrivateDnsRetryScheduler = object : PrivateDnsRetryScheduler {
            override fun schedule() = Unit
            override fun cancel() = Unit
            override fun onRecovered() = Unit
        }
    }
}

// Coordinator for independently releasable desired-state sections; each collaborator is one section's device side.
@Suppress("TooManyFunctions")
class ConfigApplier(
    private val toggles: () -> ResolvedToggles,
    private val kiosk: KioskApplier,
    private val store: ConfigStateStore,
    private val sections: List<ConfigSection>,
    private val userSetup: UserSetup = UserSetup.Complete,
    private val privateDnsRetry: PrivateDnsRetryScheduler = PrivateDnsRetryScheduler.NoOp,
) {
    private val mutex = Mutex()

    /**
     * The last delivered document's result while some of its rules wait for an install ([applyWaitingRules]), and the
     * store's [ConfigStateStore.staleMarks] once it was applied.
     */
    private var waiting: Pair<ConfigApplyResult, Long>? = null

    /**
     * Staff can restore the assigned kiosk locally, including offline. Read the current document under the same
     * lock as config.apply so an older button click cannot restore a kiosk a newer configuration disabled.
     * [expected], when given, is the kiosk the person confirmed (its exit, above all): a different one delivered
     * since is refused rather than entered unseen.
     */
    suspend fun returnToConfiguredKiosk(expected: KioskApplyPayload? = null): KioskResult = locked {
        val payload = store.configuredKiosk()
            ?: return@locked KioskResult.Failed("The device configuration does not enable kiosk.")
        if (expected != null && payload != expected) {
            return@locked KioskResult.Failed("The kiosk settings just changed. Check them and try again.")
        }
        kiosk.enter(payload)
    }

    suspend fun apply(doc: ConfigApplyPayload): ConfigApplyResult = locked {
        applyDeliveredLocked(doc).also { r ->
            val waits = AppPermissionsSection.INSTALL_PENDING in r.outcomes.values
            waiting = if (waits) r to store.staleMarks else null
        }
    }

    /**
     * The end of the check-in batch that delivered [revision] (CheckInCoordinator): its rules that waited for the
     * batch's installs are set again, and nothing else, so the commands after it in the batch (a kiosk exit, a policy
     * change) stand. Returns its result with theirs in place of `install pending`, and reports the revision in sync
     * again when nothing failed, nothing still waits and nothing else marked it stale since (a failed wipe, a wipe hold
     * that ended). Null when none waited, or a newer document came since.
     */
    suspend fun applyWaitingRules(revision: String): ConfigApplyResult? = locked {
        val (first, marks) = waiting?.takeIf { it.first.revision == revision } ?: return@locked null
        waiting = null
        val doc = store.delivered?.takeIf { it.revision == revision } ?: return@locked null
        val keys = first.outcomes.filterValues { it == AppPermissionsSection.INSTALL_PENDING }.keys
        val result = ConfigApplyResult(revision, first.outcomes + sections.flatMap { it.applyKeys(doc, keys).toList() })
        val inSync = succeeded(result) && AppPermissionsSection.INSTALL_PENDING !in result.outcomes.values
        if (inSync && store.staleMarks == marks) {
            store.load()?.takeIf { it.revision == revision }?.let(store::save)
        }
        result
    }

    /**
     * Runs [block] with no apply in progress and none able to start. `device.wipe` lifts Factory reset: Block
     * for the wipe; a boot re-apply must not put it back in between (#222).
     * `policy.apply` changes a toggle and reads it back: a re-apply's release must not land in between.
     */
    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }

    /**
     * Runs [block] under the lock. Waiting for a held lock can be cancelled; the body, once started, cannot. A document
     * cut off midway (a stopped check-in) was recorded as delivered, half applied and never saved. A caller cancelled
     * meanwhile gets the document's result, so its command reports what was applied; the cancellation reaches it at
     * its next suspension point. A free lock is taken without suspending, so a caller cancelled before it calls (the
     * rest of a cancelled check-in's batch) still applies the whole document: on purpose, no `ensureActive()`.
     */
    private suspend fun <T> locked(block: suspend () -> T): T =
        mutex.withLock { withContext(NonCancellable) { block() } }

    private suspend fun applyDeliveredLocked(doc: ConfigApplyPayload): ConfigApplyResult {
        // What came before: the last saved document, and the last delivered one if a failed section kept it unsaved.
        val previous = listOfNotNull(store.load(), store.delivered)
        val policies = toggles()
        endWifiRadioHold(doc.revision, policies)
        store.delivered = doc
        val result = applyLocked(doc, policies, previous, store.unreleased)
        // A release or kiosk exit that failed is retried with the next document, whatever that one says.
        store.unreleased = result.outcomes.filter { (k, o) -> ConfigOutcome.isFailed(o) && !manages(doc, k) }.keys
        return result
    }

    /**
     * `app.install` just installed or updated [packageName]: apply the configuration's rules for it now.
     * The server queues `config.apply` before the configuration's `app.install`s, so a new app's rules first fail as
     * not installed; without this they would wait for the server's re-send, an hour later, while the app ran without
     * them. An update may also request a configured permission the old version didn't.
     *
     * A delivered document that is not saved yet is applied whole, exactly as the server's re-send would, so it is
     * saved (and reported in sync) when nothing else fails. The saved one gets only this app's rules again; if one
     * fails, the revision is marked stale so the server re-sends the document. Null when no rule names the app.
     */
    suspend fun applyAfterInstall(packageName: String): ConfigApplyResult? = locked {
        val doc = store.delivered ?: store.load() ?: return@locked null
        val naming = sections.filter { it.names(doc, packageName) }
        if (naming.isEmpty()) return@locked null
        // Against the saved document, not revision(): a stale mark (a wipe, storage recovery, the Wi-Fi self-heal) must
        // not cut an unsaved newer document down to this app's rules.
        if (doc.revision != store.load()?.revision) return@locked applyDeliveredLocked(doc)
        val outcomes = naming.flatMap { it.applyPackage(doc, packageName).toList() }.toMap()
        if (outcomes.values.any(ConfigOutcome::isFailed)) store.markStale()
        ConfigApplyResult(doc.revision, outcomes)
    }

    /**
     * A changed configuration ends a Wi-Fi radio self-heal hold; a re-send of the same one does not (nor does the boot
     * re-apply, which does not come through here). When the `wifiRadio` check throws and no instance was kept, the
     * hold cannot be ended now: [ConfigStateStore.holdEndedFor] stays as it was, so the re-send of this revision
     * ends it.
     */
    private fun endWifiRadioHold(revision: String, policies: ResolvedToggles) {
        // A store from before holdEndedFor existed: the last delivered revision had ended the hold.
        val endedFor = store.holdEndedFor ?: store.delivered?.revision
        if (revision == endedFor) return
        val errored = policies.errors[WifiRadioPolicy.CAPABILITY_KEY]
        // endHold only clears saved state, so it also runs on a kept instance whose check threw just now.
        val radio = policies.wifiRadio() ?: errored?.kept as? WifiRadioPolicy
        store.holdEndedFor = when {
            radio != null -> revision.also { radio.endHold() }
            errored != null -> endedFor ?: NO_REVISION // not ended yet: kept explicit, so the fallback above stops
            else -> revision // no wifiRadio on this device right now: no hold to end
        }
    }

    private fun manages(doc: ConfigApplyPayload, outcomeKey: String): Boolean = when {
        outcomeKey == KIOSK -> doc.kiosk != null
        outcomeKey.startsWith(POLICIES) -> outcomeKey.removePrefix(POLICIES) in doc.policies
        else -> sections.firstOrNull { it.owns(outcomeKey) }?.manages(doc, outcomeKey) ?: true
    }

    /**
     * @param toggles the supported toggle policies, read once for this document.
     * @param previous the documents whose keys this one may stop managing.
     * @param unreleased outcome keys whose release (or kiosk exit) failed before: released again.
     * @param persist false for the boot re-apply: never saved there, so the server re-sends what isn't saved yet.
     */
    private suspend fun applyLocked(
        doc: ConfigApplyPayload,
        toggles: ResolvedToggles,
        previous: List<ConfigApplyPayload>,
        unreleased: Set<String> = emptySet(),
        persist: Boolean = true,
    ): ConfigApplyResult {
        val outcomes = linkedMapOf<String, String>()
        for ((key, enabled) in doc.policies) {
            // Fail closed: a check that threw is a failure (retried), not an unsupported key (final).
            val errored = toggles.errors[key]
            outcomes["$POLICIES$key"] = if (errored != null) {
                ConfigOutcome.failed(errored.reason)
            } else {
                section("policy $key") { toOutcome(toggles[key]?.setEnabled(enabled)) }
            }
        }
        val previousKeys = previous.flatMap { it.policies.keys } +
            unreleased.filter { it.startsWith(POLICIES) }.map { it.removePrefix(POLICIES) }
        releaseUnmanaged(doc, toggles, previousKeys.toSet(), outcomes)
        val previousKiosk = previous.any { it.kiosk != null } || KIOSK in unreleased
        val waits = kioskWaits(doc)
        section(KIOSK) { kioskOutcome(doc, previousKiosk, waits) }?.let { outcomes[KIOSK] = it }
        // The guard, on its own key: a document whose kiosk entered has just armed it through its entry; any other
        // settles it here, whatever left it (an exit just now, an ad-hoc kiosk, a past failure, a kiosk that waits).
        reconcileKioskGuard(doc, waits, outcomes)
        reportHeldKioskPolicies(doc, toggles, outcomes)
        // Last: the policies and the kiosk are now what this document says, so Safe Mode can follow both. The
        // setting is the delivered document's (ConfiguredSafeModeSetting): this one on a normal apply (recorded as
        // delivered above), and on the boot re-apply the newer one the server sent, if any. Only a failed block is
        // reported, on policies.safeBoot, so the document is re-applied.
        section("safe mode") { (kiosk.syncSafeMode() as? KioskResult.Failed)?.let { ConfigOutcome.failed(it.reason) } }
            ?.let { outcomes["$POLICIES${SafeBootPolicy.CAPABILITY_KEY}"] = it }
        val run = SectionRun(doc, previous, unreleased, outcomes)
        // One that throws outside its keys (its record) fails on its name; the keys it reported stay.
        sections.forEach { s -> section<String?>(s.name) { s.apply(run); null }?.let { outcomes[s.name] = it } }
        reconcilePrivateDnsRetry(outcomes[PrivateDnsSection.NAME], persist)
        // The guard settled while the released rules still held: again, so MDMesh's app is granted now (best effort).
        if (run.released.any { it.startsWith("${AppPermissionsSection.NAME}.") }) {
            section(KIOSK_GUARD) { kiosk.reconcileGuard(); null }
        }
        val result = ConfigApplyResult(doc.revision, outcomes)
        if (persist && succeeded(result)) store.save(doc)
        // Rules waiting for their app, at boot too: stale until applied again (AppPermissionsSection.INSTALL_PENDING).
        if (outcomes.containsValue(AppPermissionsSection.INSTALL_PENDING)) store.markStale()
        return result
    }

    /**
     * A key a previous document (last saved or last delivered) managed, or whose release failed before, and this one
     * does not: lift what it left behind. Reported only when the release failed, which keeps it in
     * [ConfigStateStore.unreleased], so the next document retries it.
     */
    private fun releaseUnmanaged(
        doc: ConfigApplyPayload,
        toggles: ResolvedToggles,
        previousKeys: Set<String>,
        outcomes: MutableMap<String, String>,
    ) {
        for (key in previousKeys - doc.policies.keys) {
            section("policy $key") { releaseOutcome(toggles, key) }
                ?.takeIf(ConfigOutcome::isFailed)?.let { outcomes["$POLICIES$key"] = it }
        }
    }

    /** The release outcome for [key], or null when it has nothing to release. */
    private fun releaseOutcome(toggles: ResolvedToggles, key: String): String? {
        val errored = toggles.errors[key]
        // Never released while its check throws. Failed unless it is known not to need a release, which keeps it in
        // ConfigStateStore.unreleased (and the document unsaved), so it is retried.
        if (errored != null) {
            val mayNeedRelease = errored.kept == null || errored.kept is ReleasablePolicy
            return ConfigOutcome.failed(errored.reason).takeIf { mayNeedRelease }
        }
        return (toggles[key] as? ReleasablePolicy)?.let { toOutcome(it.release()) }
    }

    /**
     * The kiosk guard follows the kiosk wherever the device is, so one a past apply or exit couldn't finish is
     * finished here. A step the device won't take is reported on its own key, [KIOSK_GUARD], as deferred: never on
     * [KIOSK] (that would read as a configured kiosk whose exit failed, and the next apply would exit an ad-hoc
     * kiosk), and never as failed (the document would be re-sent forever for a step only the device can fix). Nor
     * for a document with a kiosk: its kiosk is up whatever the guard could set. It is tried again at every apply,
     * at boot, after an agent update and at every lock-task change.
     */
    private suspend fun reconcileKioskGuard(
        doc: ConfigApplyPayload,
        waits: Boolean,
        outcomes: MutableMap<String, String>,
    ) {
        val r = try {
            // A document whose kiosk entered armed the guard through its entry just now: that result. Any other,
            // and one whose kiosk waits for setup to finish, settles it.
            if (doc.kiosk != null && !waits) kiosk.lastGuardResult() else kiosk.reconcileGuard()
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            rethrowCancellation(e)
            KioskResult.Failed(e.message ?: e.javaClass.simpleName)
        }
        if (r is KioskResult.Failed) outcomes[KIOSK_GUARD] = ConfigOutcome.deferred(r.reason)
    }

    /**
     * Policies the kiosk guard holds blocked (`factoryReset`, `installUnknownSources`) that were applied as Allow
     * before this document's kiosk armed the guard (a document entering kiosk runs its policies first) are held by
     * the guard now: asked again, so they report deferred, as on every later apply, rather than applied while the
     * device is blocked. One held until this document ended kiosk applies now.
     */
    private fun reportHeldKioskPolicies(
        doc: ConfigApplyPayload,
        toggles: ResolvedToggles,
        outcomes: MutableMap<String, String>,
    ) {
        for (name in KIOSK_HELD_POLICIES) {
            val key = "$POLICIES$name"
            if (doc.policies[name] != true || name !in toggles) continue
            outcomes[key] = section(key) { toOutcome(toggles[name]?.setEnabled(true)) }
        }
    }

    /**
     * Whether [doc]'s kiosk waits for the setup wizard rather than enter now ([UserSetup]). A kiosk running now was
     * entered this run, so it doesn't wait; lock task itself is no sign of that, as the system starts the kiosk HOME
     * locked at boot, while this re-apply runs. Not waiting ends a wait. Decided here, under the configuration lock,
     * at every apply and re-apply: whatever flag a wait left is only the watch for setup and the cap. A check that
     * throws waits for nothing: the kiosk enters, as it always has.
     */
    private fun kioskWaits(doc: ConfigApplyPayload): Boolean {
        val waits = doc.kiosk != null && runCatching { userSetup.kioskWaits() }.getOrDefault(false)
        if (!waits) runCatching { userSetup.endWait() }
        return waits
    }

    /** [applyKiosk], unless the kiosk [waits] for the setup wizard ([kioskWaits]): held then, and reported applied. */
    private suspend fun kioskOutcome(doc: ConfigApplyPayload, previousKiosk: Boolean, waits: Boolean): String? =
        if (waits) ConfigOutcome.APPLIED.also { kiosk.holdForSetup() } else applyKiosk(doc, previousKiosk)

    /** @return the kiosk outcome, or null when nothing was asserted or exited (the key is then omitted). */
    private suspend fun applyKiosk(doc: ConfigApplyPayload, previousConfigHadKiosk: Boolean): String? {
        // Absent kiosk = "configuration does not assert kiosk". Exit only when a PREVIOUS CONFIG (last saved or last
        // delivered, or one whose exit failed) asserted it (the admin turned it off). Kiosk entered by an ad-hoc
        // kiosk.enter is never lifted here — otherwise the first apply after upgrading would drop every
        // manually-kiosked device.
        val desiredKiosk = doc.kiosk
        val r = when {
            desiredKiosk != null -> kiosk.enter(desiredKiosk)
            previousConfigHadKiosk && kiosk.isPersisted() -> kiosk.exit()
            else -> {
                if (!kiosk.isPersisted()) kiosk.releaseStaleStatusBar()
                return null
            }
        }
        return when (r) {
            KioskResult.Ok -> ConfigOutcome.APPLIED
            KioskResult.Unsupported -> ConfigOutcome.UNSUPPORTED
            is KioskResult.Failed -> ConfigOutcome.failed(r.reason)
        }
    }

    /**
     * Re-run the newest document the server delivered (after boot / self-update, or when a wipe hold ends), or the
     * last saved one on a store from before delivered documents were kept. Null when there is none.
     *
     * The delivered one, not the saved one: a document with a failed section is never saved but may have changed the
     * device, e.g. set Factory reset: Block over a saved Allow (PR #227). Replaying the saved one would put the older
     * setting back. Not saved here, so a failed section is never reported applied.
     *
     * A saved document whose re-apply fails in part (or waits for an app, [applyLocked]) is marked stale, as
     * [applyAfterInstall] does: the device no longer matches its revision, so the server sees the drift and re-sends
     * it rather than taking the device as converged. An unsaved delivered one needs no mark: its revision differs
     * from the saved one, so the check-in reports it stale anyway (`reportedRevision`).
     */
    suspend fun reapplyPersisted(): ConfigApplyResult? = locked {
        val saved = store.load()
        val doc = store.delivered ?: saved ?: return@locked null
        applyLocked(doc, toggles(), listOfNotNull(saved, doc).distinct(), persist = false)
            .also { if (!succeeded(it) && doc.revision == saved?.revision) store.markStale() }
    }

    /**
     * Periodic self-heal for a deferred `privateDns` (`host_not_serving`) without touching kiosk state.
     * Serialized under the configuration lock. When the retry converges to `applied`, cancels the periodic worker,
     * marks the configuration stale, and nudges a check-in so the server clears `in_sync_deferred`.
     */
    suspend fun reapplyPrivateDns(): String? = locked {
        val saved = store.load()
        val doc = store.delivered ?: saved
        if (doc?.privateDns == null) {
            runCatching { privateDnsRetry.cancel() }
            return@locked null
        }
        val outcome = sections
            .firstOrNull { it.name == PrivateDnsSection.NAME }
            ?.applyKeys(doc, setOf(PrivateDnsSection.NAME))
            ?.get(PrivateDnsSection.NAME)
        if (outcome == null) {
            runCatching { privateDnsRetry.cancel() }
            return@locked null
        }
        when {
            isPrivateDnsHostDeferred(outcome) -> Unit
            outcome == ConfigOutcome.APPLIED -> {
                runCatching { privateDnsRetry.cancel() }
                if (doc.revision == saved?.revision) store.markStale()
                runCatching { privateDnsRetry.onRecovered() }
            }
            outcome == ConfigOutcome.UNSUPPORTED -> runCatching { privateDnsRetry.cancel() }
            ConfigOutcome.isFailed(outcome) && doc.revision == saved?.revision -> store.markStale()
        }
        outcome
    }

    private fun reconcilePrivateDnsRetry(outcome: String?, persist: Boolean) {
        if (isPrivateDnsHostDeferred(outcome)) {
            runCatching { privateDnsRetry.schedule() }
        } else if (persist) {
            runCatching { privateDnsRetry.cancel() }
        }
    }

    private fun isPrivateDnsHostDeferred(outcome: String?): Boolean =
        outcome == ConfigOutcome.deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING)

    /**
     * Heartbeat: undo a `wifiRadio` Off after which the device could not reach the server ([WifiRadioPolicy.selfHeal]).
     * When Wi-Fi was turned back on, the store reports a stale revision, so the server re-sends config.apply, whose
     * result then shows the Off as deferred. Serialized with [apply] and [reapplyPersisted].
     *
     * @param lastCheckInOkMs when a check-in last reached the server (wall clock), null when never.
     */
    suspend fun selfHealWifiRadio(
        scheduleContext: () -> ScheduleSelfHealContext? = { null },
        lastCheckInOkMs: () -> Long?,
    ): Boolean = locked {
        // Null also when its check threw: this heartbeat is skipped and the next one checks again.
        val radio = toggles().wifiRadio() ?: return@locked false
        // Read under the lock, not before waiting for it.
        if (!radio.selfHeal(lastCheckInOkMs(), scheduleContext())) return@locked false
        store.markStale()
        true
    }

    /**
     * Heartbeat: fall back from a strict Private DNS host after which the device could not reach the server
     * ([PrivateDnsControl.selfHeal]), as [selfHealWifiRadio] does for Wi-Fi. The stale revision then has the server
     * re-send the configuration, which sets the host again, or reports it deferred while it isn't serving.
     */
    suspend fun selfHealPrivateDns(
        scheduleContext: () -> ScheduleSelfHealContext? = { null },
        lastCheckInOkMs: () -> Long?,
    ): Boolean = locked {
        val doc = store.delivered ?: store.load() ?: return@locked false
        val privateDns = sections.firstNotNullOfOrNull { it as? PrivateDnsSection } ?: return@locked false
        if (!privateDns.selfHeal(doc, lastCheckInOkMs(), scheduleContext())) return@locked false
        store.markStale()
        true
    }

    companion object {
        private const val POLICIES = "policies."
        private const val KIOSK = "kiosk"

        /** The kiosk guard's own outcome, apart from [KIOSK]: never a configured kiosk's, never in `unreleased`. */
        const val KIOSK_GUARD = "kiosk.guard"

        /** Never a real revision (config.apply requires a non-blank one). */
        private const val NO_REVISION = ""

        private val KIOSK_HELD_POLICIES = listOf(
            FactoryResetPolicy.CAPABILITY_KEY,
            InstallUnknownSourcesPolicy.CAPABILITY_KEY,
        )

        fun succeeded(r: ConfigApplyResult): Boolean = r.outcomes.values.none(ConfigOutcome::isFailed)
    }
}

private fun ResolvedToggles.wifiRadio(): WifiRadioPolicy? = this[WifiRadioPolicy.CAPABILITY_KEY] as? WifiRadioPolicy
