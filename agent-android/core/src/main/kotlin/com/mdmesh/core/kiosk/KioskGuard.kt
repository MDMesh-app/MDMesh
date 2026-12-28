package com.mdmesh.core.kiosk

import android.Manifest
import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_AUTO_DENY
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_AUTO_GRANT
import android.app.admin.DevicePolicyManager.PERMISSION_POLICY_PROMPT
import android.os.UserManager
import android.util.Log
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.configuredKiosk
import com.mdmesh.kiosk.KioskGuardControl
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.kiosk.OverlayReads
import com.mdmesh.policy.PermissionGrantLock
import com.mdmesh.policy.factoryreset.FactoryResetKioskHold
import com.mdmesh.policy.unknownsources.UnknownSourcesKioskHold
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Answers a kiosk's permission requests itself and protects its kiosk apps. While lock task is (or may be) active
 * (not while a kiosk waits for the setup wizard, with lock task off and the allowlist cleared):
 * permission requests are answered by the device-wide auto-grant, without asking the person; the kiosk apps can't be
 * stopped, cleared or uninstalled, nor the device reset, from the device.
 *
 * Android 12+ devices where whoever set them up declined to let the admin grant sensor permissions (location, camera,
 * microphone, body sensors) are the exception: the auto-grant can't answer those there. The guard denies the
 * background ones ([UNANSWERABLE]) for the kiosk apps; a foreground request for one is still answered by the
 * person, as Android asks it.
 *
 * While armed it holds:
 * - the device-wide runtime-permission policy on auto-grant, and the denials above where they apply;
 * - `DISALLOW_APPS_CONTROL` and an uninstall block on every kiosk app;
 * - no installs from unknown sources ([KioskGuardControl.unknownSourcesRestriction]);
 * - `DISALLOW_FACTORY_RESET`, except while a wipe the admin asked for is under way ([wiping]);
 * - `DISALLOW_CREATE_WINDOWS` (no other app draws over the kiosk), unless a kiosk app has overlay access granted.
 *
 * When kiosk ends ([disarm]) the device asks again (or denies again, if it denied before), and the grants fixed by
 * policy are released to ordinary grants the user can revoke (not the rules', the agent's, or those MDMesh's apps hold
 * at the baseline: [settleBaseline]). Factory reset goes back to what the configuration says, or, when it doesn't
 * manage it, to what it was before.
 *
 * Every operation makes the device so and reads it back; none toggles, so each can run again any time. A [GuardRecord]
 * is saved before the device is changed and cleared only when everything is put back: a failure, or a death between
 * steps, leaves the device more locked down, never less, and the next run finishes it.
 *
 * Not thread-safe: driven only by [KioskApplier], under its lock and off the main thread (a disarm reads every
 * app's fixed grant states). [held] and [protects] are safe from any thread.
 *
 * @param factoryResetSetting the configuration's `factoryReset` policy: true = Allow, false = Block, null = not
 *   managed.
 * @param installUnknownSourcesSetting the configuration's `installUnknownSources` policy: true = Allow, false = Block,
 *   null = not managed.
 * @param onUnknownSourcesReleased called (outside [recordLock]) when [disarm] releases a deferred
 *   `installUnknownSources: true` hold so the next config reconciliation re-applies cleanly (`store.markStale()`).
 * @param permissionRules the `package|permission` pairs the configuration's app permission rules name: never denied,
 *   released or reset here, those rules own them. Read under [grantLock], inside each decision.
 * @param wiping whether a wipe is under way ([com.mdmesh.policy.factoryreset.FactoryResetWipeHold]): Factory reset is
 *   then not blocked, since some vendor recoveries refuse to format past the block.
 */
// The guard's operations, each split into the steps a test can fault one by one; its inputs are the configuration's
// settings and the device's (each its own lambda, read at the moment it decides).
@Suppress("TooManyFunctions", "LongParameterList")
class KioskGuard(
    private val control: KioskGuardControl,
    private val records: GuardRecordStore,
    private val ownPackage: String,
    private val factoryResetSetting: () -> Boolean? = { null },
    private val permissionRules: () -> Set<String> = { emptySet() },
    private val wiping: () -> Boolean = { false },
    /** Shared with the configuration's rules, the other writer of grant states ([PermissionGrantLock]). */
    private val grantLock: PermissionGrantLock = PermissionGrantLock(),
    /** The kiosk apps' overlay access ([com.mdmesh.kiosk.OverlayAccess]). No default: without it no app could draw. */
    private val overlays: OverlayReads,
    /** Keeps the baseline's choice of MDMesh's apps ([settleBaseline]); the default is for tests. */
    private val managed: ConfigStateStore = InMemoryConfigStateStore(),
    private val installUnknownSourcesSetting: () -> Boolean? = { null },
    private val onUnknownSourcesReleased: () -> Unit = {},
    /**
     * Whether lock task is active now. A record marked releasing whose re-arm couldn't be saved still holds Factory
     * reset and Unknown sources while the device is locked: the next process reads the older record, not what the arm
     * set. No default: a guard built without it would not hold there.
     */
    private val isLockTaskActive: () -> Boolean,
) : FactoryResetKioskHold {

    /**
     * Held while armed and lifted when kiosk ends: app control and overlays. Nothing else in the agent sets them, so
     * this admin's value before kiosk is off, and lifting them restores it. Unknown-sources installs are coordinated
     * separately via [unknownSourcesHold] so the `installUnknownSources` policy never fights the guard.
     */
    private val kioskRestrictions = KIOSK_RESTRICTIONS

    /** Kiosk hold for `installUnknownSources`, sharing [recordLock] and [GuardRecord] with [FactoryResetKioskHold]. */
    val unknownSourcesHold: UnknownSourcesKioskHold = object : UnknownSourcesKioskHold {
        override fun held(): Boolean = this@KioskGuard.held()
        override fun remember(blocked: Boolean): Boolean = rememberUnknownSources(blocked)
        override fun rememberIfHeld(blocked: Boolean): Boolean? = rememberUnknownSourcesIfHeld(blocked)
    }

    @Volatile
    private var cached: GuardRecord? = null

    /**
     * Guards [cached] and the record's writes against [remember], which runs outside the kiosk lock, and makes
     * [rememberIfHeld] and the disarm's Factory reset step one step each. Lock order: the configuration's lock, the
     * kiosk lock, [grantLock], then this; under it only this object's own monitor ([record]), the wipe hold's
     * ([wiping]), device calls, and the record store (which waits on its own write lock, private to it and taking no
     * other), none of which takes a lock above it.
     */
    private val recordLock = Any()

    /** A setting was [remember]ed in this process: a save from an older copy keeps it. */
    @Volatile
    private var remembered = false

    /** An unknown-sources setting was remembered in this process: a save from an older copy keeps it. */
    @Volatile
    private var unknownSourcesRemembered = false

    @Volatile
    private var loaded = false

    /** The last read of the record failed: unknown, not "none". */
    @Volatile
    private var unreadable = false

    /** Set while an arm runs over an unreadable record: nothing is saved (an older record must not be overwritten). */
    private var transientArm = false

    /**
     * Apps whose overlay access this process has read, and not heard change since ([overlayAccessChanged]). Any other
     * app's may have changed unseen: before this process, or while it wasn't a kiosk app.
     */
    private val accessRead: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Grants Android refused this process: left to Android, not tried again ([grantApp]). */
    private val refused = mutableSetOf<String>()

    /**
     * True while the guard holds Factory reset: Block ([FactoryResetKioskHold]): armed, and not past a disarm's Factory
     * reset step, unless the device is locked (a record marked releasing then means a re-arm wasn't saved).
     */
    override fun held(): Boolean = record()?.let { !it.releasing || isLockTaskActive() } ?: unreadable

    /**
     * Whether the guard has a record (or one that can't be read): armed, or partway through a disarm a later run
     * finishes. What [KioskApplier] decides on; [held] is only about Factory reset.
     */
    fun armed(): Boolean = record() != null || unreadable

    /** Whether [pkg] is a kiosk app the guard protects (its uninstall is blocked). */
    fun protects(pkg: String): Boolean = record()?.packages?.contains(pkg) == true

    /**
     * Arms the guard for the kiosk apps [apps] (the agent's own package left out). A guard already armed keeps what
     * it saved first and protects them as well (a kiosk switch protects both until [commit]). A step that fails is
     * reported, and the others are still made.
     */
    fun arm(apps: Set<String>): KioskResult {
        if (!control.isDeviceOwner()) return KioskResult.Unsupported
        val current = record()
        // Unreadable: the device is still protected, from a record held only for this arm (never saved over the
        // one that couldn't be read), and the failure is reported.
        transientArm = current == null && unreadable
        return try {
            armSteps(apps - ownPackage, current) // the agent protects itself (it is the Device Owner)
        } finally {
            transientArm = false
        }
    }

    private fun armSteps(target: Set<String>, current: GuardRecord?): KioskResult {
        val failures = mutableListOf<String>()
        if (transientArm) failures += RECORD_NOT_READ
        var rec = current?.let { it.copy(packages = it.packages + target, releasing = false) } ?: firstRecord(target)
        // Saved before the device is changed; a re-arm that changes nothing writes nothing.
        if (rec != current && !transientArm && !save(rec)) failures += RECORD_NOT_SAVED
        if (current == null) info("armed for ${rec.packages}; permission policy was ${rec.priorPolicy}")
        setPolicy(PERMISSION_POLICY_AUTO_GRANT, failures)
        if (!control.canAdminGrantSensors()) rec = denyUnanswerable(rec, failures)
        setUninstallBlocked(rec.packages, true, failures)
        kioskRestrictions.forEach { setRestriction(it, held(it, rec.packages), failures) }
        setRestriction(control.unknownSourcesRestriction, true, failures)
        if (!wiping()) setRestriction(FACTORY_RESET, true, failures)
        return result(failures)
    }

    /**
     * The device is now in the kiosk of [apps]: stop protecting apps of a kiosk it has left (a switch). Whatever
     * can't be released stays protected, and is released at the next commit or the disarm.
     */
    fun commit(apps: Set<String>): KioskResult {
        val rec = record()
        val kiosk = apps - ownPackage
        val gone = rec?.packages.orEmpty() - kiosk
        if (rec == null || gone.isEmpty() || !control.isDeviceOwner()) return KioskResult.Ok
        val failures = mutableListOf<String>()
        val kept = gone.filterNot { pkg -> control.setUninstallBlocked(pkg, false) }.toSet()
        kept.forEach { failures += "$it's uninstall block could not be lifted" }
        val theirs = rec.denied.filter { pairPackage(it) in gone }
        val released = theirs.filter(::releaseDenial).toSet()
        (theirs - released).forEach { failures += "$it could not be released" }
        val packages = rec.packages - gone + kept
        if (!save(rec.copy(packages = packages, denied = rec.denied - released))) failures += RECORD_NOT_SAVED
        // The kiosk's own apps: an old app still protected (its block stuck) mustn't keep overlays open.
        setRestriction(CREATE_WINDOWS, held(CREATE_WINDOWS, kiosk), failures)
        return result(failures)
    }

    /** Whether a kiosk restriction is held for the kiosk apps [apps]: all are, overlays only while none needs them. */
    private fun held(restriction: String, apps: Set<String>): Boolean =
        restriction != CREATE_WINDOWS || !overlaysAllowed(apps)

    /**
     * Whether a kiosk app has overlay access. The restriction blinds the read, so when an app's access may have changed
     * unseen (not read in this process since its last change: also an app that joins the kiosk) and the guard holds it,
     * it is lifted for one read. The caller sets it back unless access is granted: a lift app ops hasn't applied in
     * time reads "denied".
     */
    private fun overlaysAllowed(apps: Set<String>): Boolean {
        if (overlays.grantedToAny(apps)) return true
        val unread = apps.filter(accessRead::add)
        return unread.isNotEmpty() && control.holdsRestriction(CREATE_WINDOWS) == true &&
            overlays.requestedByAny(unread) && control.setRestriction(CREATE_WINDOWS, false) && liftApplied() &&
            overlays.grantedToAny(apps)
    }

    /** App ops applies a restriction's change after the call returns: waits for it, at most [LIFT_WAIT_MS]. */
    private fun liftApplied(): Boolean {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(LIFT_WAIT_MS)
        while (overlays.restricted() && System.nanoTime() < end) Thread.sleep(LIFT_POLL_MS)
        return !overlays.restricted()
    }

    /**
     * [pkg]'s overlay access changed: read again when it is next a kiosk app's. True when it is one now, for a run to
     * read it. A change naming no app (null: the guard's own lift, or any restriction moving) is not one.
     */
    fun overlayAccessChanged(pkg: String?): Boolean = pkg != null && run {
        accessRead -= pkg
        protects(pkg)
    }

    /**
     * Kiosk has ended: put back what the guard changed, then forget it. Call only once lock task is known to have
     * ended ([KioskApplier] checks). [alsoUnblock]: kiosk apps to unblock even when the record was lost.
     */
    fun disarm(alsoUnblock: Set<String> = emptySet()): KioskResult {
        if (!control.isDeviceOwner()) return KioskResult.Unsupported
        decideGrantAll() // before the record it reads is cleared
        val rec = record()
        // Unknown (unreadable): nothing is undone yet.
        return if (rec == null && unreadable) result(listOf(RECORD_NOT_READ)) else disarmSteps(rec, alsoUnblock)
    }

    private fun disarmSteps(rec: GuardRecord?, alsoUnblock: Set<String>): KioskResult {
        val failures = mutableListOf<String>()
        val unblock = if (rec != null) {
            restorePermissions(rec, failures)
            rec.packages + alsoUnblock
        } else {
            // Lost: the device asks again, its grants released. Every app this admin blocks is unblocked: only the
            // guard blocks uninstalls.
            warn("disarmed without its record")
            setPolicy(PERMISSION_POLICY_PROMPT, failures)
            releaseFixedSince(emptySet(), emptySet(), failures, heldByBaseline(decideGrantAll()))
            val blocked = blockedApps()
            if (blocked == null) failures += APPS_NOT_LISTED
            alsoUnblock + blocked.orEmpty()
        }
        setUninstallBlocked(unblock, false, failures)
        kioskRestrictions.forEach { setRestriction(it, false, failures) }
        val releasedDeferredUnknownSources = restoreKioskHeldPolicies(rec, failures)
        // Outside [recordLock] so configStore.markStale() never runs inside the guard's monitor, and only when the
        // stored configuration does not assert kiosk (PIN / kiosk.exit must not re-trigger kiosk reconciliation).
        if (releasedDeferredUnknownSources && managed.configuredKiosk() == null) {
            runCatching(onUnknownSourcesReleased)
        }
        // Forgotten last, and only when everything is back: otherwise the next run finishes it.
        if (failures.isEmpty() && !forget()) failures += "its record could not be cleared"
        if (failures.isEmpty()) info("disarmed")
        return result(failures)
    }

    /**
     * One step against [rememberIfHeld] (Factory reset and Unknown sources), from the record as it is now: a setting
     * remembered since the read above is the one put back, and one that comes after finds the guard no longer held and
     * applies itself. Returns true when a deferred `installUnknownSources: true` hold was released.
     */
    private fun restoreKioskHeldPolicies(rec: GuardRecord?, failures: MutableList<String>): Boolean {
        val resetBefore = failures.size
        return synchronized(recordLock) {
            val live = rec?.let { cached ?: it }
            factoryResetAfterKiosk(live)?.let { blocked ->
                // A wipe under way keeps it lifted; its own end re-applies the configuration.
                if (!(blocked && wiping())) setRestriction(FACTORY_RESET, blocked, failures)
            }
            unknownSourcesAfterKiosk(live)?.let { blocked ->
                setRestriction(control.unknownSourcesRestriction, blocked, failures)
            }
            val ok = failures.size == resetBefore
            val released = live?.releasing != true && installUnknownSourcesSetting() == true && ok
            // Both policies are the configuration's again: from here on the guard no longer holds them, even if a
            // later step leaves the record for another run (an Allow then applies, never reported deferred on an
            // unblocked device).
            if (live != null && ok) save(live.copy(releasing = true))
            released
        }
    }

    /**
     * Outside kiosk (nothing wants the guard): disarms a guard that is armed, and also one whose record was lost but
     * whose restrictions this admin still holds. Only the guard sets [kioskRestrictions], so holding any is
     * proof the guard set them. An unreadable record is unknown: nothing is done until it can be read.
     */
    fun settleOutsideKiosk(): KioskResult {
        val armed = control.isDeviceOwner() &&
            (record() != null || unreadable || kioskRestrictions.any { control.holdsRestriction(it) == true })
        return if (armed) disarm() else KioskResult.Ok
    }

    /** Installed apps this admin blocks from uninstall (only the guard does); null when they can't be listed. */
    private fun blockedApps(): Set<String>? =
        otherApps()?.filter { control.isUninstallBlocked(it) == true }?.toSet()

    /**
     * Asks again (denies, if it denied), and releases the guard's denials and the grants fixed by policy, but those the
     * baseline holds (or, by an older agent's snapshot, those fixed before the first arm), before the record is
     * cleared: a death in between runs it again.
     */
    private fun restorePermissions(rec: GuardRecord, failures: MutableList<String>) {
        val denying = rec.priorPolicy == PERMISSION_POLICY_AUTO_DENY
        setPolicy(if (denying) PERMISSION_POLICY_AUTO_DENY else PERMISSION_POLICY_PROMPT, failures)
        if (rec.priorPolicy == PERMISSION_POLICY_PROMPT && rec.fixedBefore != null) {
            releaseFixedSince(rec.fixedBefore, rec.denied, failures)
        } else {
            releaseFixedSince(emptySet(), rec.denied, failures, heldByBaseline(decideGrantAll()))
        }
        rec.denied.filterNot(::releaseDenial).forEach { failures += "$it could not be released" }
    }

    /** What Factory reset goes back to: the configuration's setting, else what it was; null: leave it as it is. */
    private fun factoryResetAfterKiosk(rec: GuardRecord?): Boolean? = when (factoryResetSetting()) {
        false -> true
        true -> false
        null -> rec?.factoryResetBefore
    }

    /** What Unknown sources goes back to: the configuration's setting, else what it was; null: leave it as it is. */
    private fun unknownSourcesAfterKiosk(rec: GuardRecord?): Boolean? = when (installUnknownSourcesSetting()) {
        false -> true
        true -> false
        null -> rec?.unknownSourcesBefore
    }

    private fun firstRecord(target: Set<String>): GuardRecord {
        // Unreadable: taken as auto-grant, which the disarm doesn't put back.
        val prior = control.permissionPolicy() ?: PERMISSION_POLICY_AUTO_GRANT
        // No snapshot of the fixed grants (it read every app's): the disarm keeps what the baseline holds instead.
        return GuardRecord(
            priorPolicy = prior,
            packages = target,
            fixedBefore = null,
            factoryResetBefore = control.holdsRestriction(FACTORY_RESET) ?: true,
            unknownSourcesBefore = control.holdsRestriction(control.unknownSourcesRestriction) ?: true,
        )
    }

    /** Every app's runtime permissions but the agent's, in one listing; null when they can't be listed. */
    private fun otherAppsPermissions(): List<Pair<String, List<String>>>? =
        control.runtimePermissionsByApp()?.filterKeys { it != ownPackage }?.toList()

    /**
     * Where the admin can't grant sensor permissions, denies the [UNANSWERABLE] ones each kiosk app requests and
     * doesn't have, unless a rule fixes them. Each pair is saved before it is set, so it is released even if the
     * process dies in between, and a pair saved by a run cut off before it was set is set now.
     */
    private fun denyUnanswerable(start: GuardRecord, failures: MutableList<String>): GuardRecord {
        var rec = start
        for (pkg in rec.packages) {
            val requested = control.requestedRuntimePermissions(pkg).orEmpty()
            UNANSWERABLE.filter { it in requested }.forEach { perm -> rec = deny(rec, pkg, perm, failures) }
        }
        return rec
    }

    /** Under [grantLock], with the rules read inside it: a pair a rule owns is the rule's, and only the rule's. */
    private fun deny(rec: GuardRecord, pkg: String, perm: String, failures: MutableList<String>): GuardRecord =
        grantLock.withLock {
            val pair = pair(pkg, perm)
            if (pair in permissionRules()) handOver(rec, pair, failures) else denyFree(rec, pkg, perm, failures)
        }

    /** A rule owns [pair] now: the guard forgets it without touching it (the rule's state stands). */
    private fun handOver(rec: GuardRecord, pair: String, failures: MutableList<String>): GuardRecord {
        if (pair !in rec.denied) return rec
        val next = rec.copy(denied = rec.denied - pair)
        if (!save(next)) failures += RECORD_NOT_SAVED
        return next
    }

    private fun denyFree(rec: GuardRecord, pkg: String, perm: String, failures: MutableList<String>): GuardRecord {
        val pair = pair(pkg, perm)
        val state = control.grantState(pkg, perm)
        val ours = pair in rec.denied
        // Not ours: only one that is neither fixed (or unknown) nor granted. Ours: until the device has it.
        val free = state == PERMISSION_GRANT_STATE_DEFAULT && !control.isGranted(pkg, perm)
        val wanted = if (ours) state != PERMISSION_GRANT_STATE_DENIED else free
        if (!wanted) return rec
        val next = if (ours) rec else rec.copy(denied = rec.denied + pair)
        if (!ours && !save(next)) failures += RECORD_NOT_SAVED
        if (!control.setGrantState(pkg, perm, PERMISSION_GRANT_STATE_DENIED)) failures += "$pair could not be denied"
        return next
    }

    /**
     * Releases (to revocable grants) every pair fixed by policy but [before], rules', the guard's own and those [keep]
     * keeps. Each app under [grantLock], the rules read inside it.
     */
    private fun releaseFixedSince(
        before: Set<String>,
        denied: Set<String>,
        failures: MutableList<String>,
        keep: (pkg: String, perm: String) -> Boolean = { _, _ -> false },
    ) {
        val apps = otherAppsPermissions() ?: return run { failures += APPS_NOT_LISTED }
        apps.forEach { (pkg, perms) ->
            grantLock.withLock {
                val skip = before + denied + permissionRules()
                perms
                    .filter { perm -> pair(pkg, perm) !in skip && isFixed(pkg, perm) && !keep(pkg, perm) }
                    .filterNot { perm -> releasePair(pair(pkg, perm)) }
                    .forEach { perm -> failures += "${pair(pkg, perm)} could not be released" }
            }
        }
    }

    /**
     * Outside kiosk ([KioskApplier] checks), whatever the record says: MDMesh's apps are granted, an auto-granting
     * device asks, and other apps' fixed grants are released (also while a record is left). Reports the policy write.
     */
    fun settleBaseline(): KioskResult {
        if (!control.isDeviceOwner()) return KioskResult.Unsupported
        decideGrantAll()?.let(::grantManaged)
        val granting = control.permissionPolicy() == PERMISSION_POLICY_AUTO_GRANT
        if (granting || armed()) sweep()
        val failures = mutableListOf<String>()
        if (granting) {
            setPolicy(PERMISSION_POLICY_PROMPT, failures)
            sweep() // what the auto-grant fixed in between
        }
        val failed = failures.joinToString("; ")
        if (failed.isNotEmpty()) warn(failed)
        return if (failed.isEmpty()) KioskResult.Ok else KioskResult.Failed("app permissions: $failed")
    }

    /** Releases every pair fixed by policy but the rules', the agent's and MDMesh's apps'; failures are logged. */
    private fun sweep() {
        val failures = mutableListOf<String>()
        releaseFixedSince(emptySet(), emptySet(), failures) { pkg, _ -> mdmeshApp(pkg) }
        if (failures.isNotEmpty()) warn("grants not released: ${failures.joinToString("; ")}")
    }

    /** One of MDMesh's apps: the agent is its installer of record. */
    private fun mdmeshApp(pkg: String) = control.installerOf(pkg) == ownPackage

    /**
     * All of MDMesh's apps (where the device auto-granted: the record's prior, unreadable counts, else its policy), or
     * only those the agent installs or updates. Decided once, before a disarm clears the record; null: not saved.
     */
    private fun decideGrantAll(): Boolean? = runCatching {
        managed.grantAllManaged?.let { return@runCatching it }
        val rec = record()
        val prior = if (rec == null && unreadable) PERMISSION_POLICY_AUTO_GRANT else rec?.priorPolicy
        val all = (prior ?: control.permissionPolicy() ?: return@runCatching null) == PERMISSION_POLICY_AUTO_GRANT
        all.takeIf { managed.saveGrantAllManaged(it) }
    }.getOrNull()

    private fun grantManaged(all: Boolean) {
        val apps = if (all) {
            otherAppsPermissions().orEmpty()
        } else {
            (managed.installedByAgent - ownPackage).mapNotNull { pkg ->
                control.requestedRuntimePermissions(pkg)?.let { pkg to it }
            }
        }
        val skipped = notGranted()
        apps.filter { (pkg, _) -> baselineApp(pkg, all) }.forEach { (pkg, perms) ->
            runCatching { grantApp(pkg, perms - skipped) }.onFailure { warn("$pkg not granted: $it") }
        }
    }

    /** An app the baseline grants to ([grantManaged]): one of MDMesh's, all of them or only the agent's installs. */
    private fun baselineApp(pkg: String, all: Boolean) = (all || pkg in managed.installedByAgent) && mdmeshApp(pkg)

    /** The permissions the baseline never grants: the admin can't, or an auto-grant couldn't answer them. */
    private fun notGranted() = if (control.canAdminGrantSensors()) UNANSWERABLE else ADMIN_RESTRICTED

    /**
     * The pairs the baseline holds, which a disarm keeps: ones [grantManaged] grants, fixed GRANTED now (a pair left
     * fixed DENIED is released, as the baseline grants only a free one). Not [refused]: it is per process, and a pair
     * fixed GRANTED was never refused. Null [all] (not decided) keeps none.
     */
    private fun heldByBaseline(all: Boolean?): (String, String) -> Boolean {
        if (all == null) return { _, _ -> false }
        val skipped = notGranted()
        return { pkg, perm ->
            perm !in skipped && baselineApp(pkg, all) && control.grantState(pkg, perm) == PERMISSION_GRANT_STATE_GRANTED
        }
    }

    /** Grants [perms] no rule owns and not fixed yet. One Android refuses is left to it (never fixed denied). */
    private fun grantApp(pkg: String, perms: List<String>) = grantLock.withLock {
        val skip = permissionRules() + refused
        perms.filter { pair(pkg, it) !in skip && control.grantState(pkg, it) == PERMISSION_GRANT_STATE_DEFAULT }
            .filterNot { control.setGrantState(pkg, it, PERMISSION_GRANT_STATE_GRANTED) }
            .forEach {
                refused += pair(pkg, it)
                if (control.grantState(pkg, it) == PERMISSION_GRANT_STATE_DENIED) releasePair(pair(pkg, it))
                warn("${pair(pkg, it)} not granted: Android refused it")
            }
    }

    /**
     * Releases one of the guard's own denials; true once the guard can forget it. A pair a rule owns now is left as
     * the rule set it (and forgotten): never reset to default under it.
     */
    private fun releaseDenial(pair: String): Boolean =
        grantLock.withLock { pair in permissionRules() || releasePair(pair) }

    private fun setPolicy(policy: Int, failures: MutableList<String>) {
        if (control.permissionPolicy() != policy && !control.setPermissionPolicy(policy)) {
            failures += "the permission policy could not be set to $policy"
        }
    }

    /** Only installed apps: an app not installed yet is protected at the arm after its install. */
    private fun setUninstallBlocked(apps: Set<String>, blocked: Boolean, failures: MutableList<String>) {
        apps.filter(::installed).filterNot { control.setUninstallBlocked(it, blocked) }
            .forEach { failures += "$it's uninstall block could not be set to $blocked" }
    }

    private fun setRestriction(key: String, on: Boolean, failures: MutableList<String>) {
        if (!control.setRestriction(key, on)) failures += "$key could not be set to $on"
    }

    private fun isFixed(pkg: String, perm: String): Boolean =
        control.grantState(pkg, perm).let { it != null && it != PERMISSION_GRANT_STATE_DEFAULT }

    private fun otherApps(): List<String>? = control.installedPackages()?.filter { it != ownPackage }

    private fun releasePair(pair: String): Boolean =
        control.setGrantState(pairPackage(pair), pair.substringAfter(SEPARATOR), PERMISSION_GRANT_STATE_DEFAULT)

    private fun installed(pkg: String) = control.requestedRuntimePermissions(pkg) != null

    /**
     * The record, read once and then kept in memory. A read that fails leaves it unknown ([unreadable]) and is tried
     * again next time: unknown is never taken for "none" (that would overwrite the prior policy, or settle a device
     * from the wrong evidence).
     */
    private fun record(): GuardRecord? {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    runCatching { records.load() }
                        .onSuccess { cached = it; loaded = true; unreadable = false }
                        .onFailure { unreadable = true; warn("its record could not be read: $it") }
                }
            }
        }
        return cached
    }

    /** Clears the record, and only then forgets it in memory. */
    private fun forget(): Boolean = synchronized(recordLock) {
        if (!runCatching { records.clear() }.getOrDefault(false)) return false
        cached = null
        return true
    }

    /**
     * Kept in memory either way: an unsaved record still guides this process, and the failure is reported. A factory
     * reset setting [remember]ed meanwhile is kept in it, whatever the caller read before.
     */
    private fun save(rec: GuardRecord): Boolean = synchronized(recordLock) {
        if (transientArm) return false
        var kept = cached?.takeIf { it.factoryResetBefore != rec.factoryResetBefore && remembered }
            ?.let { rec.copy(factoryResetBefore = it.factoryResetBefore) } ?: rec
        kept = cached?.takeIf { it.unknownSourcesBefore != kept.unknownSourcesBefore && unknownSourcesRemembered }
            ?.let { kept.copy(unknownSourcesBefore = it.unknownSourcesBefore) } ?: kept
        cached = kept
        loaded = true
        return runCatching { records.save(kept) }.getOrDefault(false)
    }

    /**
     * A factory reset setting that reached the device while the guard holds the block (a `policy.apply`, or a
     * document): kept in the record as the value to put back when kiosk ends, so it is applied then, not lost. A
     * configuration that manages the setting still has the last word at exit ([factoryResetAfterKiosk]). Called from
     * the policy's writers, outside the kiosk lock, so it takes the record's own lock. True only once persisted or
     * managed by the configuration: the caller reports anything else as failed, so it is sent again, never lost.
     */
    override fun remember(blocked: Boolean): Boolean = persist(blocked) || factoryResetSetting() != null

    /** Under the record's lock, so no disarm passes its Factory reset step between the check and the record. */
    override fun rememberIfHeld(blocked: Boolean): Boolean? = synchronized(recordLock) {
        when {
            held() -> remember(blocked)
            // A disarm left unfinished: the run that finishes it puts back what the record says, so it must say this.
            // Applied now only once kept, so that run can't undo it.
            record()?.releasing == true -> if (remember(blocked)) null else false
            else -> null
        }
    }

    private fun persist(blocked: Boolean): Boolean = synchronized(recordLock) {
        // No readable record (lost, or unreadable now): nothing would carry it to the exit, so it isn't kept.
        val before = record() ?: return false
        val next = before.copy(factoryResetBefore = blocked)
        remembered = true
        cached = next // first: a save merges from it
        // Not persisted: not kept in memory either, so this process acts on exactly what the record says.
        save(next).also { kept -> if (!kept) cached = before }
    }

    private fun rememberUnknownSources(blocked: Boolean): Boolean =
        persistUnknownSources(blocked) || installUnknownSourcesSetting() != null

    private fun rememberUnknownSourcesIfHeld(blocked: Boolean): Boolean? = synchronized(recordLock) {
        when {
            held() -> rememberUnknownSources(blocked)
            record()?.releasing == true -> if (rememberUnknownSources(blocked)) null else false
            else -> null
        }
    }

    private fun persistUnknownSources(blocked: Boolean): Boolean = synchronized(recordLock) {
        val before = record() ?: return false
        val next = before.copy(unknownSourcesBefore = blocked)
        unknownSourcesRemembered = true
        cached = next
        save(next).also { kept -> if (!kept) cached = before }
    }

    private fun result(failures: List<String>): KioskResult =
        if (failures.isEmpty()) {
            KioskResult.Ok
        } else {
            warn(failures.joinToString("; "))
            KioskResult.Failed("kiosk guard: ${failures.joinToString("; ")}")
        }

    private fun info(message: String) { runCatching { Log.i(TAG, message) } }

    private fun warn(message: String) { runCatching { Log.w(TAG, message) } }

    companion object {
        private const val TAG = "KioskGuard"
        private const val RECORD_NOT_SAVED = "its record could not be saved"
        private const val RECORD_NOT_READ = "its record could not be read"
        private const val APPS_NOT_LISTED = "the installed apps could not be listed"
        private const val SEPARATOR = "|"
        private const val FACTORY_RESET = UserManager.DISALLOW_FACTORY_RESET

        private const val CREATE_WINDOWS = UserManager.DISALLOW_CREATE_WINDOWS

        /** How long a lift may take to reach app ops (applied after the call returns), and how often it is read. */
        internal const val LIFT_WAIT_MS = 500L
        private const val LIFT_POLL_MS = 20L

        /** Held while armed ([held]), lifted when kiosk ends (nothing else in the agent sets them). */
        private val KIOSK_RESTRICTIONS = listOf(UserManager.DISALLOW_APPS_CONTROL, CREATE_WINDOWS)

        /** Sensors an auto-grant can't answer where the admin can't grant them: denied in kiosk, never auto-granted. */
        private val UNANSWERABLE = listOf(
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            "android.permission.BODY_SENSORS_BACKGROUND", // Manifest.permission's is API 33
        )

        /** What the admin can't grant where it may not grant sensors (Android 12+, AdminRestrictedPermissionsUtils). */
        private val ADMIN_RESTRICTED = UNANSWERABLE + listOf(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.BODY_SENSORS,
            "android.permission.ACTIVITY_RECOGNITION", // Manifest.permission's is API 29
        )

        fun pair(pkg: String, permission: String) = "$pkg$SEPARATOR$permission"

        private fun pairPackage(pair: String) = pair.substringBefore(SEPARATOR)

        /** No guard: for tests and wiring that have none (not the Device Owner, nothing is done). */
        fun none() = KioskGuard(
            KioskGuardControl.None, InMemoryGuardRecordStore(), ownPackage = "", overlays = OverlayReads.None,
        ) { false }
    }
}
