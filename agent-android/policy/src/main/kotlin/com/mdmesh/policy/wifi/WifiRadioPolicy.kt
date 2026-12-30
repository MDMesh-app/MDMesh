package com.mdmesh.policy.wifi

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.policy.UserRestrictions

/** The platform surface [WifiRadioPolicy] needs, so its decisions are testable without Android. */
interface WifiRadio {
    fun isEnabled(): Boolean

    /** Switch the radio; false when the platform refused. */
    fun setEnabled(enabled: Boolean): Boolean

    /** True when a validated internet network that is NOT Wi-Fi exists (cellular, Ethernet, ...). */
    fun hasNonWifiInternet(): Boolean
}

/**
 * Connectivity-schedule snapshot supplied to [WifiRadioPolicy.selfHeal]. Null means unscheduled
 * (preserving existing 24/7 self-heal behavior).
 */
data class ScheduleSelfHealContext(
    /** True when the device is currently inside an effective open window. */
    val effectiveOpen: Boolean,
    /** Wall-clock epoch ms when the current effective open window started (non-null while open). */
    val currentEffectiveOpenAtMs: Long? = null,
    /**
     * Tri-state monotonic boot/24h safety overdue signal:
     * - `true`: confirmed overdue (starts/preserves durable `safetyOverdueSinceMs`),
     * - `false`: confirmed not overdue (always clears any persisted `safetyOverdueSinceMs`, even when
     *   `offSinceMs == null`),
     * - `null`: unknown (`Loading` or identity not yet loaded — preserves any existing `safetyOverdueSinceMs`
     *   untouched without starting or erasing recovery progress).
     */
    val safetyOverdue: Boolean? = false,
    /**
     * Monotonic accepted-contact sequence from `SafetyContactTracker`, or `null` when unknown (`Loading` or
     * identity unloaded). Advancing across a genuine check-in (even followed by a reboot before the next
     * heartbeat) resets `safetyOverdueSinceMs` for the new overdue episode instead of reusing stale progress.
     */
    val acceptedContactSeq: Long? = null,
)

/**
 * What [WifiRadioPolicy] must remember across reboots. Written synchronously (before the radio is switched), so a
 * process death in between cannot lose it.
 */
interface WifiRadioOffState {
    /** When the policy turned Wi-Fi off (wall clock); null = Wi-Fi is not off because of the policy. */
    var offSinceMs: Long?

    /** [WifiRadioPolicy.selfHeal] turned Wi-Fi back on: Off is deferred until the configuration changes. */
    var heldOn: Boolean

    /**
     * Wall-clock timestamp when safety contact first became overdue while Wi-Fi is off by policy; null when no
     * overdue failure is being tracked. Started once, never reset on repeated heartbeats, and NOT erased when the
     * schedule reopens — cleared only when a check-in actually succeeds (or Wi-Fi is no longer off by policy).
     */
    var safetyOverdueSinceMs: Long?
        get() = null
        set(_) = Unit

    /**
     * Monotonic accepted-contact sequence active when [safetyOverdueSinceMs] was recorded; null when untracked.
     * Prevents a stale pre-contact overdue timestamp from surviving a check-in + reboot before the next heartbeat.
     */
    var safetyOverdueContactSeq: Long?
        get() = null
        set(_) = Unit

    /**
     * Atomically persists (or clears when [sinceMs] is null) both [safetyOverdueSinceMs] and
     * [safetyOverdueContactSeq] in a single synchronous commit so an interrupted write can never leave
     * an overdue timestamp without its contact sequence.
     */
    fun setSafetyOverdue(sinceMs: Long?, contactSeq: Long?) {
        safetyOverdueSinceMs = sinceMs
        safetyOverdueContactSeq = if (sinceMs == null) null else contactSeq
    }
}

/** Not persisted: for tests and devices without a store. */
class InMemoryWifiRadioOffState : WifiRadioOffState {
    override var offSinceMs: Long? = null
    override var heldOn: Boolean = false
    override var safetyOverdueSinceMs: Long? = null
    override var safetyOverdueContactSeq: Long? = null
}

