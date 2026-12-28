package com.mdmesh.policy

import android.util.Log
import com.mdmesh.policy.camera.CameraPolicy
import com.mdmesh.policy.camera.CameraPolicyFactory
import com.mdmesh.policy.factoryreset.FactoryResetPolicy
import com.mdmesh.policy.factoryreset.FactoryResetKioskHold
import com.mdmesh.policy.factoryreset.FactoryResetPolicyFactory
import com.mdmesh.policy.factoryreset.FactoryResetWipeHold
import com.mdmesh.policy.keyguard.KeyguardControl
import com.mdmesh.policy.keyguard.KeyguardPolicy
import com.mdmesh.policy.keyguard.KeyguardPolicyFactory
import com.mdmesh.policy.location.LocationServicesPolicy
import com.mdmesh.policy.location.LocationServicesPolicyFactory
import com.mdmesh.policy.organization.DpmOrganizationControl
import com.mdmesh.policy.organization.OrganizationControl
import com.mdmesh.policy.password.DpmPasswordPolicyControl
import com.mdmesh.policy.password.PasswordPolicyControl
import com.mdmesh.policy.privatedns.DpmPrivateDnsControl
import com.mdmesh.policy.privatedns.PrivateDnsControl
import com.mdmesh.policy.safeboot.SafeBootPolicy
import com.mdmesh.policy.safeboot.SafeBootPolicyFactory
import com.mdmesh.policy.screenshots.ScreenshotsPolicy
import com.mdmesh.policy.screenshots.ScreenshotsPolicyFactory
import com.mdmesh.policy.systemupdate.DpmSystemUpdateControl
import com.mdmesh.policy.systemupdate.SystemUpdateControl
import com.mdmesh.policy.uninstallapps.UninstallAppsHold
import com.mdmesh.policy.uninstallapps.UninstallAppsPolicy
import com.mdmesh.policy.uninstallapps.UninstallAppsPolicyFactory
import com.mdmesh.policy.unknownsources.InstallUnknownSourcesPolicy
import com.mdmesh.policy.unknownsources.InstallUnknownSourcesPolicyFactory
import com.mdmesh.policy.unknownsources.UnknownSourcesKioskHold
import com.mdmesh.policy.usbdata.DpmUsbDataSignalingControl
import com.mdmesh.policy.usbdata.UsbDataSignalingControl
import com.mdmesh.policy.usbdata.UsbDataSignalingPolicy
import com.mdmesh.policy.usbdata.UsbDataSignalingPolicyFactory
import com.mdmesh.policy.usbdebugging.UsbDebuggingPolicy
import com.mdmesh.policy.usbdebugging.UsbDebuggingPolicyFactory
import com.mdmesh.policy.usbdebugging.UsbDebuggingSettings
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.policy.wifi.WifiPolicy
import com.mdmesh.policy.wifi.WifiPolicyFactory
import com.mdmesh.policy.wifi.InMemoryWifiRadioOffState
import com.mdmesh.policy.wifi.WifiRadio
import com.mdmesh.policy.wifi.WifiRadioOffState
import com.mdmesh.policy.wifi.WifiRadioPolicy
import com.mdmesh.policy.wifi.WifiRadioPolicyFactory

/**
 * Reports which policy capability keys (from `proto/registry.md`) *this* device
 * actually supports, by probing each policy's strategy factory.
 *
 * This is the bridge between the capability-abstraction layer and the protocol:
 * [supportedPolicyKeys] feeds directly into the `capabilities.policy` array of the
 * [com.mdmesh.proto.CapabilityMatrix]. A capability only appears here if a
 * usable strategy exists, which is exactly what guarantees the server never sends
 * a command the device can't honour.
 *
 * As more policy surfaces are added (bluetooth, camera, kiosk, ...) each registers
 * its factory probe here. The `:core` module wraps this together with app-mgmt,
 * remote-control, and OEM probes to build the full matrix.
 */
