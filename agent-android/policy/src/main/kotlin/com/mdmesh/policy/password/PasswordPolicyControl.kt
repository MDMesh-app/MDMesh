package com.mdmesh.policy.password

import android.os.Build
import androidx.annotation.RequiresApi
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.proto.ConfigPasswordPolicy

/**
 * Capability-abstracted screen-lock password policy control (`config.apply.passwordPolicy`, protocol 1.14).
 *
 * Enforces `complexity` (`none | low | medium | high`, API 31+) via `setRequiredPasswordComplexity` and
 * `maxTimeToLockSec` (`15..86400`, or `0`/absent = no limit, API 24+) via `setMaximumTimeToLock`, and resets
 * both when a configuration stops managing the section.
 */
interface PasswordPolicyControl {
    fun isSupported(): Boolean
    fun apply(config: ConfigPasswordPolicy): PolicyOutcome
    fun release(): PolicyOutcome

    companion object {
        const val CAPABILITY_KEY = "password"
        const val COMPLEXITY_NONE = "none"
        const val COMPLEXITY_LOW = "low"
        const val COMPLEXITY_MEDIUM = "medium"
        const val COMPLEXITY_HIGH = "high"

        const val MIN_MAX_TIME_TO_LOCK_SEC = 15
        const val MAX_MAX_TIME_TO_LOCK_SEC = 86_400

        /** Mirrors `DevicePolicyManager.PASSWORD_COMPLEXITY_*` constants without requiring API 31 classloading. */
        const val CODE_COMPLEXITY_NONE = 0
        const val CODE_COMPLEXITY_LOW = 0x10000
        const val CODE_COMPLEXITY_MEDIUM = 0x30000
        const val CODE_COMPLEXITY_HIGH = 0x50000
    }
}

/** Safe fallback for JVM wiring/tests when no platform implementation is supplied. */
object UnsupportedPasswordPolicyControl : PasswordPolicyControl {
    override fun isSupported(): Boolean = false
    override fun apply(config: ConfigPasswordPolicy): PolicyOutcome = PolicyOutcome.Unsupported
    override fun release(): PolicyOutcome = PolicyOutcome.Unsupported
}

/** Narrow seam over Android's password complexity (API 31+) and max time-to-lock (API 24+) APIs for unit tests. */
interface PasswordPolicyPlatform {
    val sdkInt: Int
    fun isDeviceOwner(): Boolean
    fun setRequiredPasswordComplexity(complexity: Int): PolicyOutcome
    fun getRequiredPasswordComplexity(): Result<Int>
    fun setMaximumTimeToLock(timeMs: Long): PolicyOutcome
    fun getMaximumTimeToLock(): Result<Long>
}