/** [WifiRadioOffState] in SharedPreferences (commit, not apply: it must be on disk before the radio changes). */
class SharedPrefsWifiRadioOffState internal constructor(
    private val prefs: SharedPreferences,
) : WifiRadioOffState {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    override var offSinceMs: Long?
        get() = prefs.getLong(KEY_SINCE, -1L).takeIf { it >= 0 }
        set(v) { prefs.edit().putLong(KEY_SINCE, v ?: -1L).commit() }
    override var heldOn: Boolean
        get() = prefs.getBoolean(KEY_HELD, false)
        set(v) { prefs.edit().putBoolean(KEY_HELD, v).commit() }
    override var safetyOverdueSinceMs: Long?
        get() = prefs.getLong(KEY_SAFETY_OVERDUE_SINCE, -1L).takeIf { it >= 0 }
        set(v) { prefs.edit().putLong(KEY_SAFETY_OVERDUE_SINCE, v ?: -1L).commit() }
    override var safetyOverdueContactSeq: Long?
        get() = prefs.getLong(KEY_SAFETY_OVERDUE_SEQ, -1L).takeIf { it >= 0 }
        set(v) { prefs.edit().putLong(KEY_SAFETY_OVERDUE_SEQ, v ?: -1L).commit() }

    override fun setSafetyOverdue(sinceMs: Long?, contactSeq: Long?) {
        prefs.edit()
            .putLong(KEY_SAFETY_OVERDUE_SINCE, sinceMs ?: -1L)
            .putLong(KEY_SAFETY_OVERDUE_SEQ, if (sinceMs == null) -1L else (contactSeq ?: -1L))
            .commit()
    }

    internal companion object {
        const val PREFS_NAME = "mdm_wifi_radio"
        const val KEY_SINCE = "offSince"
        const val KEY_HELD = "heldOn"
        const val KEY_SAFETY_OVERDUE_SINCE = "safetyOverdueSince"
        const val KEY_SAFETY_OVERDUE_SEQ = "safetyOverdueSeq"
    }
}

/**
 * `wifiRadio`: switches the Wi-Fi radio itself (protocol 1.4). Deliberately separate from `wifi`, which has only
 * ever locked the Wi-Fi *settings* (`DISALLOW_CONFIG_WIFI`): configurations stored with `wifi = false` keep that
 * meaning, so upgrading never turns a device's Wi-Fi off. Polarity follows [TogglePolicy] (`true` = on).
 *
 *  - **Off**: `WifiManager.setWifiEnabled(false)`. Deprecated in API 29 and a no-op for ordinary apps targeting 29+,
 *    but Device Owners are exempt (WifiManager javadoc, "Deprecation Exemptions"). [PolicyOutcome.Deferred] while
 *    Wi-Fi is the device's only network (a VPN does not count); deferred does not block the rest of the
 *    configuration. On API 33+ `DISALLOW_CHANGE_WIFI_STATE` then stops the user (and airplane mode) turning it back
 *    on; below 33 the user can re-enable it from quick settings until the next re-apply.
 *  - **On**: lifts that restriction and turns the radio on (the user may change it afterwards).
 *  - **Not managed** after Off ([release]): lifts the restriction and leaves the radio as it is.
 *  - **Self-heal** ([selfHeal], from the agent's periodic heartbeat): when Wi-Fi is off because of the policy and the
 *    device has not reached the server for [HEAL_AFTER_MS] since it was turned off (the SIM was removed, or the
 *    server is only reachable over the Wi-Fi network), Wi-Fi is turned back on and the lock lifted. It then stays on
 *    ([WifiRadioOffState.heldOn]: Off is deferred) until the configuration changes ([endHold]) or On / Not managed.
 *
 * [restrict] is `(restrictionKey, add)`; [sdkInt] and [clock] are passed in so the logic runs as a plain JVM test.
 */
