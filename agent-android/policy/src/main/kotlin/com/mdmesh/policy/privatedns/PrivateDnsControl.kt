package com.mdmesh.policy.privatedns

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.RequiresApi
import com.mdmesh.policy.InMemoryOfflineHealState
import com.mdmesh.policy.OfflineHeal
import com.mdmesh.policy.OfflineHealState
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.RestrictionAccess
import com.mdmesh.policy.SharedPrefsOfflineHealState
import com.mdmesh.policy.UserRestrictions
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.policy.wifi.ScheduleSelfHealContext
import com.mdmesh.proto.ConfigPrivateDns

/**
 * Capability-abstracted global Private DNS (DNS-over-TLS) control (`config.apply.privateDns`, protocol 1.14).
 *
 * Device Owner on Android 10 (API 29) or later. When `setGlobalPrivateDnsModeSpecifiedHost` returns
 * `PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING`, reports [PolicyOutcome.Deferred] with [DEFERRED_HOST_NOT_SERVING]
 * (never `Failed`) so periodic self-heal retries cleanly once connectivity returns.
 */
interface PrivateDnsControl {
    fun isSupported(): Boolean
    fun apply(config: ConfigPrivateDns): PolicyOutcome
    fun release(): PolicyOutcome

    /**
     * Heartbeat check: a strict host that serves no DNS (or not the server's name) leaves the device without names on
     * every network, so no configuration that would fix it can arrive. When the [managed] host is the one in force and
     * the device has not reached the server for [OfflineHeal.AFTER_MS] since, falls back to opportunistic. A host the
     * user chose instead is theirs to change, and stays. So does the settings lock.
     *
     * @param managed the Private DNS the device's configuration asks for.
     * @param lastCheckInOkMs when the last check-in succeeded (wall clock), null when never.
     * @param schedule active connectivity schedule context, or null when unscheduled.
     * @return true when the mode is now opportunistic (the caller then has the configuration re-sent). False when the
     *   platform refused: the next heartbeat retries.
     */
    fun selfHeal(
        managed: ConfigPrivateDns,
        lastCheckInOkMs: Long?,
        schedule: ScheduleSelfHealContext? = null,
    ): Boolean = false

    companion object {
        const val CAPABILITY_KEY = "privateDns"
        const val DEFERRED_HOST_NOT_SERVING = "host_not_serving"

        /** Mirrors `DevicePolicyManager.PRIVATE_DNS_*` constants without requiring API 29 classloading. */
        const val SET_NO_ERROR = 0
        const val SET_ERROR_HOST_NOT_SERVING = 1
        const val SET_ERROR_FAILURE_SETTING = 2

        const val MODE_UNKNOWN = 0
        const val MODE_OFF = 1
        const val MODE_OPPORTUNISTIC = 2
        const val MODE_PROVIDER_HOSTNAME = 3
    }
}

/** Safe fallback for JVM wiring/tests when no platform implementation is supplied. */
object UnsupportedPrivateDnsControl : PrivateDnsControl {
    override fun isSupported(): Boolean = false
    override fun apply(config: ConfigPrivateDns): PolicyOutcome = PolicyOutcome.Unsupported
    override fun release(): PolicyOutcome = PolicyOutcome.Unsupported
}

/** Narrow seam over Android's API 29+ Private DNS DPM APIs and `DISALLOW_CONFIG_PRIVATE_DNS` for unit tests. */
interface PrivateDnsPlatform {
    val sdkInt: Int
    fun isDeviceOwner(): Boolean
    fun setOpportunistic(): Result<Int>
    fun setSpecifiedHost(host: String): Result<Int>
    fun getMode(): Result<Int>
    fun getHost(): Result<String?>
    fun setConfigLock(locked: Boolean): Result<Unit>
    fun hasConfigLock(): Result<Boolean>
}

/** What [PrivateDnsControl.selfHeal] must remember across reboots. */
interface PrivateDnsHealState : OfflineHealState {
    /** The strict host [offSinceMs] was counted for: another host never inherits its time. */
    var strictHost: String?
}

/** Not persisted: for tests and devices without a store. */
class InMemoryPrivateDnsHealState : InMemoryOfflineHealState(), PrivateDnsHealState {
    override var strictHost: String? = null
}

/** [PrivateDnsHealState] in SharedPreferences. */
class SharedPrefsPrivateDnsHealState private constructor(
    private val prefs: SharedPreferences,
) : SharedPrefsOfflineHealState(prefs), PrivateDnsHealState {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("mdm_private_dns", Context.MODE_PRIVATE),
    )

    override var strictHost: String?
        get() = prefs.getString("strictHost", null)
        set(v) { prefs.edit().putString("strictHost", v).commit() }
}

