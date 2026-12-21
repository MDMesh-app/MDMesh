package com.mdmesh.policy

import android.os.Build
import com.mdmesh.policy.wifi.DpmHandle

/** What the device says about who manages it, used only by the additive `config.apply.organization` section. */
interface OrganizationInfo {
    /** Sets [field] to [value], or clears it when [value] is null. */
    fun set(field: String, value: String?): PolicyOutcome

    companion object {
        /** The organization name (Settings, quick settings footer). */
        const val NAME = "name"

        /** The short message shown when a blocked setting is tapped. */
        const val SUPPORT_MESSAGE = "supportMessage"

        /** The Device Owner's lock screen text, the one `device.lockscreenMessage` sets. */
        const val LOCK_SCREEN_INFO = "lockScreenInfo"
    }
}

/** Safe fallback for JVM wiring/tests before an Android Device Owner implementation is supplied. */
object UnsupportedOrganizationInfo : OrganizationInfo {
    override fun set(field: String, value: String?): PolicyOutcome = PolicyOutcome.Unsupported
}

/** Device Owner implementation: `DevicePolicyManager`'s organization name, support message and lock screen info. */
class DeviceOwnerOrganizationInfo(private val handle: DpmHandle) : OrganizationInfo {
    override fun set(field: String, value: String?): PolicyOutcome {
        // Android 7 lets only a profile owner set the name.
        val minSdk = if (field == OrganizationInfo.NAME) Build.VERSION_CODES.O else Build.VERSION_CODES.N
        val supported = Build.VERSION.SDK_INT >= minSdk && handle.dpm.isDeviceOwnerApp(handle.admin.packageName)
        return if (!supported) {
            PolicyOutcome.Unsupported
        } else {
            runCatching {
                when (field) {
                    OrganizationInfo.NAME -> handle.dpm.setOrganizationName(handle.admin, value)
                    OrganizationInfo.SUPPORT_MESSAGE -> handle.dpm.setShortSupportMessage(handle.admin, value)
                    OrganizationInfo.LOCK_SCREEN_INFO -> handle.dpm.setDeviceOwnerLockScreenInfo(handle.admin, value)
                    else -> return PolicyOutcome.Unsupported
                }
                PolicyOutcome.Applied
            }.getOrElse { PolicyOutcome.Failed(it.message ?: "organization $field") }
        }
    }
}
