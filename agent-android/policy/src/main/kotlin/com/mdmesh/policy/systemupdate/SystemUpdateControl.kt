package com.mdmesh.policy.systemupdate

import android.app.admin.FreezePeriod
import android.app.admin.SystemUpdatePolicy
import android.os.Build
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.proto.ConfigFreezePeriod
import com.mdmesh.proto.ConfigSystemUpdate
import java.time.MonthDay
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Capability-abstracted Android OS system update control (`config.apply.systemUpdate`).
 *
 * Applies automatic, windowed, or postponed system update policies plus optional API 28+ freeze periods,
 * and releases the MDMesh policy (`setSystemUpdatePolicy(null)`) when a configuration stops managing it.
 */
interface SystemUpdateControl {
    fun isSupported(): Boolean
    fun apply(config: ConfigSystemUpdate): PolicyOutcome
    fun release(): PolicyOutcome

    companion object {
        const val CAPABILITY_KEY = "systemUpdatePolicy"
        const val POLICY_AUTOMATIC = "automatic"
        const val POLICY_WINDOWED = "windowed"
        const val POLICY_POSTPONE = "postpone"
    }
}

/** Safe fallback for JVM wiring/tests when no platform implementation is supplied. */
object UnsupportedSystemUpdateControl : SystemUpdateControl {
    override fun isSupported(): Boolean = false
    override fun apply(config: ConfigSystemUpdate): PolicyOutcome = PolicyOutcome.Unsupported
    override fun release(): PolicyOutcome = PolicyOutcome.Unsupported
}

/** Platform-neutral snapshot read back from [android.app.admin.DevicePolicyManager.getSystemUpdatePolicy]. */
data class SystemUpdateSnapshot(
    val policy: String,
    val windowStart: Int? = null,
    val windowEnd: Int? = null,
    val freezePeriods: List<ConfigFreezePeriod> = emptyList(),
)

/** Narrow seam over Android's [SystemUpdatePolicy] / [android.app.admin.DevicePolicyManager] APIs for unit tests. */
interface SystemUpdatePlatform {
    val sdkInt: Int
    fun isDeviceOwner(): Boolean
    fun apply(
        policy: String,
        windowStart: Int?,
        windowEnd: Int?,
        freezePeriods: List<ConfigFreezePeriod>,
    ): PolicyOutcome
    fun clear(): PolicyOutcome
    fun read(): Result<SystemUpdateSnapshot?>
}

/** Device Owner [SystemUpdateControl] backed by [SystemUpdatePlatform]. */
class DpmSystemUpdateControl(
    private val platform: SystemUpdatePlatform,
) : SystemUpdateControl {

    constructor(handle: DpmHandle) : this(DpmSystemUpdatePlatform(handle))

    override fun isSupported(): Boolean =
        platform.sdkInt >= MIN_SDK && platform.isDeviceOwner()

    @Suppress("ReturnCount")
    override fun apply(config: ConfigSystemUpdate): PolicyOutcome {
        if (!isSupported()) return PolicyOutcome.Unsupported
        if (config.policy !in VALID_POLICIES) return PolicyOutcome.Unsupported

        val windowStart: Int?
        val windowEnd: Int?
        if (config.policy == SystemUpdateControl.POLICY_WINDOWED) {
            val start = config.windowStart
            val end = config.windowEnd
            if (start == null || end == null || !isValidWindow(start, end)) {
                return PolicyOutcome.Failed("invalid system update window")
            }
            windowStart = start
            windowEnd = end
        } else {
            windowStart = null
            windowEnd = null
        }

        val freezePeriods = config.freezePeriods.orEmpty()
        // Never silently drop freeze windows on API 24-27 where FreezePeriod does not exist.
        if (freezePeriods.isNotEmpty() && platform.sdkInt < FREEZE_PERIOD_MIN_SDK) {
            return PolicyOutcome.Unsupported
        }

        val writeOutcome = platform.apply(config.policy, windowStart, windowEnd, freezePeriods)
        if (writeOutcome != PolicyOutcome.Applied) return writeOutcome

        val expected = SystemUpdateSnapshot(config.policy, windowStart, windowEnd, freezePeriods)
        val readBack = platform.read()
        if (readBack.isSuccess && !matches(readBack.getOrNull(), expected)) {
            return PolicyOutcome.Failed("system update policy did not match after write")
        }
        return PolicyOutcome.Applied
    }

    private fun matches(actual: SystemUpdateSnapshot?, expected: SystemUpdateSnapshot): Boolean =
        actual != null &&
            actual.policy == expected.policy &&
            actual.windowStart == expected.windowStart &&
            actual.windowEnd == expected.windowEnd &&
            actual.freezePeriods.toSet() == expected.freezePeriods.toSet()

    override fun release(): PolicyOutcome {
        if (!isSupported()) return PolicyOutcome.Unsupported
        val clearOutcome = platform.clear()
        val readBack = if (clearOutcome == PolicyOutcome.Applied) platform.read() else null
        return when {
            clearOutcome != PolicyOutcome.Applied -> clearOutcome
            readBack != null && readBack.isSuccess && readBack.getOrNull() != null ->
                PolicyOutcome.Failed("system update policy was not cleared")
            else -> PolicyOutcome.Applied
        }
    }

    private fun isValidWindow(start: Int, end: Int): Boolean =
        start in MIN_MINUTE..MAX_MINUTE && end in MIN_MINUTE..MAX_MINUTE && start != end

    companion object {
        const val MIN_SDK = Build.VERSION_CODES.N
        const val FREEZE_PERIOD_MIN_SDK = Build.VERSION_CODES.P
        private const val MIN_MINUTE = 0
        private const val MAX_MINUTE = 1439
        private val VALID_POLICIES = setOf(
            SystemUpdateControl.POLICY_AUTOMATIC,
            SystemUpdateControl.POLICY_WINDOWED,
            SystemUpdateControl.POLICY_POSTPONE,
        )
    }
}

