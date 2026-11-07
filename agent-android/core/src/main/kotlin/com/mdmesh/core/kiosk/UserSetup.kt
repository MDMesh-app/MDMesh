package com.mdmesh.core.kiosk

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import com.mdmesh.core.sync.ConfigReapplyWorker
import com.mdmesh.kiosk.Boot

/**
 * Android's setup wizard, which a kiosk must not cover before it has finished.
 *
 * QR provisioning hands over to the agent partway through the setup wizard: once `ADMIN_POLICY_COMPLIANCE` returns,
 * the wizard goes on to its remaining pages (navigation mode, the OEM's own). The device enrolls and receives its
 * configuration within seconds, so a kiosk entered then covers the wizard before it finishes. The wizard never
 * records setup as complete and resumes at every boot until someone finishes it, which nobody can do from inside
 * the kiosk. A Device Owner cannot mark setup complete itself (`user_setup_complete` is not on
 * `DevicePolicyManager.setSecureSetting`'s allowlist), so a configuration's kiosk waits instead ([kioskWaits]).
 * Only that one: an explicit `kiosk.enter` or Return to kiosk on the device is deliberate and enters at once.
 */
interface UserSetup {
    /**
     * Whether a configuration's kiosk waits for the setup wizard rather than enter now; never once [entered]. While it
     * waits, the configuration is re-applied the moment setup finishes or the wait reaches its cap ([SetupWait]), even
     * across a process restart.
     */
    fun kioskWaits(): Boolean

    /** No wait any more: the kiosk entered or runs, the configuration has none, or it no longer waits. */
    fun endWait()

    /** A kiosk was locked in on purpose: [kioskWaits] is false until the next boot, agent update or kiosk exit. */
    fun entered() = Unit

    /** Whether [entered] was called this boot and agent install, and the kiosk wasn't left since. */
    fun enteredThisRun(): Boolean = false

    /** A device whose setup is always complete: tests, and callers that never wait. */
    object Complete : UserSetup {
        override fun kioskWaits() = false
        override fun endWait() = Unit
    }
}

/**
 * [UserSetup] from `Settings.Secure.USER_SETUP_COMPLETE` (hidden, but `@Readable`, so any app may read it). A wait is
 * remembered by a flag in preferences, so a process killed before setup finishes picks it up again in [resume], which
 * runs at every process start and every heartbeat. It is capped ([SetupWait]): past the cap the kiosk enters over the
 * wizard.
 *
 * The flag only keeps the watch for setup and the cap going. Whether the kiosk waits is decided by each apply and
 * re-apply, under the configuration lock ([com.mdmesh.core.config.ConfigApplier]): a flag set or cleared out of turn
 * (a `kiosk.enter` racing an apply) is put right by the re-apply every release schedules.
 *
 * [entered] is stored as this boot and agent install, so a kiosk outlives its agent's process.
 *
 * @param bootCount [Boot.count], [elapsed] the uptime clock: for [SetupWait]; [bootId] [Boot.id]; set by tests.
 * @param updatedAt when this agent was installed or last updated (`PackageInfo.lastUpdateTime`), set by tests.
 */