/** Device Owner [PasswordPolicyControl] backed by [PasswordPolicyPlatform]. */
class DpmPasswordPolicyControl(
    private val platform: PasswordPolicyPlatform,
) : PasswordPolicyControl {

    constructor(handle: DpmHandle) : this(DpmPasswordPolicyPlatform(handle))

    override fun isSupported(): Boolean =
        platform.sdkInt >= MIN_SDK && platform.isDeviceOwner()

    @Suppress("ReturnCount")
    override fun apply(config: ConfigPasswordPolicy): PolicyOutcome {
        if (!isSupported()) return PolicyOutcome.Unsupported
        val complexityCode = parseComplexity(config.complexity) ?: return PolicyOutcome.Unsupported
        if (!isValidTimeoutSec(config.maxTimeToLockSec)) {
            return PolicyOutcome.Failed("maxTimeToLockSec must be 0 or 15..86400")
        }
        val desiredTimeoutMs = (config.maxTimeToLockSec ?: 0).toLong() * MS_PER_SECOND
        // Apply maxTimeToLockSec first (API 24+) so Android 7-11 devices still get auto-lock timeout even when
        // complexity is also set (which then reports Unsupported below, preserving any timeout failure).
        val timeoutOutcome = applyMaxTimeToLock(desiredTimeoutMs)
        if (timeoutOutcome != PolicyOutcome.Applied) return timeoutOutcome

        if (platform.sdkInt < COMPLEXITY_MIN_SDK) {
            return if (complexityCode != COMPLEXITY_OMITTED) PolicyOutcome.Unsupported else PolicyOutcome.Applied
        }
        val desiredComplexity =
            if (complexityCode == COMPLEXITY_OMITTED) PasswordPolicyControl.CODE_COMPLEXITY_NONE else complexityCode
        return applyComplexity(desiredComplexity)
    }

    @Suppress("ReturnCount")
    override fun release(): PolicyOutcome {
        if (!isSupported()) return PolicyOutcome.Unsupported
        if (platform.sdkInt >= COMPLEXITY_MIN_SDK) {
            val complexityOutcome = applyComplexity(PasswordPolicyControl.CODE_COMPLEXITY_NONE)
            if (complexityOutcome != PolicyOutcome.Applied) return complexityOutcome
        }
        return applyMaxTimeToLock(0L)
    }

    private fun parseComplexity(raw: String?): Int? =
        if (raw == null) COMPLEXITY_OMITTED else toComplexityCode(raw)

    private fun isValidTimeoutSec(timeoutSec: Int?): Boolean =
        timeoutSec == null ||
            timeoutSec == 0 ||
            timeoutSec in PasswordPolicyControl.MIN_MAX_TIME_TO_LOCK_SEC..PasswordPolicyControl.MAX_MAX_TIME_TO_LOCK_SEC

    private fun applyComplexity(complexity: Int): PolicyOutcome {
        val writeOutcome = platform.setRequiredPasswordComplexity(complexity)
        return when {
            writeOutcome != PolicyOutcome.Applied -> writeOutcome
            platform.getRequiredPasswordComplexity().let { it.isSuccess && it.getOrNull() != complexity } ->
                PolicyOutcome.Failed("password complexity did not match after write")
            else -> PolicyOutcome.Applied
        }
    }

    private fun applyMaxTimeToLock(timeMs: Long): PolicyOutcome {
        val writeOutcome = platform.setMaximumTimeToLock(timeMs)
        return when {
            writeOutcome != PolicyOutcome.Applied -> writeOutcome
            platform.getMaximumTimeToLock().let { it.isSuccess && it.getOrNull() != timeMs } ->
                PolicyOutcome.Failed("maximum time to lock did not match after write")
            else -> PolicyOutcome.Applied
        }
    }

    companion object {
        const val MIN_SDK = Build.VERSION_CODES.N
        const val COMPLEXITY_MIN_SDK = Build.VERSION_CODES.S
        private const val COMPLEXITY_OMITTED = -1
        private const val MS_PER_SECOND = 1_000L

        fun toComplexityCode(name: String): Int? = when (name) {
            PasswordPolicyControl.COMPLEXITY_NONE -> PasswordPolicyControl.CODE_COMPLEXITY_NONE
            PasswordPolicyControl.COMPLEXITY_LOW -> PasswordPolicyControl.CODE_COMPLEXITY_LOW
            PasswordPolicyControl.COMPLEXITY_MEDIUM -> PasswordPolicyControl.CODE_COMPLEXITY_MEDIUM
            PasswordPolicyControl.COMPLEXITY_HIGH -> PasswordPolicyControl.CODE_COMPLEXITY_HIGH
            else -> null
        }
    }
}

/**
 * Android Device Owner platform implementation routing writes through [com.mdmesh.devicepolicy.DpmWrites].
 *
 * API 31+ complexity calls are isolated in [Api31PasswordComplexity] so API 24-30 runtimes never hit `[NewApi]`.
 */
internal class DpmPasswordPolicyPlatform(
    private val handle: DpmHandle,
) : PasswordPolicyPlatform {

    override val sdkInt: Int get() = Build.VERSION.SDK_INT

    override fun isDeviceOwner(): Boolean =
        handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun setRequiredPasswordComplexity(complexity: Int): PolicyOutcome {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return PolicyOutcome.Unsupported
        return Api31PasswordComplexity.set(handle, complexity)
    }

    override fun getRequiredPasswordComplexity(): Result<Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return Result.failure(UnsupportedOperationException("API 31 required"))
        }
        return Api31PasswordComplexity.get(handle)
    }

    override fun setMaximumTimeToLock(timeMs: Long): PolicyOutcome = runCatching {
        handle.writes.maximumTimeToLock(timeMs)
        PolicyOutcome.Applied
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "failed to set maximum time to lock") }

    override fun getMaximumTimeToLock(): Result<Long> = runCatching {
        handle.dpm.getMaximumTimeToLock(handle.admin)
    }
}

/** Isolated API 31+ helper so ART on API 24-30 never verifies `setRequiredPasswordComplexity` calls. */
@RequiresApi(Build.VERSION_CODES.S)
private object Api31PasswordComplexity {
    fun set(handle: DpmHandle, complexity: Int): PolicyOutcome = try {
        handle.writes.requiredPasswordComplexity(complexity)
        PolicyOutcome.Applied
    } catch (e: SecurityException) {
        PolicyOutcome.Failed(e.message ?: "not allowed to set password complexity")
    } catch (e: IllegalArgumentException) {
        PolicyOutcome.Failed(e.message ?: "invalid password complexity")
    }

    fun get(handle: DpmHandle): Result<Int> = runCatching {
        handle.dpm.getRequiredPasswordComplexity()
    }
}
