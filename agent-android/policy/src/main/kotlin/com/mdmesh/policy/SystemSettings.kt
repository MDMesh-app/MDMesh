package com.mdmesh.policy

import android.os.Build
import android.provider.Settings
import com.mdmesh.policy.wifi.DpmHandle

/** The device settings only the `config.apply.system` section sets: screen timeout and time zone. */
interface SystemSettings {
    fun setScreenTimeout(seconds: Int): PolicyOutcome

    /** Turns automatic time zone off and sets [zoneId], an id the caller has checked. */
    fun setTimeZone(zoneId: String): PolicyOutcome

    fun setAutoTimeZone(): PolicyOutcome
}

/** Safe fallback for JVM wiring/tests before an Android Device Owner implementation is supplied. */
object UnsupportedSystemSettings : SystemSettings {
    override fun setScreenTimeout(seconds: Int): PolicyOutcome = PolicyOutcome.Unsupported
    override fun setTimeZone(zoneId: String): PolicyOutcome = PolicyOutcome.Unsupported
    override fun setAutoTimeZone(): PolicyOutcome = PolicyOutcome.Unsupported
}

/** Device Owner implementation: the screen timeout and a fixed time zone need Android 9 (API 28). */
class DeviceOwnerSystemSettings(private val handle: DpmHandle) : SystemSettings {
    private val ownsDevice get() = handle.dpm.isDeviceOwnerApp(handle.admin.packageName)

    override fun setScreenTimeout(seconds: Int): PolicyOutcome {
        if (!ownsDevice || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return PolicyOutcome.Unsupported
        return runCatching {
            handle.dpm.setSystemSetting(handle.admin, Settings.System.SCREEN_OFF_TIMEOUT, (seconds * MILLIS).toString())
            PolicyOutcome.Applied
        }.getOrElse { PolicyOutcome.Failed(it.message ?: "screen timeout") }
    }

    override fun setTimeZone(zoneId: String): PolicyOutcome {
        if (!ownsDevice || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return PolicyOutcome.Unsupported
        return runCatching {
            autoTimeZone(false)
            if (handle.dpm.setTimeZone(handle.admin, zoneId)) {
                PolicyOutcome.Applied
            } else PolicyOutcome.Failed("Android refused time zone $zoneId")
        }.getOrElse { PolicyOutcome.Failed(it.message ?: "time zone") }
    }

    override fun setAutoTimeZone(): PolicyOutcome {
        if (!ownsDevice) return PolicyOutcome.Unsupported
        return runCatching { autoTimeZone(true); PolicyOutcome.Applied }
            .getOrElse { PolicyOutcome.Failed(it.message ?: "automatic time zone") }
    }

    private fun autoTimeZone(on: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            handle.dpm.setAutoTimeZoneEnabled(handle.admin, on)
        } else {
            handle.dpm.setGlobalSetting(handle.admin, Settings.Global.AUTO_TIME_ZONE, if (on) "1" else "0")
        }
    }

    private companion object {
        const val MILLIS = 1000
    }
}