/** Android Device Owner platform implementation routing writes through [com.mdmesh.devicepolicy.DpmWrites]. */
internal class DpmSystemUpdatePlatform(
    private val handle: DpmHandle,
) : SystemUpdatePlatform {

    override val sdkInt: Int get() = Build.VERSION.SDK_INT

    override fun isDeviceOwner(): Boolean =
        handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun apply(
        policy: String,
        windowStart: Int?,
        windowEnd: Int?,
        freezePeriods: List<ConfigFreezePeriod>,
    ): PolicyOutcome {
        return try {
            val androidPolicy = buildPolicy(policy, windowStart, windowEnd)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val periods = freezePeriods.map { fp ->
                    FreezePeriod(MonthDay.parse("--${fp.start}"), MonthDay.parse("--${fp.end}"))
                }
                androidPolicy.setFreezePeriods(periods)
            }
            handle.writes.systemUpdatePolicy(androidPolicy)
            PolicyOutcome.Applied
        } catch (e: SystemUpdatePolicy.ValidationFailedException) {
            PolicyOutcome.Failed(e.message ?: "invalid freeze period")
        } catch (e: DateTimeParseException) {
            PolicyOutcome.Failed(e.message ?: "invalid freeze period date")
        } catch (e: IllegalArgumentException) {
            PolicyOutcome.Failed(e.message ?: "invalid system update policy")
        } catch (e: SecurityException) {
            PolicyOutcome.Failed(e.message ?: "not allowed to set system update policy")
        }
    }

    override fun clear(): PolicyOutcome = runCatching {
        handle.writes.systemUpdatePolicy(null)
        PolicyOutcome.Applied
    }.getOrElse { PolicyOutcome.Failed(it.message ?: "failed to clear system update policy") }

    override fun read(): Result<SystemUpdateSnapshot?> = runCatching {
        val current = handle.dpm.systemUpdatePolicy ?: return@runCatching null
        toSnapshot(current)
    }

    private fun buildPolicy(policy: String, windowStart: Int?, windowEnd: Int?): SystemUpdatePolicy =
        when (policy) {
            SystemUpdateControl.POLICY_AUTOMATIC -> SystemUpdatePolicy.createAutomaticInstallPolicy()
            SystemUpdateControl.POLICY_WINDOWED ->
                SystemUpdatePolicy.createWindowedInstallPolicy(requireNotNull(windowStart), requireNotNull(windowEnd))
            SystemUpdateControl.POLICY_POSTPONE -> SystemUpdatePolicy.createPostponeInstallPolicy()
            else -> throw IllegalArgumentException("unsupported system update policy: $policy")
        }

    private fun toSnapshot(policy: SystemUpdatePolicy): SystemUpdateSnapshot {
        val name = when (policy.policyType) {
            SystemUpdatePolicy.TYPE_INSTALL_AUTOMATIC -> SystemUpdateControl.POLICY_AUTOMATIC
            SystemUpdatePolicy.TYPE_INSTALL_WINDOWED -> SystemUpdateControl.POLICY_WINDOWED
            SystemUpdatePolicy.TYPE_POSTPONE -> SystemUpdateControl.POLICY_POSTPONE
            else -> "unknown"
        }
        val isWindowed = policy.policyType == SystemUpdatePolicy.TYPE_INSTALL_WINDOWED
        val freezes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            policy.freezePeriods.map { fp ->
                ConfigFreezePeriod(formatMonthDay(fp.start), formatMonthDay(fp.end))
            }
        } else {
            emptyList()
        }
        return SystemUpdateSnapshot(
            policy = name,
            windowStart = if (isWindowed) policy.installWindowStart else null,
            windowEnd = if (isWindowed) policy.installWindowEnd else null,
            freezePeriods = freezes,
        )
    }

    private fun formatMonthDay(md: MonthDay): String =
        String.format(Locale.US, "%02d-%02d", md.monthValue, md.dayOfMonth)
}
