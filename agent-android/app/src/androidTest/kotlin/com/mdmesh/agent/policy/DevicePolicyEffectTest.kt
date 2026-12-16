package com.mdmesh.agent.policy

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mdmesh.agent.admin.AdminReceiver
import com.mdmesh.policy.CapabilityRegistry
import com.mdmesh.policy.DeviceOwnerAppAccess
import com.mdmesh.policy.DpmRestrictionAccess
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.TogglePolicy
import com.mdmesh.policy.UserRestrictions
import com.mdmesh.policy.camera.CameraPolicy
import com.mdmesh.policy.factoryreset.FactoryResetPolicy
import com.mdmesh.policy.factoryreset.FactoryResetPolicyFactory
import com.mdmesh.policy.factoryreset.FactoryResetWipeHold
import com.mdmesh.policy.location.LocationServicesPolicy
import com.mdmesh.policy.safeboot.SafeBootPolicy
import com.mdmesh.policy.safeboot.SafeBootPolicyFactory
import com.mdmesh.policy.screenshots.ScreenshotsPolicy
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.policy.wifi.WifiPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closes the one gap the JVM suite structurally cannot: that the agent's `DevicePolicyManager` calls
 * actually move real OS state. The JVM tests fake `TogglePolicy` and can only prove the agent computes
 * the *right DPM call*; these prove Android honours it, and — more importantly — that the polarity
 * survives the trip through the platform, where the DPM APIs speak the opposite language
 * (`setCameraDisabled(admin, !enabled)` vs. the protocol's `true = allowed`).
 *
 * Everything here needs the app to be **Device Owner**, which the test cannot grant itself. On a
 * non-DO device these tests report *skipped*, never *passed*: a skip means the DPM contract is
 * UNVERIFIED. Provision first, then run:
 *
 * ```
 * adb shell dpm set-device-owner com.mdmesh.agent.debug/com.mdmesh.agent.admin.AdminReceiver
 * ./gradlew :app:connectedDebugAndroidTest
 * ```
 *
 * (the admin component is `com.mdmesh.agent.admin.AdminReceiver`; only the package carries the
 * `.debug` suffix). `set-device-owner` fails if the device has accounts — factory reset it first.
 *
 * Non-destructive by construction: the original device state is captured in [setUp] and restored in
 * [tearDown], which runs even when a test fails, so a red run never leaves a phone with its camera
 * disabled, its factory reset blocked or its Safe Mode blocked.
 */
@RunWith(AndroidJUnit4::class)
class DevicePolicyEffectTest {

    private lateinit var context: Context
    private lateinit var dpm: DevicePolicyManager
    private lateinit var handle: DpmHandle
    private lateinit var location: LocationManager
    private lateinit var users: UserManager

    /** Pre-test device state, restored unconditionally so a failure cannot brick the device's UX. */
    private lateinit var original: Map<String, Boolean>

    private val doProvisioningHint: String
        get() = "This device is not Device Owner, so no DPM policy can be enforced and nothing can be " +
            "verified. Provision it first: adb shell dpm set-device-owner " +
            "${context.packageName}/${AdminReceiver::class.java.name}"

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        location = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        users = context.getSystemService(UserManager::class.java)
        handle = DpmHandle(dpm, AdminReceiver.componentName(context), users)

        assumeTrue(doProvisioningHint, dpm.isDeviceOwnerApp(context.packageName))

        original = captureDeviceState()
    }

    @After
    fun tearDown() {
        if (::original.isInitialized) restoreDeviceState(original)
    }

    /**
     * The probe chain against a live DPM: `isSupported()` -> factory -> [CapabilityRegistry].
     * This is precisely what a JVM test cannot assert, because the mockable `android.jar` makes
     * `isDeviceOwnerApp` report false and every factory return null.
     */
    @Test
    fun deviceOwnerRegistersTheDoGatedPoliciesInTheCapabilityRegistry() {
        val toggles = registry().togglePolicies()

        assertTrue(
            "a Device Owner must advertise factoryReset; the server gates on this token",
            FactoryResetPolicy.CAPABILITY_KEY in toggles,
        )
        assertTrue(
            "a Device Owner must advertise safeBoot; the server gates on this token",
            SafeBootPolicy.CAPABILITY_KEY in toggles,
        )
        assertTrue(
            "a Device Owner must advertise the other DO-gated toggles too",
            "camera" in toggles && "screenshots" in toggles && "usbStorage" in toggles,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            assertTrue("Android 8+ Device Owners must advertise bluetooth", "bluetooth" in toggles)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            assertTrue(
                "Android 11+ Device Owners must advertise location-services control",
                LocationServicesPolicy.CAPABILITY_KEY in toggles,
            )
        }
    }

    @Test
    fun factoryResetFalseBlocksTheWipeAndTrueReleasesIt() {
        val policy = requireNotNull(FactoryResetPolicyFactory.create(handle, FactoryResetWipeHold())) {
            "factoryReset resolved no strategy on a Device Owner — the probe chain is broken"
        }

        // Read back the real OS state, not the agent's own report of it.
        assertTogglesDeviceState(
            toggle = policy,
            describe = "factoryReset",
            isBlockedOnDevice = { restrictionActive(UserRestrictions.DISALLOW_FACTORY_RESET) },
        )
    }

    @Test
    fun safeBootFalseBlocksSafeModeAndTrueReleasesIt() {
        val policy = requireNotNull(SafeBootPolicyFactory.create(handle)) {
            "safeBoot resolved no strategy on a Device Owner — the probe chain is broken"
        }

        // Read back the real OS state, not the agent's own report of it.
        assertTogglesDeviceState(
            toggle = policy,
            describe = "safeBoot",
            isBlockedOnDevice = { restrictionActive(UserRestrictions.DISALLOW_SAFE_BOOT) },
        )
    }

    @Test
    fun cameraFalseDisablesTheCameraAndTrueRestoresIt() {
        val toggle = toggleFor(CameraPolicy.CAPABILITY_KEY)
        assertTogglesDeviceState(
            toggle = toggle,
            describe = CameraPolicy.CAPABILITY_KEY,
            isBlockedOnDevice = { dpm.getCameraDisabled(handle.admin) },
        )
    }

    @Test
    fun screenshotsFalseDisablesCaptureAndTrueRestoresIt() {
        val toggle = toggleFor(ScreenshotsPolicy.CAPABILITY_KEY)
        assertTogglesDeviceState(
            toggle = toggle,
            describe = ScreenshotsPolicy.CAPABILITY_KEY,
            isBlockedOnDevice = { dpm.getScreenCaptureDisabled(handle.admin) },
        )
    }

    /** Block, then the configuration stops managing the key: the release lifts the block on the real device. */
    @Test
    fun notManagedAfterBlockLiftsScreenshotsFactoryResetAndWifiSettings() {
        val blocked = mapOf(
            ScreenshotsPolicy.CAPABILITY_KEY to { dpm.getScreenCaptureDisabled(handle.admin) },
            FactoryResetPolicy.CAPABILITY_KEY to { restrictionActive(UserRestrictions.DISALLOW_FACTORY_RESET) },
            WifiPolicy.CAPABILITY_KEY to { restrictionActive(UserRestrictions.DISALLOW_CONFIG_WIFI) },
        )
        for ((key, isBlockedOnDevice) in blocked) {
            val toggle = toggleFor(key)
            assertEquals("$key(false) must be accepted by the DPM", PolicyOutcome.Applied, toggle.setEnabled(false))
            assertTrue("$key(false) must block the action on the real device", isBlockedOnDevice())
            val release = (toggle as? ReleasablePolicy)?.release()
            assertEquals("$key: Not managed must release the block", PolicyOutcome.Applied, release)
            assertFalse("$key: the release must unblock the action on the real device", isBlockedOnDevice())
        }
    }

    @Test
    fun locationServicesFalseDisablesLocationAndTrueRestoresIt() {
        assumeTrue("Location services policy needs Android 11/API 30", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        val toggle = toggleFor(LocationServicesPolicy.CAPABILITY_KEY)
        assertTogglesDeviceState(
            toggle = toggle,
            describe = LocationServicesPolicy.CAPABILITY_KEY,
            isBlockedOnDevice = { !location.isLocationEnabled },
        )
        assertTrue(
            "a managed Location-services setting must remain locked after either On or Off",
            restrictionActive(UserRestrictions.DISALLOW_CONFIG_LOCATION),
        )
    }

    @Test
    fun bluetoothFalseBlocksBluetoothAndTrueReleasesIt() {
        assumeTrue("Bluetooth restriction needs Android 8/API 26", Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        assertTogglesRestrictions("bluetooth")
    }

    @Test
    fun usbStorageFalseBlocksUsbStorageAndTrueReleasesIt() = assertTogglesRestrictions("usbStorage")

    /**
     * A restriction toggle, read back through [UserManager] (every source). A device where another source also
     * holds one of them is skipped: Allow is deferred there, by design. Ours is cleared first ([tearDown] restores it).
     */
    private fun assertTogglesRestrictions(key: String) {
        val restrictions = requireNotNull(UserRestrictions.forKey(key))
        restrictions.forEach { dpm.clearUserRestriction(handle.admin, it) }
        assumeTrue(
            "another admin or the system also blocks $key on this device",
            restrictions.none(users::hasUserRestriction),
        )
        assertTogglesDeviceState(toggleFor(key), key) { restrictions.all(users::hasUserRestriction) }
    }

    /**
     * The polarity contract, asserted against the platform rather than a fake: `setEnabled(false)`
     * must leave the device *blocked*, `setEnabled(true)` must leave it *usable*. An inversion here
     * is the failure mode that reports `done` to the server while doing the exact opposite.
     */
    private fun assertTogglesDeviceState(
        toggle: TogglePolicy,
        describe: String,
        isBlockedOnDevice: () -> Boolean,
    ) {
        assertEquals("$describe(false) must be accepted by the DPM", PolicyOutcome.Applied, toggle.setEnabled(false))
        assertTrue("$describe(false) must block the action on the real device", isBlockedOnDevice())

        assertEquals("$describe(true) must be accepted by the DPM", PolicyOutcome.Applied, toggle.setEnabled(true))
        assertFalse("$describe(true) must unblock the action on the real device", isBlockedOnDevice())
    }

    private fun toggleFor(capabilityKey: String): TogglePolicy =
        requireNotNull(registry().togglePolicies()[capabilityKey]) {
            "no strategy registered for '$capabilityKey' on a Device Owner"
        }

    private fun registry() = CapabilityRegistry(handle, DpmRestrictionAccess(handle, users))

    /** The restrictions of every restriction toggle, which the tests above may change. */
    private val toggleRestrictions get() = UserRestrictions.TOGGLE_KEYS.keys.flatMap { UserRestrictions.forKey(it)!! }

    private fun restrictionActive(key: String): Boolean =
        readRestrictions().getBoolean(key, false)

    /**
     * Hiding and suspending move real OS state, and each is lifted again: the device must be left as it was. Uses a
     * harmless preinstalled app, and skips (not passes) when the image has none of the usual ones.
     */
    @Test
    fun appAccessHidesShowsSuspendsAndUnsuspendsAnInstalledApp() {
        val pm = context.packageManager
        val access = DeviceOwnerAppAccess(context, handle)
        val app = harmlessApps.firstOrNull {
            access.installed(it) && !access.isHidden(it) && !dpm.isPackageSuspended(handle.admin, it)
        }
        assumeTrue("No harmless unrestricted preinstalled app on this image: nothing was verified", app != null)
        requireNotNull(app)
        assertTrue("a Device Owner supports app access", access.supported)
        try {
            assertTrue(access.setHidden(app, true))
            assertTrue("a hidden app reads as hidden", access.isHidden(app))
            assertTrue("a hidden app is still installed", access.installed(app))
            assertTrue(access.setHidden(app, false))
            assertFalse(access.isHidden(app))

            assertTrue(access.setSuspended(app, true))
            assertTrue("suspended by our admin", dpm.isPackageSuspended(handle.admin, app))
            assertTrue(access.setSuspended(app, false))
            assertFalse(dpm.isPackageSuspended(handle.admin, app))
            assertTrue("shown and unsuspended, the app is as it was", pm.getLaunchIntentForPackage(app) != null)
        } finally {
            access.setHidden(app, false)
            access.setSuspended(app, false)
        }
    }

    private val harmlessApps = listOf(
        "com.google.android.calculator", "com.android.calculator2", "com.google.android.deskclock",
        "com.android.deskclock", "com.google.android.apps.maps", "com.android.chrome",
    )

    private fun readRestrictions(): Bundle = dpm.getUserRestrictions(handle.admin)

    /** Snapshot of everything these tests touch, keyed so [restoreDeviceState] can invert it back. */
    private fun captureDeviceState(): Map<String, Boolean> = buildMap {
        put(
            restrictionKey(UserRestrictions.DISALLOW_FACTORY_RESET),
            restrictionActive(UserRestrictions.DISALLOW_FACTORY_RESET),
        )
        put(
            restrictionKey(UserRestrictions.DISALLOW_SAFE_BOOT),
            restrictionActive(UserRestrictions.DISALLOW_SAFE_BOOT),
        )
        toggleRestrictions.forEach { put(restrictionKey(it), restrictionActive(it)) }
        put(
            restrictionKey(UserRestrictions.DISALLOW_CONFIG_WIFI),
            restrictionActive(UserRestrictions.DISALLOW_CONFIG_WIFI),
        )
        put("cameraDisabled", dpm.getCameraDisabled(handle.admin))
        put("screenCaptureDisabled", dpm.getScreenCaptureDisabled(handle.admin))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            put("locationEnabled", location.isLocationEnabled)
            put(
                restrictionKey(UserRestrictions.DISALLOW_CONFIG_LOCATION),
                restrictionActive(UserRestrictions.DISALLOW_CONFIG_LOCATION),
            )
        }
    }

    /** Restores the pre-test state through the same public strategies the agent uses. */
    private fun restoreDeviceState(state: Map<String, Boolean>) {
        runCatching {
            val toggles = registry().togglePolicies()
            // The strategies speak "allowed", the DPM speaks "blocked": invert on the way back.
            toggles[FactoryResetPolicy.CAPABILITY_KEY]
                ?.setEnabled(state.getValue(restrictionKey(UserRestrictions.DISALLOW_FACTORY_RESET)).not())
            toggles[SafeBootPolicy.CAPABILITY_KEY]
                ?.setEnabled(state.getValue(restrictionKey(UserRestrictions.DISALLOW_SAFE_BOOT)).not())
            // Our admin's own entries, one by one: a toggle sets all of its restrictions together.
            toggleRestrictions.forEach {
                if (state.getValue(restrictionKey(it))) dpm.addUserRestriction(handle.admin, it)
                else dpm.clearUserRestriction(handle.admin, it)
            }
            toggles[WifiPolicy.CAPABILITY_KEY]
                ?.setEnabled(state.getValue(restrictionKey(UserRestrictions.DISALLOW_CONFIG_WIFI)).not())
            toggles[CameraPolicy.CAPABILITY_KEY]?.setEnabled(state.getValue("cameraDisabled").not())
            toggles[ScreenshotsPolicy.CAPABILITY_KEY]?.setEnabled(state.getValue("screenCaptureDisabled").not())
            state["locationEnabled"]?.let { enabled ->
                val locationPolicy = toggles[LocationServicesPolicy.CAPABILITY_KEY] ?: return@let
                locationPolicy.setEnabled(enabled)
                // setEnabled deliberately locks the setting. Restore the pre-test lock state too, otherwise every
                // instrumentation test leaves Settings unable to change Location even when it began unlocked.
                if (!state.getValue(restrictionKey(UserRestrictions.DISALLOW_CONFIG_LOCATION))) {
                    (locationPolicy as? ReleasablePolicy)?.release()
                }
            }
        }
    }

    private fun restrictionKey(restriction: String) = "restriction:$restriction"
}