@Suppress("LongParameterList") // One optional surface per policy family keeps CapabilityRegistry testable.
class CapabilityRegistry(
    private val handle: DpmHandle,
    /** For the [UserRestrictionToggle]s; shared with `device.wipe`. */
    private val restrictions: RestrictionAccess,
    /** The Wi-Fi radio surface for `wifiRadio`; null (e.g. in instrumented tests) leaves that key unadvertised. */
    private val wifiRadio: WifiRadio? = null,
    /** Persisted `wifiRadio` off state (self-heal across reboots); in memory when not given. */
    private val wifiRadioState: WifiRadioOffState = InMemoryWifiRadioOffState(),
    /** Shared with `device.wipe`: holds Factory reset: Block off once a wipe is accepted (#222). */
    private val wipeHold: FactoryResetWipeHold = FactoryResetWipeHold(),
    /** Holds Factory reset: Block on while the device is in kiosk (the kiosk guard). */
    private val kioskHold: FactoryResetKioskHold = FactoryResetKioskHold.None,
    /** OS system update policy surface (`config.apply.systemUpdate`). */
    private val systemUpdate: SystemUpdateControl = DpmSystemUpdateControl(handle),
    /** Organization identity, lock-screen text, and support messages (`config.apply.organization`). */
    private val organization: OrganizationControl = DpmOrganizationControl(handle),
    /** Global settings surface for `usbDebugging`; null leaves that key unadvertised. */
    private val usbDebuggingSettings: UsbDebuggingSettings? = null,
    /** Holds Install unknown apps: Block on while the device is in kiosk (the kiosk guard). */
    private val unknownSourcesKioskHold: UnknownSourcesKioskHold = UnknownSourcesKioskHold.None,
    /** Holds App uninstalls: Block off while an MDMesh-initiated `app.uninstall` runs. */
    private val uninstallAppsHold: UninstallAppsHold = UninstallAppsHold(),
    /** Platform surface for `usbDataSignaling` (API 31+ with USB HAL 1.3). */
    private val usbDataSignalingControl: UsbDataSignalingControl = DpmUsbDataSignalingControl(handle),
    /** Platform surface for `keyguard`; null leaves that key unadvertised. */
    private val keyguardControl: KeyguardControl? = null,
    /** Screen-lock password policy surface (`config.apply.passwordPolicy`). */
    private val passwordPolicy: PasswordPolicyControl = DpmPasswordPolicyControl(handle),
    /** Global Private DNS policy surface (`config.apply.privateDns`). */
    private val privateDns: PrivateDnsControl = DpmPrivateDnsControl(handle, restrictions),
) {
    @Volatile
    private var systemUpdateSupportedOnce = false

    @Volatile
    private var organizationSupportedOnce = false

    @Volatile
    private var passwordPolicySupportedOnce = false

    @Volatile
    private var privateDnsSupportedOnce = false

    /** Probe errors, logged once per key and error class per interval, plus the recovery. */
    private val probeLog = ProbeErrorLog { message, error ->
        if (error != null) Log.w(TAG, message, error) else Log.i(TAG, message)
    }

    /**
     * Each toggle's factory probe, keyed by capability key. This is the single extension point for on/off policies:
     * add a probe here and both the advertised capabilities ([supportedPolicyKeys]) and the generic `policy.apply` /
     * `config.apply` routing pick it up automatically — no switch to update. Each probe returns null on a device
     * where the policy is unsupported, so a key only appears when a usable strategy exists.
     * Absence == "not advertised" == "never commanded".
     */
    private val toggles = TogglePolicyResolver(
        linkedMapOf<String, () -> TogglePolicy?>(
            WifiPolicy.CAPABILITY_KEY to { WifiPolicyFactory.create(handle) },
            CameraPolicy.CAPABILITY_KEY to { CameraPolicyFactory.create(handle) },
            LocationServicesPolicy.CAPABILITY_KEY to { LocationServicesPolicyFactory.create(handle) },
            ScreenshotsPolicy.CAPABILITY_KEY to { ScreenshotsPolicyFactory.create(handle) },
            restrictionToggle("bluetooth"),
            restrictionToggle("usbStorage"),
            FactoryResetPolicy.CAPABILITY_KEY to { FactoryResetPolicyFactory.create(handle, wipeHold, kioskHold) },
            SafeBootPolicy.CAPABILITY_KEY to { SafeBootPolicyFactory.create(handle) },
            restrictionToggle("modifyAccounts"),
            restrictionToggle("mobileNetworks"),
            restrictionToggle("dataRoaming"),
            restrictionToggle("airplaneMode"),
            restrictionToggle("tethering"),
            restrictionToggle("outgoingCalls"),
            restrictionToggle("sms"),
            restrictionToggle("networkReset"),
            restrictionToggle("bluetoothSharing"),
            UsbDebuggingPolicy.CAPABILITY_KEY to {
                UsbDebuggingPolicyFactory.create(restrictions, usbDebuggingSettings)
            },
            InstallUnknownSourcesPolicy.CAPABILITY_KEY to {
                InstallUnknownSourcesPolicyFactory.create(restrictions, unknownSourcesKioskHold)
            },
            UninstallAppsPolicy.CAPABILITY_KEY to {
                UninstallAppsPolicyFactory.create(restrictions, uninstallAppsHold)
            },
            UsbDataSignalingPolicy.CAPABILITY_KEY to {
                UsbDataSignalingPolicyFactory.create(usbDataSignalingControl)
            },
            KeyguardPolicy.CAPABILITY_KEY to {
                KeyguardPolicyFactory.create(keyguardControl)
            },
            WifiRadioPolicy.CAPABILITY_KEY to { WifiRadioPolicyFactory.create(handle, wifiRadio, wifiRadioState) },
        ),
        onProbeError = probeLog::failed,
        onProbeOk = probeLog::recovered,
    )

    /**
     * The toggle policies with a working strategy on this device right now, keyed by capability key, plus the keys
     * whose probe threw on this read ([ResolvedToggles.errors]: fail closed, never treat them as unsupported).
     *
     * Resolve per operation; never inject or store the result. Device-Owner status flips to true partway through
     * QR provisioning, after this process may have started (#76), so a stored map misses every Device-Owner policy
     * for the life of the process. Pass `registry::togglePolicies` instead. Each policy is created once and the
     * same instance is returned on every later call (see [TogglePolicyResolver]). TogglePolicyWiringTest fails
     * the build when production code stores or injects the result.
     */
    fun togglePolicies(): ResolvedToggles = toggles.current()

    /**
     * The set of policy keys with a working strategy on this device — derived from the
     * registered strategies, so it can never drift from what can actually be applied.
     * A key whose check threw on this read stays advertised if it resolved before (so the
     * server keeps sending it and the agent keeps retrying); see [ResolvedToggles.advertisedKeys].
     * Each entry corresponds to a row in `proto/registry.md` § policy.
     */
    fun supportedPolicyKeys(): List<String> = buildList {
        addAll(togglePolicies().advertisedKeys)
        if (isSystemUpdateSupported()) {
            add(SystemUpdateControl.CAPABILITY_KEY)
        }
        if (isPasswordPolicySupported()) {
            add(PasswordPolicyControl.CAPABILITY_KEY)
        }
    }

    /**
     * Network policy capability keys supported on this device, emitted in `capabilities.network` and flattened
     * server-side to `network.<key>` (see `proto/registry.md` § network).
     */
    fun supportedNetworkKeys(): List<String> = buildList {
        if (isPrivateDnsSupported()) {
            add(PrivateDnsControl.CAPABILITY_KEY)
        }
    }

    private fun isSystemUpdateSupported(): Boolean = runCatching { systemUpdate.isSupported() }.fold(
        onSuccess = { supported ->
            probeLog.recovered(SystemUpdateControl.CAPABILITY_KEY)
            if (supported) systemUpdateSupportedOnce = true
            supported
        },
        onFailure = { error ->
            probeLog.failed(SystemUpdateControl.CAPABILITY_KEY, error)
            systemUpdateSupportedOnce
        },
    )

    /**
     * Dynamically probed `capabilities.device` keys (flattened to `device.<key>` by the server).
     * Each entry corresponds to a row in `proto/registry.md` § device.
     */
    fun supportedDeviceKeys(): List<String> = buildList {
        if (isOrganizationSupported()) {
            add(OrganizationControl.CAPABILITY_KEY)
        }
    }

    private fun isOrganizationSupported(): Boolean = runCatching { organization.isSupported() }.fold(
        onSuccess = { supported ->
            probeLog.recovered(OrganizationControl.CAPABILITY_KEY)
            if (supported) organizationSupportedOnce = true
            supported
        },
        onFailure = { error ->
            probeLog.failed(OrganizationControl.CAPABILITY_KEY, error)
            organizationSupportedOnce
        },
    )

    private fun isPasswordPolicySupported(): Boolean = runCatching { passwordPolicy.isSupported() }.fold(
        onSuccess = { supported ->
            probeLog.recovered(PasswordPolicyControl.CAPABILITY_KEY)
            if (supported) passwordPolicySupportedOnce = true
            supported
        },
        onFailure = { error ->
            probeLog.failed(PasswordPolicyControl.CAPABILITY_KEY, error)
            passwordPolicySupportedOnce
        },
    )

    private fun isPrivateDnsSupported(): Boolean = runCatching { privateDns.isSupported() }.fold(
        onSuccess = { supported ->
            probeLog.recovered(PrivateDnsControl.CAPABILITY_KEY)
            if (supported) privateDnsSupportedOnce = true
            supported
        },
        onFailure = { error ->
            probeLog.failed(PrivateDnsControl.CAPABILITY_KEY, error)
            privateDnsSupportedOnce
        },
    )

    private fun restrictionToggle(key: String): Pair<String, () -> TogglePolicy?> =
        key to { UserRestrictionToggle.create(key, restrictions) }

    /** Convenience: resolve the live [DeviceControl] facade for this device. */
    fun deviceControl(): DeviceControl? {
        val wifi = WifiPolicyFactory.create(handle) ?: return null
        return DefaultDeviceControl(wifi)
    }

    private companion object {
        const val TAG = "CapabilityRegistry"
    }
}

/** Default [DeviceControl] facade wiring the selected strategies together. */
internal class DefaultDeviceControl(
    override val wifi: WifiPolicy,
) : DeviceControl
