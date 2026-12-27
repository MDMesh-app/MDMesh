package com.mdmesh.core.kiosk

import android.content.ComponentName
import com.mdmesh.core.store.KioskStateStore
import com.mdmesh.kiosk.KioskController
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.kiosk.KioskToggles
import com.mdmesh.kiosk.lockTaskFeatures
import com.mdmesh.kiosk.safeModeBlocked
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.proto.sameKioskAs
import android.util.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock

/**
 * The one implementation of "put this device in kiosk with payload P" / "leave kiosk", shared by the
 * `kiosk.enter` / `kiosk.exit` commands and by `config.apply`. Idempotent: entering with the same payload while
 * not locked re-asserts the allowlist and features; exiting when not in kiosk is harmless.
 *
 * Entering with the payload already persisted while lock task is active is a no-op: a re-sent `config.apply`
 * (e.g. after an agent update) must not relaunch the kiosk launcher on a device already showing it; only the
 * volume lock and the Safe Mode block are re-asserted.
 *
 * Safe Mode follows [safeModeBlocked] on every path here: blocked in kiosk unless the configuration allows it, and
 * after kiosk only if the configuration blocks it. [syncSafeMode] is how `config.apply` re-checks it last.
 *
 * The [guard] ([KioskGuard]) is armed before every lock and kept armed while lock task may be active: it is
 * disarmed only once an exit, or a kiosk's wait for the setup wizard, has observed lock task ended and the allowlist
 * empty. [reconcileGuard] makes it match
 * the device again whenever the device may have changed under it (boot, an agent update, the kiosk HOME's start, lock
 * task entered or left).
 *
 * Serialized: [enter], [exit], [syncSafeMode], [releaseStaleVolumeLock], [releaseStaleStatusBar] and [reconcileGuard]
 * run one at a time,
 * whichever path calls them (`kiosk.enter`/`kiosk.exit`, `config.apply` and its boot re-apply, the launcher's exits,
 * agent start, the lock-task callbacks). Otherwise the boot-time release could read "no kiosk", then clear the volume
 * lock or status-bar disable flag a concurrent enter had just set.
 */