@Suppress("TooManyFunctions") // Toggle policy plus schedule-aware Wi-Fi self-heal state machine.
class WifiRadioPolicy(
    private val radio: WifiRadio,
    private val restrict: (String, Boolean) -> Unit,
    private val sdkInt: Int,
    private val state: WifiRadioOffState = InMemoryWifiRadioOffState(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val isDeviceOwner: () -> Boolean,
) : TogglePolicy, ReleasablePolicy {

    override val capabilityKey: String = CAPABILITY_KEY

    override fun isSupported(): Boolean = isDeviceOwner()

    override fun setEnabled(enabled: Boolean): PolicyOutcome = runCatching {
        if (enabled) turnOn() else turnOff()
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "wifi radio failed") }

    override fun release(): PolicyOutcome = runCatching {
        unlock()
        state.heldOn = false
        // Still off because of the policy: keep the self-heal armed, the device may not reach the server.
        if (radio.isEnabled()) {
            state.offSinceMs = null
            clearSafetyOverdue()
        }
        PolicyOutcome.Applied
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "wifi radio release failed") }

    /** The configuration changed: a self-heal no longer holds Wi-Fi on, the new Off is applied as usual. */
    fun endHold() {
        state.heldOn = false
    }

    /**
     * Heartbeat check (no loop of its own: the agent's periodic heartbeat calls it, about every 10 minutes). Turns
     * Wi-Fi back on when the policy turned it off and the device has not reached the server for [HEAL_AFTER_MS]
     * since then (respecting [schedule] when a connectivity schedule is active).
     *
     * @param lastCheckInOkMs when the last check-in succeeded (wall clock), null when never.
     * @param schedule active connectivity schedule context, or null when unscheduled.
     * @return true when Wi-Fi was turned back on (the caller then has the configuration re-sent, so the console
     *   shows the Off as deferred). False when the platform refused: the next heartbeat retries.
     */
    fun selfHeal(lastCheckInOkMs: Long?, schedule: ScheduleSelfHealContext? = null): Boolean =
        runCatching { selfHealUnguarded(lastCheckInOkMs, schedule) }.getOrDefault(false)

    private fun selfHealUnguarded(lastCheckInOkMs: Long?, schedule: ScheduleSelfHealContext?): Boolean {
        val now = clock()
        val offSince = resolveOffSince(now)
        // Always clear any stale safetyOverdue state when confirmed not overdue (or unscheduled),
        // even when offSince == null. Preserve untouched when schedule.safetyOverdue == null (unknown/Loading).
        if (schedule == null || schedule.safetyOverdue == false) {
            clearSafetyOverdue()
        }
        val validLastSuccess = lastCheckInOkMs?.takeIf { it <= now }
        return if (offSince == null || !isHealDue(now, offSince, validLastSuccess, schedule)) {
            false
        } else {
            unlock()
            val on = radio.setEnabled(true) || radio.isEnabled()
            if (on) {
                state.heldOn = true
                // Not cleared: next heartbeat seeing Wi-Fi on clears it; if radio never came up, this retries.
                state.offSinceMs = now
                clearSafetyOverdue()
            }
            on
        }
    }

    private fun clearSafetyOverdue() {
        if (state.safetyOverdueSinceMs != null || state.safetyOverdueContactSeq != null) {
            state.setSafetyOverdue(sinceMs = null, contactSeq = null)
        }
    }

    private fun resolveOffSince(now: Long): Long? = state.offSinceMs?.let { since ->
        when {
            // Wi-Fi is on again (the user below Android 13, or after Not managed): nothing to heal any more.
            radio.isEnabled() -> null.also {
                state.offSinceMs = null
                clearSafetyOverdue()
            }
            // The clock went back: restart from now rather than wait for the old time to come round again.
            now < since -> now.also { state.offSinceMs = it }
            else -> since
        }
    }

    private fun isHealDue(
        now: Long,
        offSince: Long,
        validLastSuccess: Long?,
        schedule: ScheduleSelfHealContext?,
    ): Boolean = if (schedule == null) {
        now - maxOf(offSince, validLastSuccess ?: 0L) >= HEAL_AFTER_MS
    } else {
        val overdueSince = resolveOverdueSince(now, schedule)
        val overdueDue = overdueSince != null && now - maxOf(offSince, overdueSince) >= HEAL_AFTER_MS
        if (!schedule.effectiveOpen) {
            overdueDue
        } else {
            val validOpenAt = schedule.currentEffectiveOpenAtMs?.takeIf { it <= now } ?: 0L
            val openBaseline = maxOf(offSince, validLastSuccess ?: 0L, validOpenAt)
            overdueDue || now - openBaseline >= HEAL_AFTER_MS
        }
    }

    /**
     * Resolves the durable overdue timestamp:
     * - `null` (Loading/unknown) or `false` (already cleared above): returns null without mutating state.
     * - `true`: starts once on the first overdue heartbeat, or resets to `now` when `acceptedContactSeq`
     *   advanced (meaning a genuine accepted check-in succeeded since the previous overdue episode began,
     *   even if the device rebooted before the next heartbeat); otherwise preserves the existing timestamp
     *   across heartbeats and wall-clock rollbacks.
     */
    private fun resolveOverdueSince(now: Long, schedule: ScheduleSelfHealContext): Long? {
        if (schedule.safetyOverdue != true) return null
        val currentSeq = schedule.acceptedContactSeq
        val storedSeq = state.safetyOverdueContactSeq
        val existing = state.safetyOverdueSinceMs
        val contactAdvanced = currentSeq != null && storedSeq != null && currentSeq != storedSeq
        val untaggedAfterContact = storedSeq == null && currentSeq != null && currentSeq > 0L
        return if (existing == null || contactAdvanced || untaggedAfterContact) {
            state.setSafetyOverdue(sinceMs = now, contactSeq = currentSeq)
            now
        } else {
            val clamped = if (now < existing) now else existing
            if (clamped != existing || (storedSeq == null && currentSeq != null)) {
                state.setSafetyOverdue(sinceMs = clamped, contactSeq = currentSeq ?: storedSeq)
            }
            clamped
        }
    }

    private fun unlock() {
        if (sdkInt >= TOGGLE_LOCK_SDK) restrict(UserRestrictions.DISALLOW_CHANGE_WIFI_STATE, false)
    }

    private fun turnOn(): PolicyOutcome {
        unlock()
        state.heldOn = false
        state.offSinceMs = null
        clearSafetyOverdue()
        val on = radio.isEnabled() || radio.setEnabled(true)
        return if (on) PolicyOutcome.Applied else PolicyOutcome.Failed("platform refused to turn Wi-Fi on")
    }

    private fun turnOff(): PolicyOutcome {
        val refusal = when {
            state.heldOn -> PolicyOutcome.Deferred(HELD_ON)
            !radio.isEnabled() -> null
            !radio.hasNonWifiInternet() -> PolicyOutcome.Deferred(ONLY_NETWORK).also { state.offSinceMs = null }
            else -> switchOff()
        }
        if (refusal != null) return refusal
        // Already off: a boot re-apply keeps the time it was turned off.
        if (state.offSinceMs == null) state.offSinceMs = clock()
        if (sdkInt >= TOGGLE_LOCK_SDK) restrict(UserRestrictions.DISALLOW_CHANGE_WIFI_STATE, true)
        return PolicyOutcome.Applied
    }

    /** @return null when Wi-Fi is now off, else the failure. */
    private fun switchOff(): PolicyOutcome? {
        // Persisted first: a process death right after the switch must not lose the self-heal.
        state.offSinceMs = clock()
        if (radio.setEnabled(false)) return null
        state.offSinceMs = null
        return PolicyOutcome.Failed("platform refused to turn Wi-Fi off")
    }

    companion object {
        const val CAPABILITY_KEY = "wifiRadio"

        /** `UserManager.DISALLOW_CHANGE_WIFI_STATE` was added in API 33. */
        const val TOGGLE_LOCK_SDK = 33

        /**
         * How long Wi-Fi may stay off by policy without a check-in before [selfHeal] turns it back on: about three
         * heartbeats (10 minutes each, and they fire late on an idle device), so one late heartbeat never heals.
         */
        const val HEAL_AFTER_MS: Long = 30L * 60L * 1000L

        private const val ONLY_NETWORK = "no other network: Wi-Fi left on, it is the device's only connection"
        private const val HELD_ON = "no connection to the server without Wi-Fi: Wi-Fi turned back on"

        /** A network that keeps the device reachable without Wi-Fi: validated internet, not Wi-Fi, not a VPN. */
        fun isOtherInternet(internet: Boolean, validated: Boolean, wifi: Boolean, vpn: Boolean): Boolean =
            internet && validated && !wifi && !vpn
    }
}