/** Device Owner [PrivateDnsControl] backed by [PrivateDnsPlatform]. */
class DpmPrivateDnsControl(
    private val platform: PrivateDnsPlatform,
    private val healState: PrivateDnsHealState = InMemoryPrivateDnsHealState(),
    private val clock: () -> Long = System::currentTimeMillis,
) : PrivateDnsControl {

    constructor(
        handle: DpmHandle,
        restrictions: RestrictionAccess,
        healState: PrivateDnsHealState = InMemoryPrivateDnsHealState(),
    ) : this(DpmPrivateDnsPlatform(handle, restrictions), healState)

    private val heal = OfflineHeal(healState)

    override fun isSupported(): Boolean =
        platform.sdkInt >= MIN_SDK && platform.isDeviceOwner()

    @Suppress("ReturnCount")
    override fun apply(config: ConfigPrivateDns): PolicyOutcome {
        if (!isSupported()) return PolicyOutcome.Unsupported

        val validated = when (val result = PrivateDnsValidator.validate(config)) {
            PrivateDnsValidator.Result.UnknownMode -> return PolicyOutcome.Unsupported
            is PrivateDnsValidator.Result.Invalid -> return PolicyOutcome.Failed(result.reason)
            is PrivateDnsValidator.Result.Valid -> result
        }
        // The time counted so far was another host's.
        if (validated.host != healState.strictHost) heal.clear()

        // Clear the user-settings lock BEFORE applying Private DNS when lock=false so a transition
        // lock: true -> false against an unreachable hostname (HOST_NOT_SERVING) never leaves a stale lockout.
        if (!validated.lock) {
            val unlockOutcome = applyLock(false)
            if (unlockOutcome != PolicyOutcome.Applied) return unlockOutcome
        }

        val dnsOutcome = when (validated.mode) {
            PrivateDnsValidator.MODE_OPPORTUNISTIC -> applyOpportunistic()
            PrivateDnsValidator.MODE_HOSTNAME -> applyHostname(requireNotNull(validated.host))
            else -> PolicyOutcome.Unsupported
        }
        if (dnsOutcome != PolicyOutcome.Applied) return dnsOutcome

        return if (validated.lock) applyLock(true) else PolicyOutcome.Applied
    }

    @Suppress("ReturnCount")
    override fun release(): PolicyOutcome {
        if (!isSupported()) return PolicyOutcome.Unsupported
        heal.clear()

        val unlockOutcome = applyLock(false)
        if (unlockOutcome != PolicyOutcome.Applied) return unlockOutcome
        return applyOpportunistic()
    }

    override fun selfHeal(
        managed: ConfigPrivateDns,
        lastCheckInOkMs: Long?,
        schedule: ScheduleSelfHealContext?,
    ): Boolean {
        val host = (PrivateDnsValidator.validate(managed) as? PrivateDnsValidator.Result.Valid)?.host
        return when (if (host == null) false else isInForce(host)) {
            null -> false // Unreadable says nothing: the time already counted stays.
            false -> false.also { heal.clear() }
            true -> healStrict(requireNotNull(host), lastCheckInOkMs, schedule)
        }
    }

    /** Whether [host] is the device's strict Private DNS host; null when that can't be read. */
    private fun isInForce(host: String): Boolean? {
        val mode = if (isSupported()) platform.getMode().getOrNull() else null
        return when (mode) {
            null -> null
            PrivateDnsControl.MODE_PROVIDER_HOSTNAME ->
                platform.getHost().map { it.equals(host, ignoreCase = true) }.getOrNull()
            else -> false
        }
    }

    private fun healStrict(host: String, lastCheckInOkMs: Long?, schedule: ScheduleSelfHealContext?): Boolean {
        val now = clock()
        // Counted from the first heartbeat that saw this host, so one applied just now is never undone at once.
        val since = heal.storedSince(now)?.takeIf { healState.strictHost == host } ?: now.also {
            healState.offSinceMs = it // before the host: a process death in between can't give it the old time
            healState.strictHost = host
        }
        val healed = heal.isDue(now, since, lastCheckInOkMs, schedule) && applyOpportunistic() == PolicyOutcome.Applied
        if (healed) heal.clear()
        return healed
    }

    @Suppress("ReturnCount")
    private fun applyOpportunistic(): PolicyOutcome {
        val statusResult = platform.setOpportunistic()
        val status = statusResult.getOrElse {
            return PolicyOutcome.Failed(it.message ?: "failed to set opportunistic Private DNS")
        }
        if (status != PrivateDnsControl.SET_NO_ERROR) {
            return PolicyOutcome.Failed("failed to set opportunistic Private DNS (code $status)")
        }
        val modeRead = platform.getMode()
        if (modeRead.isSuccess && modeRead.getOrNull() != PrivateDnsControl.MODE_OPPORTUNISTIC) {
            return PolicyOutcome.Failed("Private DNS mode did not match opportunistic after write")
        }
        return PolicyOutcome.Applied
    }

    @Suppress("ReturnCount")
    private fun applyHostname(host: String): PolicyOutcome {
        val statusResult = platform.setSpecifiedHost(host)
        val status = statusResult.getOrElse {
            return PolicyOutcome.Failed(it.message ?: "failed to set Private DNS host")
        }
        return when (status) {
            PrivateDnsControl.SET_ERROR_HOST_NOT_SERVING ->
                PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING)
            PrivateDnsControl.SET_NO_ERROR -> verifyHostnameReadback(host)
            else -> PolicyOutcome.Failed("failed to set Private DNS host (code $status)")
        }
    }

    private fun verifyHostnameReadback(expectedHost: String): PolicyOutcome {
        val modeRead = platform.getMode()
        val hostRead = platform.getHost()
        return when {
            modeRead.isSuccess && modeRead.getOrNull() != PrivateDnsControl.MODE_PROVIDER_HOSTNAME ->
                PolicyOutcome.Failed("Private DNS mode did not match hostname after write")
            hostRead.isSuccess && hostRead.getOrNull()?.equals(expectedHost, ignoreCase = true) != true ->
                PolicyOutcome.Failed("Private DNS host did not match after write")
            else -> PolicyOutcome.Applied
        }
    }

    @Suppress("ReturnCount")
    private fun applyLock(locked: Boolean): PolicyOutcome {
        val writeResult = platform.setConfigLock(locked)
        if (writeResult.isFailure) {
            return PolicyOutcome.Failed(writeResult.exceptionOrNull()?.message ?: "failed to update Private DNS lock")
        }
        val readBack = platform.hasConfigLock()
        if (readBack.isSuccess && readBack.getOrNull() != locked) {
            val action = if (locked) "enable" else "clear"
            return PolicyOutcome.Failed("Private DNS lock did not $action after write")
        }
        return PolicyOutcome.Applied
    }

    companion object {
        const val MIN_SDK = Build.VERSION_CODES.Q
    }
}

