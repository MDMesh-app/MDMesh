package com.mdmesh.policy.organization

import android.os.Build
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.DpmHandle

/**
 * Individual managed text fields inside `config.apply.organization` (Device Owner: [NAME] requires API 26+;
 * [LOCK_SCREEN_INFO], [SHORT_SUPPORT_MESSAGE], and [LONG_SUPPORT_MESSAGE] require API 24+).
 */
enum class OrganizationField(val key: String) {
    NAME("name"),
    LOCK_SCREEN_INFO("lockScreenInfo"),
    SHORT_SUPPORT_MESSAGE("shortSupportMessage"),
    LONG_SUPPORT_MESSAGE("longSupportMessage"),
    ;

    companion object {
        fun fromKey(key: String): OrganizationField? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Capability-abstracted Android Device Owner organization identity, lock-screen text, and support
 * message control (`config.apply.organization`, protocol 1.14).
 */
interface OrganizationControl {
    fun isSupported(): Boolean
    fun apply(field: OrganizationField, value: String): PolicyOutcome
    fun release(field: OrganizationField): PolicyOutcome

    companion object {
        const val CAPABILITY_KEY = "organization"
    }
}

/** Safe fallback for JVM wiring/tests when no platform implementation is supplied. */
object UnsupportedOrganizationControl : OrganizationControl {
    override fun isSupported(): Boolean = false
    override fun apply(field: OrganizationField, value: String): PolicyOutcome = PolicyOutcome.Unsupported
    override fun release(field: OrganizationField): PolicyOutcome = PolicyOutcome.Unsupported
}

/** Narrow seam over Android's Device Owner organization text APIs for unit tests. */
interface OrganizationPlatform {
    val sdkInt: Int
    fun isDeviceOwner(): Boolean
    fun write(field: OrganizationField, value: String?): PolicyOutcome
    fun read(field: OrganizationField): Result<String?>
}

/** Device Owner [OrganizationControl] with per-field post-write and post-clear readback verification. */
class DpmOrganizationControl(
    private val platform: OrganizationPlatform,
) : OrganizationControl {

    constructor(handle: DpmHandle) : this(DpmOrganizationPlatform(handle))

    override fun isSupported(): Boolean =
        platform.sdkInt >= MIN_SDK && platform.isDeviceOwner()

    private fun isFieldSupported(field: OrganizationField): Boolean =
        isSupported() && (field != OrganizationField.NAME || platform.sdkInt >= NAME_MIN_SDK)

    override fun apply(field: OrganizationField, value: String): PolicyOutcome {
        if (!isFieldSupported(field)) return PolicyOutcome.Unsupported
        val writeOutcome = platform.write(field, value)
        val readBack = if (writeOutcome == PolicyOutcome.Applied) platform.read(field) else null
        return when {
            writeOutcome != PolicyOutcome.Applied -> writeOutcome
            readBack != null && readBack.isSuccess && readBack.getOrNull() != value ->
                PolicyOutcome.Failed("organization ${field.key} did not match after write")
            else -> PolicyOutcome.Applied
        }
    }

    override fun release(field: OrganizationField): PolicyOutcome {
        if (!isFieldSupported(field)) return PolicyOutcome.Unsupported
        val clearOutcome = platform.write(field, null)
        val readBack = if (clearOutcome == PolicyOutcome.Applied) platform.read(field) else null
        return when {
            clearOutcome != PolicyOutcome.Applied -> clearOutcome
            readBack != null && readBack.isSuccess && !readBack.getOrNull().isNullOrEmpty() ->
                PolicyOutcome.Failed("organization ${field.key} was not cleared")
            else -> PolicyOutcome.Applied
        }
    }

    companion object {
        const val MIN_SDK = Build.VERSION_CODES.N
        /** Device Owner `setOrganizationName`/`getOrganizationName` was added in Android 8.0 (API 26). */
        const val NAME_MIN_SDK = Build.VERSION_CODES.O
    }
}

/** Android Device Owner platform implementation routing all writes through [com.mdmesh.devicepolicy.DpmWrites]. */
internal class DpmOrganizationPlatform(
    private val handle: DpmHandle,
) : OrganizationPlatform {

    override val sdkInt: Int get() = Build.VERSION.SDK_INT

    override fun isDeviceOwner(): Boolean =
        handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun write(field: OrganizationField, value: String?): PolicyOutcome = try {
        when (field) {
            OrganizationField.NAME -> handle.writes.organizationName(value)
            OrganizationField.LOCK_SCREEN_INFO -> handle.writes.lockScreenInfo(value)
            OrganizationField.SHORT_SUPPORT_MESSAGE -> handle.writes.shortSupportMessage(value)
            OrganizationField.LONG_SUPPORT_MESSAGE -> handle.writes.longSupportMessage(value)
        }
        PolicyOutcome.Applied
    } catch (e: SecurityException) {
        PolicyOutcome.Failed(e.message ?: "not allowed to set organization ${field.key}")
    } catch (e: IllegalArgumentException) {
        PolicyOutcome.Failed(e.message ?: "invalid organization ${field.key}")
    }

    override fun read(field: OrganizationField): Result<String?> = runCatching {
        when (field) {
            OrganizationField.NAME -> handle.dpm.getOrganizationName(handle.admin)?.toString()
            OrganizationField.LOCK_SCREEN_INFO -> handle.dpm.deviceOwnerLockScreenInfo?.toString()
            OrganizationField.SHORT_SUPPORT_MESSAGE -> handle.dpm.getShortSupportMessage(handle.admin)?.toString()
            OrganizationField.LONG_SUPPORT_MESSAGE -> handle.dpm.getLongSupportMessage(handle.admin)?.toString()
        }
    }
}