/** [WifiRadio] over [WifiManager] and [ConnectivityManager]; create it with [from]. */
class AndroidWifiRadio private constructor(
    private val wifi: WifiManager,
    private val connectivity: ConnectivityManager,
) : WifiRadio {

    companion object {
        /** Null on a device without Wi-Fi hardware (no [WifiManager]): `wifiRadio` is then never advertised. */
        fun from(context: Context): AndroidWifiRadio? {
            val app = context.applicationContext
            val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            return if (wifi != null && connectivity != null) AndroidWifiRadio(wifi, connectivity) else null
        }
    }

    override fun isEnabled(): Boolean = wifi.isWifiEnabled

    @Suppress("DEPRECATION") // Device Owners are exempt from the API 29 deprecation (see WifiRadioPolicy).
    override fun setEnabled(enabled: Boolean): Boolean = wifi.setWifiEnabled(enabled)

    @Suppress("DEPRECATION") // allNetworks: the only synchronous way to list every network.
    @SuppressLint("MissingPermission") // ACCESS_NETWORK_STATE is declared in the app manifest
    override fun hasNonWifiInternet(): Boolean = connectivity.allNetworks.any { n ->
        val caps = connectivity.getNetworkCapabilities(n) ?: return@any false
        WifiRadioPolicy.isOtherInternet(
            internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
        )
    }
}

/** Selects [WifiRadioPolicy] when the agent is Device Owner; null otherwise (never advertised). */
object WifiRadioPolicyFactory {
    fun create(
        handle: DpmHandle,
        radio: WifiRadio?,
        state: WifiRadioOffState = InMemoryWifiRadioOffState(),
    ): WifiRadioPolicy? {
        radio ?: return null
        return WifiRadioPolicy(
            radio = radio,
            restrict = handle.writes::restriction,
            sdkInt = Build.VERSION.SDK_INT,
            isDeviceOwner = { handle.dpm.isDeviceOwnerApp(handle.admin.packageName) },
            state = state,
        ).takeIf { it.isSupported() }
    }
}