/**
 * Android Device Owner platform implementation routing writes through [com.mdmesh.devicepolicy.DpmWrites] and
 * [RestrictionAccess].
 *
 * All API 29+ Private DNS framework calls stay isolated inside [Api29PrivateDns] so API 24-28 runtimes never hit
 * `[NewApi]` or `NoClassDefFoundError`.
 */
internal class DpmPrivateDnsPlatform(
    private val handle: DpmHandle,
    private val restrictions: RestrictionAccess,
) : PrivateDnsPlatform {

    override val sdkInt: Int get() = Build.VERSION.SDK_INT

    override fun isDeviceOwner(): Boolean =
        handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun setOpportunistic(): Result<Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return Result.failure(UnsupportedOperationException("API 29 required"))
        }
        return Api29PrivateDns.setOpportunistic(handle)
    }

    override fun setSpecifiedHost(host: String): Result<Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return Result.failure(UnsupportedOperationException("API 29 required"))
        }
        return Api29PrivateDns.setSpecifiedHost(handle, host)
    }

    override fun getMode(): Result<Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return Result.failure(UnsupportedOperationException("API 29 required"))
        }
        return Api29PrivateDns.getMode(handle)
    }

    override fun getHost(): Result<String?> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return Result.failure(UnsupportedOperationException("API 29 required"))
        }
        return Api29PrivateDns.getHost(handle)
    }

    override fun setConfigLock(locked: Boolean): Result<Unit> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return Result.failure(UnsupportedOperationException("API 29 required"))
        }
        return Api29PrivateDns.setConfigLock(restrictions, locked)
    }

    override fun hasConfigLock(): Result<Boolean> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return Result.failure(UnsupportedOperationException("API 29 required"))
        }
        return Api29PrivateDns.hasConfigLock(restrictions)
    }
}

/** Isolated API 29+ helper so ART on API 24-28 never verifies global Private DNS framework methods. */
@RequiresApi(Build.VERSION_CODES.Q)
private object Api29PrivateDns {
    fun setOpportunistic(handle: DpmHandle): Result<Int> = runCatching {
        handle.writes.globalPrivateDnsModeOpportunistic()
    }

    fun setSpecifiedHost(handle: DpmHandle, host: String): Result<Int> = runCatching {
        handle.writes.globalPrivateDnsModeSpecifiedHost(host)
    }

    fun getMode(handle: DpmHandle): Result<Int> = runCatching {
        handle.dpm.getGlobalPrivateDnsMode(handle.admin)
    }

    fun getHost(handle: DpmHandle): Result<String?> = runCatching {
        handle.dpm.getGlobalPrivateDnsHost(handle.admin)
    }

    fun setConfigLock(restrictions: RestrictionAccess, locked: Boolean): Result<Unit> = runCatching {
        if (locked) {
            restrictions.addRestriction(UserRestrictions.DISALLOW_CONFIG_PRIVATE_DNS)
        } else {
            restrictions.clearRestriction(UserRestrictions.DISALLOW_CONFIG_PRIVATE_DNS)
        }
    }

    fun hasConfigLock(restrictions: RestrictionAccess): Result<Boolean> = runCatching {
        restrictions.hasRestriction(UserRestrictions.DISALLOW_CONFIG_PRIVATE_DNS)
    }
}
