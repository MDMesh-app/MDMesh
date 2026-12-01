package com.mdmesh.core.kiosk

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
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
     * Whether a configuration's kiosk waits for the setup wizard rather than enter now. While it waits, the saved
     * configuration is re-applied the moment setup finishes, even across a process restart.
     */
    fun kioskWaits(): Boolean

    /** A device whose setup is always complete: tests, and callers that never wait. */
    object Complete : UserSetup {
        override fun kioskWaits() = false
    }

    companion object {
        /**
         * The reason reported for a kiosk waiting on the setup wizard. Its start, "setup wizard not finished", is in
         * the contract (config-apply-result.schema.json): the server re-sends at once for it, not after its backoff.
         */
        const val INCOMPLETE = "setup wizard not finished: kiosk enters when it is"
    }
}

/**
 * [UserSetup] from `Settings.Secure.USER_SETUP_COMPLETE` (hidden, but `@Readable`, so any app may read it). The wait
 * is remembered in preferences, so a process killed before setup finishes picks it up again in [resume], which the
 * application calls at every start. It is capped ([SetupWait]): past the cap the kiosk enters over the wizard.
 * Releasing the kiosk only schedules a re-apply: that re-apply reports the kiosk entered ([ConfigApplier]).
 *
 * @param bootCount [Boot.count], [agentBoots] [Boot.agentCount], [elapsed] the uptime clock: for [SetupWait], set by
 *   tests.
 * @param looper where [resume] and the setup observer run: storage, Settings and WorkManager, never the main thread.
 */
class AndroidUserSetup(
    context: Context,
    private val bootCount: () -> Long = { Boot.count(context) },
    private val agentBoots: () -> Long = { Boot.agentCount(context) },
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    looper: Looper? = null,
) : UserSetup {
    private val context = context.applicationContext
    private val handler by lazy { Handler(looper ?: HandlerThread(TAG).apply { start() }.looper) }

    /** Opened on first use: building this object reads no storage. */
    private val prefs by lazy { this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val wait by lazy { SetupWait(SharedPrefsSetupWaitStore(prefs), bootCount, agentBoots, elapsed) }
    private var observer: ContentObserver? = null // guarded by this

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
        if (isComplete()) {
            wait.end()
            return false
        }
        val left = wait.check()
        if (left > 0L) {
            prefs.edit().putBoolean(KEY_WAITING, true).commit()
            ConfigReapplyWorker.scheduleFollowUpIn(context, left) // the cap, if setup is still not finished then
            resume()
        } else {
            Log.w(TAG, "setup wizard still not finished after the wait: the kiosk enters over it")
        }
        return left > 0L
    }

    /**
     * Re-arm a wait left by an earlier process, or re-apply now if setup finished while nothing was watching. Returns
     * at once; the work runs on the setup thread (the application calls it from the main thread at every start).
     */
    fun resume() {
        handler.post(::resumeNow)
    }

    private fun resumeNow() {
        if (!prefs.getBoolean(KEY_WAITING, false)) return
        synchronized(this) {
            if (observer == null) {
                // Registered before the check below, so a completion between the two is not missed.
                observer = object : ContentObserver(handler) {
                    override fun onChange(selfChange: Boolean) {
                        if (isComplete()) reapply()
                    }
                }.also {
                    val resolver = context.contentResolver
                    resolver.registerContentObserver(Settings.Secure.getUriFor(USER_SETUP_COMPLETE), false, it)
                    val provisioned = Settings.Global.getUriFor(Settings.Global.DEVICE_PROVISIONED)
                    resolver.registerContentObserver(provisioned, false, it)
                }
            }
        }
        if (isComplete()) reapply()
    }

    private fun reapply() {
        synchronized(this) {
            val o = observer ?: return // already fired
            context.contentResolver.unregisterContentObserver(o)
            observer = null
        }
        // The re-apply enters the kiosk now, network or not, and has the server re-send the configuration so the
        // console sees it entered: it checks in once it has (ConfigApplier.reapplyPersisted), as a check-in started
        // here would report the state from before. It is a follow-up, never dropped for a boot re-apply that is
        // running (and may have deferred the kiosk just before setup finished). The cap timer has nothing left to do.
        ConfigReapplyWorker.scheduleFollowUp(context)
        ConfigReapplyWorker.cancelFollowUpTimer(context)
        // Only once all of that is scheduled: a process killed before here still finds the wait at its next start.
        prefs.edit().remove(KEY_WAITING).commit()
    }

    private companion object {
        const val TAG = "UserSetup"
        const val USER_SETUP_COMPLETE = "user_setup_complete"
        const val PREFS = "user_setup"
        const val KEY_WAITING = "kiosk_waiting"
    }
}
