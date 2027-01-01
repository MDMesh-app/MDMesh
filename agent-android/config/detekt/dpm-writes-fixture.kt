// Each way code could reach a setter that dpm-writes.yml forbids. The devicepolicy module's dpmWritesFixture task
// checks that detekt reports exactly the lines ending in `// found`. Not compiled: detekt reads it on its own.
package fixture

import android.app.admin.DevicePolicyManager
import android.content.ComponentName

class Handle(val dpm: DevicePolicyManager, val admin: ComponentName)

fun calls(dpm: DevicePolicyManager, maybe: DevicePolicyManager?, handle: Handle, admin: ComponentName) {
    dpm.addUserRestriction(admin, "k") // found
    dpm.addUserRestrictionGlobally("k") // found
    with(dpm) { clearUserRestriction(admin, "k") } // found
    dpm.apply { setCameraDisabled(admin, true) } // found
    handle.dpm.setScreenCaptureDisabled(handle.admin, true) // found
    maybe?.setUninstallBlocked(admin, "p", true) // found
    dpm.run { setLockTaskPackages(admin, arrayOf("p")) } // found
    dpm.setLockTaskFeatures(admin, 0) // found
    dpm.setPermissionGrantState(admin, "p", "q", 0) // found
    dpm.setConfiguredNetworksLockdownState(admin, true) // found
    dpm.setStatusBarDisabled(admin, true) // found
    dpm.setSystemUpdatePolicy(admin, null) // found
    dpm.setGlobalSetting(admin, "adb_enabled", "0") // found
    dpm.setOrganizationName(admin, "Acme") // found
    dpm.setDeviceOwnerLockScreenInfo(admin, "info") // found
    dpm.setShortSupportMessage(admin, "short") // found
    dpm.setLongSupportMessage(admin, "long") // found
    dpm.setUsbDataSignalingEnabled(false) // found
    dpm.setKeyguardDisabled(admin, true) // found
    dpm.setSystemSetting(admin, "screen_off_timeout", "60000") // found
    dpm.setTimeZone(admin, "UTC") // found
    dpm.setAutoTimeEnabled(admin, true) // found
    dpm.setAutoTimeZoneEnabled(admin, true) // found
    dpm.setRequiredPasswordComplexity(0) // found
    dpm.setMaximumTimeToLock(admin, 60_000L) // found
    dpm.setGlobalPrivateDnsModeOpportunistic(admin) // found
    dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, "dns.quad9.net") // found
    val camera: (ComponentName, Boolean) -> Unit = dpm::setCameraDisabled // found
    camera(admin, dpm.getCameraDisabled(admin))
}