// Its collaborators are the kiosk's moving parts (controller, state, HOME, Safe Mode, exit journal, lock state); its
// functions are the serialized kiosk operations. Splitting either would split the one mutex that orders them.
@Suppress("LongParameterList", "TooManyFunctions")
class KioskApplier(
    private val kiosk: KioskController,
    private val store: KioskStateStore,
    private val home: KioskHomeSwitch,
    private val homeComponent: ComponentName,
    /**
     * The configuration's Safe Mode setting, read on every path ([ConfiguredSafeModeSetting] in production). The
     * default is for tests only: an applier built without it would treat an explicit Block as not managed.
     */
    private val safeMode: SafeModeSetting = SafeModeSetting.NotManaged,
    /** Remembers an exit in progress, so one cut off by process death is settled on the next start. */
    private val journal: ExitJournal = ExitJournal.None,
    /**
     * Whether the server's configuration (the desired state) has kiosk on. An interrupted exit is never finished
     * against it. The default is for tests: "on", so a resume fails closed.
     */
    private val desiredKioskOn: () -> Boolean = { true },
    /**
     * Where the journal's disk I/O (and a start's resume) runs: Dispatchers.IO in production (AgentModule), never the
     * main thread. The default runs it in place, for tests that drive the applier on a test scheduler.
     */
    private val io: CoroutineDispatcher = Dispatchers.Unconfined,
    /**
     * Called with each kiosk the device has just been locked into (not a repeat of the kiosk it is in): production
     * queues its background image's download ([KioskBackgroundPrefetchWorker]), so the image is ready before the
     * launcher next shows. Must not block.
     */
    private val onEntered: (KioskApplyPayload) -> Unit = {},
    /**
     * Called once the kiosk is left (its state cleared): production cancels its background image's prefetch, so an
     * image nothing shows any more isn't downloaded or retried. Must not block.
     */
    private val onExited: () -> Unit = {},
    /** Which boot this is (Settings.Global.BOOT_COUNT): written into a journal entry, for the logs. */
    private val bootId: () -> Long = { 0L },
    /** The setup wizard, which [returnToKiosk] leaves a configured kiosk waiting for. The default is for tests. */
    private val userSetup: UserSetup = UserSetup.Complete,
    /** Answers permission requests and protects the kiosk apps while in kiosk. The default is for tests: none. */
    private val guard: KioskGuard = KioskGuard.none(),
    /**
     * Queues the net ([homeNet]) and returns once the queue is durable: before a kiosk is saved or shown, so a death
     * after that still has a run that locks it or claims HOME. The default is for tests: none.
     */
    private val queueNet: suspend () -> Unit = {},
    /** Whether lock task is active now ([KioskController.isLocked]). Last, so a trailing lambda can only be this. */
    private val isLockTaskActive: () -> Boolean,
) {
    private val mutex = Mutex()

    /**
     * The kiosk this applier wrote last, or is entering ([saved] false: its allowlist is set, its save not done). Not a
     * data class: each write is published, also a new image URL, which a payload's equality leaves out.
     */
    private class Written(val kiosk: KioskApplyPayload?, val saved: Boolean = true)

    private val written = MutableStateFlow<Written?>(null)

    /**
     * The kiosk the launcher draws. Only this applier writes the kiosk store, and it publishes each write once done, so
     * from its first write in this process the last one is drawn; before that, the store. Not the store throughout: a
     * [KioskStateStore.flow] collector hears a save a moment late, and would apply the kiosk before it (or none, which
     * ends the lock) again meanwhile.
     */
    fun shown(): Flow<KioskApplyPayload?> =
        combine(written, store.flow()) { w, saved -> if (w == null) saved else w.kiosk }

    /** See [lastGuardResult]. */
    @Volatile
    private var guardResult: KioskResult = KioskResult.Ok
    /** True once this process has asserted statusBarDisabled without failure (reset on fresh process / failure). */
    @Volatile
    private var statusBarAsserted: Boolean = false
    /** True when restoring statusBarDisabled = false failed; retried on the next outside-kiosk reconcile. */
    @Volatile
    private var statusBarRestorePending: Boolean = false
    /** Sets Safe Mode per [safeModeBlocked] from [safeMode]; see [KioskSafeMode]. */
    private val safeModeSetter = KioskSafeMode(kiosk, safeMode)

    suspend fun enter(p: KioskApplyPayload): KioskResult = mutex.withLock { enterLocked(p) }

    /** [reassert]: skip the "already in this kiosk" short-circuit (a relock after a cut-off exit). */
    private suspend fun enterLocked(p: KioskApplyPayload, reassert: Boolean = false): KioskResult {
        val current = store.load()
        val pending = withContext(io) { journal.pending() }
        return when {
            !reassert && p.sameKioskAs(current) && isLockTaskActive() -> stayIn(p, current, pending)
            !supersede(pending, reassert) -> KioskResult.Failed("kiosk exit journal not writable")
            else -> lockIn(p, current, pending)
        }
    }

    /**
     * Already in this kiosk: no re-entry or relaunch, but re-assert the volume lock and the Safe Mode block (either may
     * have failed before).
     */
    private suspend fun stayIn(
        p: KioskApplyPayload,
        current: KioskApplyPayload?,
        pending: ExitJournal.Pending?,
    ): KioskResult {
        // An entry of the kiosk the system locked at boot is one on purpose: the setup wait no longer releases it.
        markEntered()
        // Re-asserted first: anything changed out of band (a policy another tool reset) is put right. Its result is
        // the guard's own ([lastGuardResult]), never the kiosk's: the kiosk is up whatever the guard could set.
        guardFor(targetOf(p), p.pinPackage)
        // Only an entry that is there is settled: no disk write on every entry. Either way HOME is claimed if it isn't
        // ours: a death after the lock, before its lock-change run, left it unclaimed.
        val locked = if (pending != null) settleUnderSameKiosk(p, pending) else KioskResult.Ok
        if (pending == null) homeOnceLockedLocked()
        // The same kiosk, perhaps with a new look (colours, image, fit, focal point, or the image at a new URL): saved
        // in place, the launcher redraws it; nothing is entered or relaunched.
        if (!sameLook(current, p)) {
            store.save(p)
            written.value = Written(p)
            entered(p)
        } else if (written.value?.let { !sameLook(it.kiosk, p) } == true) {
            written.value = Written(p) // saved by an entry cut off just after its save, which put back what was drawn
        }
        setStatusBarBestEffort(shouldDisableStatusBar(p), "stay in kiosk")
        return applySafeMode(applyVolume(p, locked))
    }

    private fun sameLook(a: KioskApplyPayload?, b: KioskApplyPayload): Boolean =
        a == b && a?.theme?.backgroundImage?.url == b.theme.backgroundImage?.url

    /**
     * Lock task is on in this very kiosk, but an exit was cut off, or a relock failed partway (lock task back on, the
     * allowlist or the HOME preference perhaps not): the kiosk's policies are put back, the same steps as [lockIn]
     * without the relaunch, and only then is the entry cleared. First marked "settle in kiosk", as [supersede] does,
     * so a death meanwhile relocks; a lock that fails keeps it for the next start.
     */
    private suspend fun settleUnderSameKiosk(p: KioskApplyPayload, pending: ExitJournal.Pending): KioskResult {
        supersede(pending, reassert = true)
        val r = lockTo(p)
        if (r == KioskResult.Ok) {
            showAndClaim(show = false)
            clearJournal("re-entry of the kiosk it was exiting")
        } else {
            warn("locking the kiosk again under its cut-off exit failed: $r; tried again at next start")
        }
        return r
    }

    /**
     * Entering supersedes an exit a process death cut off, but the entry is cleared only once this kiosk is allowed and
     * saved ([lockIn]): until then a death must leave something for the next start to settle. So it is first marked
     * "settle in kiosk" (never finish: the device is being put in a kiosk, not taken out), which relocks whichever
     * kiosk is saved when the process died. False when the mark can't be made durable for a new kiosk, which is then
     * refused (the old entry could otherwise be finished as an exit); a relock ([reassert]) goes on regardless,
     * locking is fail-closed.
     *
     * Why a relock goes on with an unmarked entry: refusing it would leave the live device half out of kiosk (a
     * refused exit may already have dropped the allowlist), to guard against a second fault (a death before the lock
     * lands). What that death leaves is the entry exactly as its exit wrote it: an exit that was authorized (a
     * remote `kiosk.exit`, `config.apply` kiosk-off, or the right PIN), which the next start finishes only while that
     * kiosk (or none) is saved and the configuration is kiosk-off ([ExitJournal.decide]), i.e. only where the server
     * wants the device out. It is finished with its own options, so an unforced exit asks the controller again and
     * relocks if it is refused again, and its attempt is counted first, so it is tried once. The same holds under
     * [stayIn].
     */
    private suspend fun supersede(pending: ExitJournal.Pending?, reassert: Boolean): Boolean {
        if (pending == null || pending.failed || withContext(io) { journal.begin(pending.copy(failed = true)) }) {
            return true
        }
        warn("could not mark a cut-off kiosk exit as superseded")
        return reassert
    }

    private suspend fun lockIn(
        p: KioskApplyPayload,
        current: KioskApplyPayload?,
        pending: ExitJournal.Pending?,
    ): KioskResult {
        // Before the lock: no kiosk app runs locked unguarded. A switch protects the old kiosk's apps and the new
        // one's until the new one is locked and saved. A guard that fails in part doesn't stop the kiosk: it is
        // reported apart ([lastGuardResult]), and armed again at the next apply, boot or lock-task change.
        val armed = guarded { arm(targetOf(p)) }
        // Saved once its allowlist is set and the net is queued, before the launcher is shown: a launcher restarted
        // after a death then finds the kiosk and keeps the lock (one that found none stopped it), and a kiosk that
        // never locks is healed by the net. HOME waits for the lock ([homeOnceLocked]).
        val before = written.value
        var settled = false
        val r = try {
            lockTo(p).let { locked ->
                if (locked != KioskResult.Ok) return@let locked
                // Only now may its apps run locked: drawn before, a single-app kiosk's app could be refused its
                // start.
                written.value = Written(p, saved = false)
                netQueued().also {
                    if (it == KioskResult.Ok) {
                        saveEntered(p, pending)
                        setStatusBarBestEffort(shouldDisableStatusBar(p), "enter kiosk")
                        showAndClaim(show = true)
                    }
                }
            }.also { settled = true }
        } finally {
            // Cut off before the save: what was drawn before. Not the store, which may not have heard it yet.
            if (!settled && written.value?.saved == false) written.value = before
        }
        if (r == KioskResult.Ok) {
            guardResult = firstFailure(armed, guarded { commit(targetOf(p)) })
            entered(p)
            return applySafeMode(applyVolume(p, r))
        }
        // A marked entry, if any, is kept: the next start settles it in kiosk (or, with no kiosk saved, drops it and
        // releases HOME, as below).
        if (current == null) {
            home.setClaimEnabled(false) // never leave a non-kiosk device claiming HOME
            // Nor with the allowlist the failed entry may have set: lock task's allowlist is the evidence that a kiosk
            // is active when its saved state is lost (AgentDataStores), so a half entry must not leave one behind.
            kiosk.exit()
            setStatusBarBestEffort(false, "failed kiosk entry")
            written.value = Written(null) // drawn as none only once no allowlist is left to lock it
            disarmOnceUnlocked(targetOf(p))
        } else {
            // A device in kiosk stays in it: the failed entry may already have replaced the allowlist, so put back the
            // kiosk it had, and keep HOME, or a restart would boot to the phone's own launcher.
            // Only once it is back does the guard stop protecting the failed entry's apps.
            val back = lockTo(current) == KioskResult.Ok
            written.value = Written(current) // drawn again only once its allowlist is back
            if (back) {
                setStatusBarBestEffort(shouldDisableStatusBar(current), "restore kiosk")
                showAndClaim(show = false)
                guarded { commit(targetOf(current)) }
            }
            applySafeMode(r) // its result is r again, already Failed: the device keeps its kiosk and the block
        }
        return r
    }

    /**
     * In kiosk now, so saved even if the volume lock fails later (reported, and [stayIn] re-asserts it). Marked entered
     * before the save reaches the launcher.
     */
    private suspend fun saveEntered(p: KioskApplyPayload, pending: ExitJournal.Pending?) {
        markEntered()
        store.save(p)
        written.value = Written(p)
        // Its allowlist set and saved: nothing is left to settle (the lock and HOME follow, or the net does). Not
        // before: see [supersede].
        if (pending != null) clearJournal("kiosk locked")
    }

    /** A kiosk locked in on purpose this run ([UserSetup.entered]): on [io], written once. */
    private suspend fun markEntered() = withContext(io) {
        runCatching { if (!userSetup.enteredThisRun()) userSetup.entered() }.onFailure { warn("kiosk entry mark: $it") }
    }

    private fun enteredThisRun(): Boolean = runCatching { userSetup.enteredThisRun() }.getOrDefault(false)

    /** Whether the configuration's kiosk waits for the setup wizard ([UserSetup.kioskWaits], which arms the wait). */
    private fun waitsForSetup(): Boolean =
        desiredKioskOn() && runCatching { userSetup.kioskWaits() }.getOrDefault(false)

    /** Hands on a kiosk just entered; guarded, so it can never skip the volume lock or the Safe Mode block after it. */
    private fun entered(p: KioskApplyPayload) {
        runCatching { onEntered(p) }.onFailure { warn("kiosk entry hand-on failed: $it") }
    }

    /** The kiosk's allowlist and lock-task features. HOME follows the lock ([showAndClaim]). */
    private fun lockTo(p: KioskApplyPayload): KioskResult {
        val features = lockTaskFeatures(
            KioskToggles(
                home = p.features.home, recents = p.features.recents, notifications = p.features.notifications,
                systemInfo = p.features.systemInfo, keyguard = p.features.keyguard, lockButtons = p.features.lockButtons,
            ),
        )
        return kiosk.enter(homeComponent, (p.allowedPackages + listOfNotNull(p.pinPackage)).distinct(), features)
    }

    /**
     * HOME at once when lock task is on; otherwise (or with [show]) the launcher is shown, and the run its lock queues
     * ([homeOnceLocked]) claims HOME. Never before the lock: the enable and the claim each announce a HOME change,
     * which some apps answer with their own UI while lock task is off (#344).
     */
    private suspend fun showAndClaim(show: Boolean) {
        if (show || !isLockTaskActive()) home.showLauncher()
        homeOnceLockedLocked()
    }

    /**
     * HOME for the saved kiosk once lock task is on: the alias enabled and HOME claimed. Run after every lock change,
     * by the net ([KioskGuardWorker]), and at once by a path that finds the kiosk locked. Nothing while unlocked, with
     * no kiosk saved, while the kiosk waits for the setup wizard, or with an exit pending (its resume finishes it).
     */
    suspend fun homeOnceLocked(): Unit = withContext(io) { mutex.withLock { homeOnceLockedLocked() } }

    private suspend fun homeOnceLockedLocked() {
        if (!isLockTaskActive() || store.load() == null) return
        if (!setupHolds() && !exitPending()) claimHome()
    }

    /**
     * The net, run a while after an entry or a return showed the launcher. Locked: [homeOnceLocked]. Still unlocked
     * with the screen [usable]: shown again, and with [failClosed] (usable at the run before too) HOME is claimed
     * anyway, since a claimed HOME opens the kiosk, which locks at its start. True when it should look again later.
     */
    suspend fun homeNet(usable: Boolean, failClosed: Boolean): Boolean = withContext(io) {
        mutex.withLock {
            when {
                isLockTaskActive() -> false.also { homeOnceLockedLocked() }
                store.load() == null || exitPending() -> false
                setupHolds() -> false.also { holdForSetupLocked() } // #295: no HOME over the setup wizard
                !failClosed -> true.also { if (usable) home.showLauncher() }
                else -> false.also {
                    warn("kiosk saved but lock task still off: HOME claimed unlocked (fail closed)")
                    home.showLauncher()
                    claimHome()
                }
            }
        }
    }

    /** The net queued, or a failure: an entry without it stays unhealed if it never locks ([lockIn] backs out). */
    @Suppress("TooGenericExceptionCaught") // WorkManager's database may refuse the write
    private suspend fun netQueued(): KioskResult = try {
        queueNet()
        KioskResult.Ok
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        KioskResult.Failed("kiosk HOME net not queued: ${e.message ?: e.javaClass.simpleName}")
    }

    /** Silent when HOME is ours already (an owned HOME is enabled and claimed): a repeat makes no system call. */
    private fun claimHome() {
        if (home.ownsHome()) return
        home.setClaimEnabled(true) // first: a claim on a disabled alias leaves HOME with the phone's own launcher
        val r = kiosk.claimHome(homeComponent)
        if (r is KioskResult.Failed) warn("kiosk HOME claim failed: ${r.reason}; claimed again at the next lock change")
    }

    /** An entry mark that can't be read counts as entered: not held, so the guard stays armed and the kiosk enters. */
    private fun setupHolds(): Boolean =
        waitsForSetup() && !runCatching { userSetup.enteredThisRun() }.getOrDefault(true)

    /** An exit not superseded by an entry ([supersede] marks those failed): [resumeInterruptedExit] finishes it. */
    private suspend fun exitPending(): Boolean = withContext(io) { journal.pending() }?.failed == false

    /** In kiosk: block Safe Mode unless the configuration allows it ([safeModeBlocked]). */
    private fun applySafeMode(entered: KioskResult): KioskResult =
        when (val s = safeModeSetter.set(inKiosk = true)) {
            is KioskResult.Failed -> s
            else -> entered
        }

    /**
     * Set Safe Mode to what [safeModeBlocked] says for the kiosk saved now and the configuration's setting.
     * `config.apply` calls it after its policies and kiosk (including the boot re-apply), so a key that stops being
     * managed, or a kiosk that ends, lifts a block nothing asks for any more. The setting comes from [safeMode], the
     * same source `kiosk.enter` and `kiosk.exit` read: one answer, whichever path asks.
     */
    suspend fun syncSafeMode(): KioskResult = mutex.withLock {
        safeModeSetter.set(inKiosk = store.load() != null)
    }

    /** Volume is its own opt-in (it mutes the device); anything else releases a lock set earlier. */
    private fun applyVolume(p: KioskApplyPayload, entered: KioskResult): KioskResult =
        when (val v = kiosk.setVolumeLocked(p.features.lockVolume == true)) {
            is KioskResult.Failed -> v
            else -> entered
        }

    /**
     * Hide the status bar around lock-task transitions unless the kiosk explicitly opts into system info or
     * home + notifications (matching [lockTaskFeatures], where notifications require home).
     */
    private fun shouldDisableStatusBar(p: KioskApplyPayload): Boolean =
        p.features.systemInfo != true && !(p.features.home == true && p.features.notifications == true)

    /**
     * Best-effort status-bar write: logs any failure or exception without failing kiosk entry or bricking an exit,
     * setup-wizard hold, or boot recovery. Tracks failure in memory so resume/reconcile paths can retry.
     */
    private fun setStatusBarBestEffort(disabled: Boolean, context: String) {
        val result = runCatching { kiosk.setStatusBarDisabled(disabled) }.getOrElse {
            warn("kiosk status bar ($context, disabled=$disabled) threw: ${it.message ?: it.javaClass.simpleName}")
            statusBarAsserted = false
            statusBarRestorePending = !disabled
            null
        }
        when (result) {
            null -> Unit
            is KioskResult.Failed -> {
                warn("kiosk status bar ($context, disabled=$disabled) failed: ${result.reason}")
                statusBarAsserted = false
                statusBarRestorePending = !disabled
            }
            else -> {
                statusBarAsserted = true
                statusBarRestorePending = false
            }
        }
    }

    /**
     * THE kiosk exit. Every path goes through here (`kiosk.exit`, `config.apply` kiosk-off and the on-device
     * admin-PIN exit), so the volume lock, which survives reboots and mutes the device, is always released with it,
     * and the kiosk's Safe Mode block is lifted (unless the configuration itself blocks Safe Mode).
     * A crash loop never exits: the launcher holds in kiosk instead (KioskLauncherActivity).
     *
     * @param handBackHome release the HOME claim and show the OEM launcher (false: the agent stays HOME).
     * @param force clear local state and the volume lock even when the controller could not exit (on-device exits:
     *   the user must get out).
     * @param expected the kiosk this exit was authorized for (the on-device PIN exit: the kiosk its PIN was checked
     *   against). Checked inside the lock, so an exit that waited behind the entry of another kiosk (a `kiosk.enter`
     *   or `config.apply` landing as the PIN was submitted) is refused with [EXIT_SUPERSEDED] and leaves that kiosk
     *   untouched. A new look for the same kiosk ([sameKioskAs]) doesn't change it. Null: exit whatever kiosk is
     *   saved (`kiosk.exit`, `config.apply` kiosk-off).
     * @param beforeSteps run inside the lock, in the caller's context, once the exit is going ahead (its journal
     *   entry committed) and before its first step (the launcher leaves lock task here, so the OEM home can come up);
     *   never for a refused exit, whether refused for another kiosk or for an entry that couldn't be written.
     */
    suspend fun exit(
        handBackHome: Boolean = true,
        force: Boolean = false,
        expected: KioskApplyPayload? = null,
        beforeSteps: () -> Unit = {},
    ): KioskResult = mutex.withLock {
        if (expected != null && !expected.sameKioskAs(store.load())) {
            warn("kiosk exit refused: the kiosk it was asked for has been replaced")
            return@withLock KioskResult.Failed(EXIT_SUPERSEDED)
        }
        exitLocked(handBackHome, force, beforeSteps = beforeSteps)
    }

    private suspend fun exitLocked(
        handBackHome: Boolean,
        force: Boolean,
        /** A start finishing a cut-off exit: its entry, its attempt counted. */
        resumed: ExitJournal.Pending? = null,
        /** See [exit]: only once the entry is committed. */
        beforeSteps: () -> Unit = {},
    ): KioskResult {
        val entry = resumed
            ?: ExitJournal.Pending(handBackHome, force, ExitJournal.fingerprint(store.load()), boot = bootId())
        // No durable entry, no exit: a death between its steps would leave a half-exited kiosk nothing settles (the
        // same rule as PinAttemptStore). Nothing has been touched yet, so the device simply stays in kiosk.
        if (!withContext(io) { journal.begin(entry) }) {
            warn("kiosk exit not started: its journal entry could not be written")
            return KioskResult.Failed("kiosk exit journal not writable")
        }
        var completed = false
        try {
            beforeSteps()
            return exitSteps(handBackHome, force).also { completed = true }
        } finally {
            // A step threw with the agent running (not a process death): the entry stays, marked, and the next start
            // settles it in kiosk instead of finishing it later.
            if (!completed && !withContext(NonCancellable + io) { journal.begin(entry.copy(failed = true)) }) {
                warn("kiosk exit step threw and its entry could not be marked; the next start settles it as written")
            }
        }
    }

    private suspend fun exitSteps(handBackHome: Boolean, force: Boolean): KioskResult {
        val r = kiosk.exit()
        if (r != KioskResult.Ok && !force) {
            // Refused, but maybe partway (the allowlist already dropped when a later step failed): settle in kiosk
            // by locking the saved kiosk again, so the device is in the kiosk its state says.
            val saved = store.load()
            if (saved != null) relock(saved, "exit refused") else clearJournal("exit refused, no kiosk saved")
            return r
        }
        kiosk.setVolumeLocked(false) // best effort: lift the kiosk's volume lock (and its mute)
        setStatusBarBestEffort(false, "exit kiosk") // anti-lockout: DPMS re-applies true once lock task ends
        val exiting = store.load()
        store.save(null)
        written.value = Written(null)
        // After the state is cleared, so a death from here on is finished by the next start's reconcile (no kiosk
        // saved, the record still there), never re-armed as a new kiosk that would take the auto-grant as the prior
        // policy. Only once lock task has ended, even when forced.
        // Its failure is not the exit's: the device is out of kiosk. It is logged, kept for the next reconcile, and
        // reported by config.apply on its own key. Not cancellable: cut off here, HOME would stay claimed.
        withContext(NonCancellable) { disarmOnceUnlocked(exiting?.let(::targetOf).orEmpty()) }
        // Guarded: queuing the prefetch's cancel must never skip the Safe Mode lift, the HOME release or the clear.
        runCatching { onExited() }.onFailure { warn("kiosk exit hand-on failed: $it") }
        safeModeSetter.set(inKiosk = false) // best effort, like the volume lock
        if (handBackHome) {
            home.setClaimEnabled(false)
            home.showOemHome()
        }
        clearJournal("exit finished")
        return r
    }

    /**
     * Makes the guard match the device: armed while a kiosk is saved, lock task is active, or the allowlist is set
     * (any allowlisted app can start lock task again); disarmed otherwise. A saved kiosk that waits for the setup
     * wizard with lock task off is outside kiosk: its allowlist is cleared first, and only a clear that took disarms.
     * Run at boot, after an agent update, when the kiosk HOME starts, when lock task is entered or left (whatever
     * started or stopped it), after an app is installed, and by `config.apply`.
     */
    suspend fun reconcileGuard(): KioskResult = withContext(io) { mutex.withLock { reconcileGuardLocked() } }

    private suspend fun reconcileGuardLocked(): KioskResult {
        val saved = store.load()
        val held = heldForSetup(saved) && clearedForSetup()
        val allowlist = kiosk.allowedPackages()
        // An allowlist that can't be read (null) is no evidence either way: the guard stays as it is.
        val wanted = !held && (saved != null || isLockTaskActive() || allowlist.orEmpty().isNotEmpty() ||
            (allowlist == null && guard.armed()))
        if (!wanted) {
            if (statusBarRestorePending) setStatusBarBestEffort(false, "retry restore")
            return firstFailure(guarded { settleOutsideKiosk() }, baseline(held))
        }
        // With no kiosk saved either, which apps are the kiosk's is unknown: none is let go.
        val known = saved != null || allowlist != null
        return guardFor(saved?.let(::targetOf).orEmpty() + allowlist.orEmpty(), saved?.pinPackage, known)
    }

    /**
     * Runs [block] with no kiosk operation in progress and none able to start: `device.wipe` lifts Factory reset:
     * Block for the wipe, and the guard (which sets it in kiosk) must not put it back before the wipe call.
     */
    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }

    /**
     * A kiosk is saved but lock task is off (an agent update replaced the process that held it, or the device was
     * left on another screen): start the kiosk HOME, which arms the guard and locks again. A Device Owner may start
     * it from the background. True when it was started. Run right after an agent update and at boot.
     *
     * Not while the configuration sets a kiosk and setup isn't finished: that kiosk waits for the wizard ([UserSetup]),
     * also one saved by an agent from before the wait, which covered the wizard (#295).
     */
    suspend fun returnToKiosk(): Boolean = withContext(io) {
        mutex.withLock {
            val saved = store.load()
            val away = saved != null && !isLockTaskActive() && !waitsForSetup()
            if (saved != null && !isLockTaskActive() && !away) holdForSetupLocked()
            if (away) {
                warn("kiosk saved but lock task is off: showing the kiosk again")
                setStatusBarBestEffort(shouldDisableStatusBar(saved), "return to kiosk")
                // The pinned app's task from before may hold a screen that isn't the kiosk's: started afresh, then
                // HOME (which locks and brings it forward). The claim stays from the entry; the lock's run checks it.
                saved.pinPackage?.let(home::relaunchCleared)
                // Shown even without its net: showing it is what locks.
                (netQueued() as? KioskResult.Failed)?.let { warn(it.reason) }
                home.showLauncher()
            }
            away
        }
    }

    /**
     * The launcher's check before it locks a saved kiosk, even one the system locked at boot: true when it waits for
     * the setup wizard. Then [unlock] stops lock task and, once that reads off ([unlockSeen]), the kiosk is held
     * ([holdForSetupLocked]), under the lock an entry takes: an entry meanwhile comes after, and locks again. A kiosk
     * the launcher is about to lock gets the guard armed and its allowlist set again (a wait cleared it), in that
     * order, and is marked entered. Unlock, wait and hold aren't cancellable: a launcher stopped in between would
     * leave lock task off with the guard armed. Its cancellation is thrown once the hold is done.
     */
    suspend fun armSetupWait(unlock: suspend () -> Unit = {}): Boolean = withContext(io) {
        // An entry under way locks on purpose, and holds the lock until it is saved.
        when {
            written.value?.saved == false -> false
            enteredThisRun() -> false.also { reassertStatusBarOnResume() }
            else -> mutex.withLock {
                waitsForSetup().also { waits ->
                    if (waits) {
                        withContext(NonCancellable) {
                            unlock()
                            if (!unlockSeen()) {
                                warn("lock task still on after the launcher's stop: its exit settles the guard")
                            }
                            holdForSetupLocked()
                        }
                    } else {
                        store.load()?.let { saved ->
                            if (!enteredThisRun()) {
                                relockLocked(saved)
                            } else if (!statusBarAsserted) {
                                setStatusBarBestEffort(shouldDisableStatusBar(saved), "resume kiosk")
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * On a same-boot restart (or after a failed status-bar write during entry), reassert the saved kiosk's
     * status-bar policy before the launcher enters lock task.
     */
    private suspend fun reassertStatusBarOnResume() {
        if (statusBarAsserted) return
        mutex.withLock {
            if (!statusBarAsserted) {
                store.load()?.let { setStatusBarBestEffort(shouldDisableStatusBar(it), "resume kiosk") }
            }
        }
    }

    /**
     * Lock task reads off a moment after the launcher's stop returns: waits for it, at most [UNLOCK_WAIT_MS], so the
     * hold settles the guard now rather than on lock task's exit callback, which can come many seconds late at boot.
     */
    private suspend fun unlockSeen(): Boolean =
        withTimeoutOrNull(UNLOCK_WAIT_MS) { while (isLockTaskActive()) delay(UNLOCK_POLL_MS) } != null

    /** The guard armed first, as [lockIn] does, then the allowlist; marked entered only once that is set. */
    private suspend fun relockLocked(saved: KioskApplyPayload) {
        reconcileGuardLocked() // not held now: arms
        val r = lockTo(saved)
        if (r == KioskResult.Ok) {
            setStatusBarBestEffort(shouldDisableStatusBar(saved), "relock kiosk")
            markEntered()
        } else {
            warn("kiosk allowlist not set before the lock: $r")
        }
    }

    /**
     * A configuration's kiosk waits for the setup wizard ([UserSetup]): HOME is released while a kiosk is saved but
     * not locked, or the kiosk HOME an older agent claimed would lock over the wizard at the next HOME press or boot.
     * Not for a kiosk entered this run.
     */
    suspend fun holdForSetup(): Unit = withContext(io) {
        mutex.withLock { if (!isLockTaskActive()) holdForSetupLocked() } // a locked kiosk: the launcher's check decides
    }

    /**
     * HOME released, then, with lock task off, the allowlist cleared and the guard settled ([reconcileGuardLocked]).
     * A lock that still reads on is left to lock task's exit callback, which reconciles too.
     */
    private suspend fun holdForSetupLocked() {
        if (enteredThisRun()) return
        if (store.load() == null) {
            setStatusBarBestEffort(false, "hold for setup")
        } else {
            warn("kiosk saved but the setup wizard isn't finished: HOME released, the kiosk waits for it")
            home.setClaimEnabled(false)
            if (!isLockTaskActive()) reconcileGuardLocked()
            setStatusBarBestEffort(false, "hold for setup")
        }
    }

    /** A saved kiosk held for the setup wizard, lock task off: read first, so a locked kiosk never starts a wait. */
    private fun heldForSetup(saved: KioskApplyPayload?): Boolean =
        !isLockTaskActive() && saved != null && setupHolds()

    /**
     * The allowlist cleared for a kiosk held for the setup wizard, so nothing can lock while the guard is off. True
     * only when the clear returned Ok (below API 26 the allowlist always reads empty) and nothing reads allowlisted.
     */
    private fun clearedForSetup(): Boolean =
        (kiosk.exit() == KioskResult.Ok && kiosk.allowedPackages().isNullOrEmpty()).also {
            if (!it) warn("kiosk guard kept: the allowlist wasn't cleared for the setup wait")
        }

    /** Whether a kiosk operation is running now (tests wait for it rather than for a fixed time). */
    val busy: Boolean get() = mutex.isLocked

    /** Whether [pkg] is a kiosk app the guard protects now (its uninstall is blocked). */
    fun protectsApp(pkg: String): Boolean = guard.protects(pkg)

    /**
     * Arms the guard for the kiosk apps [target] and, when they are all of them ([known]), settles it on them;
     * [pinned]: the kiosk's pinned app, if any.
     */
    private suspend fun guardFor(target: Set<String>, pinned: String?, known: Boolean = true): KioskResult {
        // Locked already when the guard first arms (an agent updated in kiosk): the task may hold a screen opened
        // before there was a guard. The pinned app is started once afresh, clearing its task.
        val unguardedLock = !guard.armed() && isLockTaskActive()
        val armed = guarded { arm(target) }
        val r = if (known) firstFailure(armed, guarded { commit(target) }) else armed
        if (unguardedLock && guard.armed() && pinned != null) {
            warn("kiosk guard armed on a locked device: starting the pinned app afresh")
            home.relaunchCleared(pinned)
        }
        guardResult = r
        return r
    }

    /**
     * The guard's result at the last kiosk entry or re-assert: `config.apply` reports it on its own key, apart from the
     * kiosk's (a step only the device can fix is never the kiosk failing).
     */
    fun lastGuardResult(): KioskResult = guardResult

    /**
     * Disarms the guard, but only once lock task is observed ended and nothing is allowlisted: a forced exit whose
     * controller call failed may have left the task locked, and the guard must hold for as long as the kiosk does.
     * Otherwise the guard stays armed, and lock task's end
     * ([reconcileGuard], from the lock-task callback) disarms it.
     */
    private suspend fun disarmOnceUnlocked(kioskApps: Set<String>): KioskResult {
        if (isLockTaskActive() || kiosk.allowedPackages()?.isEmpty() != true) {
            warn("kiosk guard kept: lock task has not ended yet")
            return KioskResult.Ok
        }
        return firstFailure(guarded { disarm(kioskApps) }, baseline())
    }

    /**
     * [KioskGuard.settleBaseline], only with no kiosk saved (or one [held] for the setup wizard), lock task off, and
     * the allowlist read and empty.
     */
    private suspend fun baseline(held: Boolean = false): KioskResult {
        val outside = (held || store.load() == null) && !isLockTaskActive() &&
            kiosk.allowedPackages()?.isEmpty() == true
        return if (outside) guarded { settleBaseline() } else KioskResult.Ok
    }

    /** The kiosk's apps (the guard leaves the agent's own package out). */
    private fun targetOf(p: KioskApplyPayload): Set<String> = (p.allowedPackages + listOfNotNull(p.pinPackage)).toSet()

    /**
     * Runs a guard operation off the main thread (it reads every app's grant states on a first arm and a disarm).
     * Unsupported (not the Device Owner) is no failure here: the kiosk itself reports that. A throw is a failure.
     */
    @Suppress("TooGenericExceptionCaught") // a guard step's own bug is its failure, never the kiosk's crash
    private suspend fun guarded(op: KioskGuard.() -> KioskResult): KioskResult = withContext(io) {
        try {
            guard.op().takeUnless { it == KioskResult.Unsupported } ?: KioskResult.Ok
        } catch (e: Exception) {
            KioskResult.Failed("kiosk guard: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** The first failure among [results], else Ok. */
    private fun firstFailure(vararg results: KioskResult): KioskResult =
        results.firstOrNull { it is KioskResult.Failed }
            ?: results.firstOrNull { it != KioskResult.Ok }
            ?: KioskResult.Ok

    /**
     * At start (the kiosk launcher, the boot re-apply): settle an exit that began but was cut off (process death
     * between its steps). It is finished, with its original options, only for the same kiosk it was exiting and only
     * while the server's configuration is kiosk-off; with the configuration kiosk-on the saved kiosk is locked again;
     * an entry for another kiosk (one entered since) or one that can't be read is dropped. Fails closed: when unsure,
     * the device stays (or goes back) in kiosk. True when an exit was finished.
     */
    suspend fun resumeInterruptedExit(): Boolean = withContext(io) {
        mutex.withLock { resumeLocked() }
    }

    /** Off the main thread ([io]); reads the configuration only when an entry is there. */
    private suspend fun resumeLocked(): Boolean {
        val pending = journal.pending() ?: return false
        val saved = store.load()
        return when (ExitJournal.decide(pending, saved, desiredKioskOn)) {
            ExitJournal.Resume.NONE -> false
            ExitJournal.Resume.FINISH -> {
                // The attempt is counted before the first step: if this start dies or throws too, the next one
                // settles in kiosk rather than trying again.
                exitLocked(pending.handBackHome, pending.force, pending.copy(attempts = pending.attempts + 1))
                true
            }
            ExitJournal.Resume.ROLL_BACK -> {
                relock(checkNotNull(saved), "configuration still sets a kiosk")
                false
            }
            ExitJournal.Resume.DISCARD -> {
                if (saved != null) {
                    relock(saved, "entry not for the kiosk saved now, or unreadable")
                } else {
                    // The state is already cleared: release HOME too, as a finished exit would (no kiosk to keep),
                    // unless the configuration sets a kiosk, whose re-apply then claims it again anyway.
                    if (!desiredKioskOn()) {
                        home.setClaimEnabled(false)
                        setStatusBarBestEffort(false, "dropped interrupted exit")
                    }
                    warn("interrupted kiosk exit dropped: no kiosk saved")
                    clearJournal("no kiosk saved")
                }
                false
            }
        }
    }

    /** At agent start: drop a volume lock left behind (e.g. by an interrupted exit) unless the kiosk wants it. */
    suspend fun releaseStaleVolumeLock(): Unit = mutex.withLock {
        if (store.load()?.features?.lockVolume != true) kiosk.setVolumeLocked(false)
    }

    /**
     * At agent start (boot / self-update) and on kiosk-off `config.apply`: restore the status bar unless a persisted
     * kiosk wants it disabled and is not held for the setup wizard. Prevents AOSP DevicePolicyManagerService from
     * leaving the notification shade locked after a crash, failed exit write, or reboot without kiosk.
     */
    suspend fun releaseStaleStatusBar(): Unit = withContext(io) {
        mutex.withLock {
            val saved = store.load()
            if (saved == null || !shouldDisableStatusBar(saved) || setupHolds()) {
                setStatusBarBestEffort(false, "stale status bar")
            }
        }
    }

    /**
     * Lock [saved] again after a cut-off exit: allowlist, lock task and HOME claim, as a fresh entry (which clears the
     * journal once the kiosk is locked, never before). A failed relock leaves the device half out of kiosk, so it is
     * logged loudly.
     */
    private suspend fun relock(saved: KioskApplyPayload, why: String) {
        val r = enterLocked(saved, reassert = true)
        if (r == KioskResult.Ok) {
            warn("interrupted kiosk exit not finished ($why): kiosk locked again")
        } else {
            // The device may be half out of kiosk: keep a (failed) entry so the next start tries the relock again.
            val retry = ExitJournal.Pending(true, false, ExitJournal.fingerprint(saved), boot = bootId(), failed = true)
            if (!withContext(io) { journal.begin(retry) }) warn("could not keep the failed relock's journal entry")
            warn("kiosk exit not finished ($why), and locking the kiosk again failed: $r; tried again at next start")
        }
    }

    /**
     * Clears the journal, last: every caller has already done what the entry stood for. A clear that doesn't reach the
     * disk leaves the entry, which the next start settles in kiosk (fail closed), so it is only logged.
     */
    private suspend fun clearJournal(why: String) {
        if (!withContext(io) { journal.end() }) warn("kiosk exit journal not cleared ($why); the next start settles it")
    }

    /** Best effort: logging must not stand in the way (the JVM unit tests have no android.util.Log). */
    private fun warn(message: String) {
        runCatching { Log.w(TAG, message) }
    }

    companion object {
        private const val TAG = "KioskApplier"
        internal const val UNLOCK_WAIT_MS = 2_000L
        private const val UNLOCK_POLL_MS = 50L

        /** [exit]'s reason when the kiosk it was asked for was replaced before it ran: nothing was changed. */
        const val EXIT_SUPERSEDED = "kiosk replaced before the exit ran"
    }

    /** True when a kiosk payload is persisted (device believes it is / should be in kiosk). */
    suspend fun isPersisted(): Boolean = store.load() != null
}