@Suppress("TooManyFunctions") // the UserSetup interface, the wait's watch and the entry mark, over one prefs file
class AndroidUserSetup(
    context: Context,
    private val bootCount: () -> Long = { Boot.count(context) },
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val bootId: () -> String? = Boot::id,
    private val updatedAt: () -> Long = {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
    },
) : UserSetup {
    private val context = context.applicationContext

    /** Opened on first use: building this object reads no storage. */
    private val prefs by lazy { this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val wait by lazy { SetupWait(SharedPrefsSetupWaitStore(prefs), bootCount, elapsed) }
    private var observer: ContentObserver? = null // guarded by this

    /** This boot and agent install: [Boot.id], else BOOT_COUNT; null where neither reads (then [inMemory]). */
    private val thisRun by lazy {
        (bootId() ?: bootCount().takeIf { it > 0 }?.toString())?.let { "$it/${updatedAt()}" }
    }

    @Volatile private var inMemory = false

    /**
     * `user_setup_complete`; where that can't be read, `device_provisioned`. Neither readable reads as complete: the
     * kiosk then enters as it always has, never not at all.
     */
    private fun isComplete(): Boolean {
        val resolver = context.contentResolver
        val done = runCatching { Settings.Secure.getInt(resolver, USER_SETUP_COMPLETE) }.getOrNull()
            ?: runCatching { Settings.Global.getInt(resolver, Settings.Global.DEVICE_PROVISIONED) }.getOrNull()
        return done != 0
    }

    override fun kioskWaits(): Boolean {
        val waits = when {
            isComplete() -> false.also { wait.end() }
            enteredThisRun() -> false
            capped() -> false
            else -> true
        }
        if (waits) {
            prefs.edit().putBoolean(KEY_WAITING, true).commit()
            watch()
            if (isComplete()) release() // finished before the watch: the follow-up re-apply enters
        }
        return waits
    }

    /** Also forgets the time waited, unless the wait reached its cap: the kiosk then keeps entering over the wizard. */
    @Synchronized
    override fun endWait() {
        if (!prefs.contains(KEY_QUIET_ADMIN)) { // crash dialogs held back still wait for setup
            observer?.let { context.contentResolver.unregisterContentObserver(it) }
            observer = null
        }
        if (prefs.contains(KEY_WAITING)) prefs.edit().remove(KEY_WAITING).commit()
        wait.end(overToo = false)
    }

    /**
     * The kiosk was left (Exit kiosk, `kiosk.exit`, kiosk off), also while it waited: setup finishing enters nothing,
     * and a kiosk entered again while setup isn't finished waits afresh.
     */
    fun kioskExited() {
        endWait()
        wait.end()
        inMemory = false
        if (prefs.contains(KEY_ENTERED)) prefs.edit().remove(KEY_ENTERED).commit()
    }

    /** Kept in memory, for this process only, where the run can't be read or the mark can't be written. */
    override fun entered() {
        inMemory = true
        val stamp = thisRun ?: return
        val written = prefs.edit().putString(KEY_ENTERED, stamp).commit()
        if (!written) Log.w(TAG, "kiosk entry mark not written: kept for this process only")
    }

    override fun enteredThisRun(): Boolean =
        inMemory || thisRun?.let { prefs.getString(KEY_ENTERED, null) == it } == true

    /**
     * No crash dialogs until setup completes: `DISALLOW_SYSTEM_ERROR_DIALOGS`, set as [admin], closes a crashed app as
     * if "Close app" were tapped. Hiding an OEM's setup app ([EnrollmentHiddenApps]) makes the setup wizard crash when
     * it next loads that app's part of its script (seen on a Lenovo TB311XU). Closed, the wizard restarts on its short
     * provisioned path and finishes, skipping the hidden app's pages, but its "has stopped" dialog would wait for the
     * person enrolling. Lifted as soon as setup completes, so crashes are reported as usual afterwards.
     */
    fun quietUntilComplete(admin: ComponentName) {
        val quiet = runCatching { dpm.addUserRestriction(admin, UserManager.DISALLOW_SYSTEM_ERROR_DIALOGS) }.isSuccess
        if (!quiet) return
        prefs.edit().putString(KEY_QUIET_ADMIN, admin.flattenToString()).commit()
        resume()
    }

    private fun liftQuiet() {
        val admin = prefs.getString(KEY_QUIET_ADMIN, null)?.let(ComponentName::unflattenFromString) ?: return
        runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_SYSTEM_ERROR_DIALOGS) }
        prefs.edit().remove(KEY_QUIET_ADMIN).commit()
    }

    private val dpm get() = context.getSystemService(DevicePolicyManager::class.java)

    /** Whether a configuration's kiosk waits for the setup wizard now, for telemetry: a read, which writes nothing. */
    fun waitsNow(): Boolean = prefs.getBoolean(KEY_WAITING, false) && !isComplete()

    /** The wait is over its cap; logged once, as the wait that was running ends. */
    private fun capped(): Boolean = (wait.check() == 0L).also {
        if (it && prefs.getBoolean(KEY_WAITING, false)) Log.w(TAG, "setup wizard unfinished at the cap: kiosk enters")
    }

    /**
     * A wait left by an earlier process, at every process start and heartbeat (off the main thread): watched again, or
     * released if setup finished while nothing watched or the cap has passed. Nothing at all when no kiosk waits.
     */
    fun resume() {
        if (prefs.contains(KEY_QUIET_ADMIN)) {
            watch()
            if (isComplete()) liftQuiet()
        }
        if (!prefs.getBoolean(KEY_WAITING, false)) return
        watch()
        if (isComplete() || capped()) release()
    }

    /** Registered before the caller's own check, so a completion between the two is not missed. */
    @Synchronized
    private fun watch() {
        if (observer != null) return
        // No handler: called on a binder thread, never the main one.
        observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                if (isComplete()) {
                    liftQuiet()
                    release()
                }
            }
        }.also {
            val resolver = context.contentResolver
            resolver.registerContentObserver(Settings.Secure.getUriFor(USER_SETUP_COMPLETE), false, it)
            resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.DEVICE_PROVISIONED), false, it)
        }
    }

    /**
     * The re-apply decides now (it enters the kiosk, network or not). A follow-up, never dropped for a boot re-apply
     * that is running (and may have deferred the kiosk just before). Scheduled first and the flag cleared last, so a
     * process killed in between still finds the wait at its next start.
     */
    @Synchronized
    private fun release() {
        if (!prefs.getBoolean(KEY_WAITING, false)) return // released already
        ConfigReapplyWorker.scheduleAfterHold(context)
        endWait()
    }

    private companion object {
        const val TAG = "UserSetup"
        const val USER_SETUP_COMPLETE = "user_setup_complete"
        const val PREFS = "user_setup"
        const val KEY_WAITING = "kiosk_waiting"
        const val KEY_ENTERED = "kiosk_entered"
        const val KEY_QUIET_ADMIN = "quiet_admin"
    }
}
