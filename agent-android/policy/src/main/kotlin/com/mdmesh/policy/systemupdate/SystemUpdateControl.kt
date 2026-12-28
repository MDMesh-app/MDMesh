package com.mdmesh.policy.systemupdate

import android.app.admin.FreezePeriod
import android.app.admin.SystemUpdatePolicy
import android.os.Build
import androidx.annotation.RequiresApi
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.proto.ConfigFreezePeriod
import com.mdmesh.proto.ConfigSystemUpdate
import java.time.MonthDay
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

        val validated = when (val result = SystemUpdateValidator.validate(config)) {
            SystemUpdateValidator.Result.UnknownPolicy -> return PolicyOutcome.Unsupported
            is SystemUpdateValidator.Result.Invalid -> return PolicyOutcome.Failed(result.reason)
            is SystemUpdateValidator.Result.Valid -> result
        }

        val freezePeriods = config.freezePeriods.orEmpty()
        // Never silently drop freeze windows on API 24-27 where FreezePeriod does not exist.
        if (freezePeriods.isNotEmpty() && platform.sdkInt < FREEZE_PERIOD_MIN_SDK) {
            return PolicyOutcome.Unsupported
        }

        val writeOutcome = platform.apply(
            validated.policy,
            validated.windowStart,
            validated.windowEnd,
            freezePeriods,
        )
        if (writeOutcome != PolicyOutcome.Applied) return writeOutcome

        val expected = SystemUpdateSnapshot(
            validated.policy,
            validated.windowStart,
            validated.windowEnd,
            freezePeriods,
        )
        val readBack = platform.read()
        if (readBack.isSuccess && !matches(readBack.getOrNull(), expected)) {
            return PolicyOutcome.Failed("system update policy did not match after write")
        }
        return PolicyOutcome.Applied
    }

    private fun matches(actual: SystemUpdateSnapshot?, expected: SystemUpdateSnapshot): Boolean {
        // Compare canonical non-leap day-of-year pairs so AOSP reordering and 02-29 -> 02-28 projection match.
        val actualDays = actual?.let { SystemUpdateValidator.canonicalDayPairs(it.freezePeriods) }
        val expectedDays = SystemUpdateValidator.canonicalDayPairs(expected.freezePeriods)
        return actual != null &&
            actual.policy == expected.policy &&
            actual.windowStart == expected.windowStart &&
            actual.windowEnd == expected.windowEnd &&
            actualDays != null &&
            actualDays == expectedDays
    }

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

    companion object {
        const val MIN_SDK = Build.VERSION_CODES.N
        const val FREEZE_PERIOD_MIN_SDK = Build.VERSION_CODES.P
    }
}

/**
 * Android Device Owner platform implementation routing writes through [com.mdmesh.devicepolicy.DpmWrites].
 *
 * All API 28+ (`FreezePeriod`, `java.time.MonthDay`, `SystemUpdatePolicy.ValidationFailedException`) references
 * stay isolated in [Api28FreezePeriods] so API 24-27 runtimes never verify or load API 26/28 classes.
 */
internal class DpmSystemUpdatePlatform(
    private val handle: DpmHandle,
) : SystemUpdatePlatform {

    override val sdkInt: Int get() = Build.VERSION.SDK_INT

    override fun isDeviceOwner(): Boolean =
        handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    @Suppress("ReturnCount")
    override fun apply(
        policy: String,
        windowStart: Int?,
        windowEnd: Int?,
        freezePeriods: List<ConfigFreezePeriod>,
    ): PolicyOutcome {
        if (freezePeriods.isNotEmpty() && Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return PolicyOutcome.Unsupported
        }
        return try {
            val androidPolicy = buildPolicy(policy, windowStart, windowEnd)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val parsed = freezePeriods.map { fp ->
                    val start = SystemUpdateValidator.parseMonthDay(fp.start)
                        ?: return PolicyOutcome.Failed("invalid freeze period date")
                    val end = SystemUpdateValidator.parseMonthDay(fp.end)
                        ?: return PolicyOutcome.Failed("invalid freeze period date")
                    start to end
                }
                val freezeFailure = Api28FreezePeriods.applyFreezePeriods(androidPolicy, parsed)
                if (freezeFailure != null) return freezeFailure
            }
            handle.writes.systemUpdatePolicy(androidPolicy)
            PolicyOutcome.Applied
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
            Api28FreezePeriods.readFreezePeriods(policy)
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
}

/** Isolated API 28+ helper so ART on API 24-27 never loads [FreezePeriod], [MonthDay], or ValidationFailedException. */
@RequiresApi(Build.VERSION_CODES.P)
private object Api28FreezePeriods {
    fun applyFreezePeriods(
        androidPolicy: SystemUpdatePolicy,
        periods: List<Pair<SystemUpdateValidator.MonthDaySpec, SystemUpdateValidator.MonthDaySpec>>,
    ): PolicyOutcome? = try {
        val frameworkPeriods = periods.map { (start, end) ->
            FreezePeriod(MonthDay.of(start.month, start.day), MonthDay.of(end.month, end.day))
        }
        androidPolicy.setFreezePeriods(frameworkPeriods)
        null
    } catch (e: SystemUpdatePolicy.ValidationFailedException) {
        PolicyOutcome.Failed(e.message ?: "invalid freeze period")
    }

    fun readFreezePeriods(policy: SystemUpdatePolicy): List<ConfigFreezePeriod> =
        policy.freezePeriods.map { fp ->
            ConfigFreezePeriod(formatMonthDay(fp.start), formatMonthDay(fp.end))
        }

    private fun formatMonthDay(md: MonthDay): String =
        String.format(Locale.US, "%02d-%02d", md.monthValue, md.dayOfMonth)
}
