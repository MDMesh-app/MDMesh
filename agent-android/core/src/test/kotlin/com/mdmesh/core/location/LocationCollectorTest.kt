package com.mdmesh.core.location

import android.Manifest
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.proto.DeviceAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLocationManager
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Active mode ("GPS (fresh fix)") on the framework's LocationManager (Robolectric), API 30+. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocationCollectorTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val lm = context.getSystemService(LocationManager::class.java)
    private val shadowLm: ShadowLocationManager = shadowOf(lm)

    @Before fun activeModeWithACachedFix() {
        shadowOf(context as Application).grantPermissions(*LocationPermissions.forThisDevice().toTypedArray())
        LocationModeStore(context).set(DeviceAction.LOCATION_ACTIVE)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        // An old outdoor GPS fix is all the device has cached (#335).
        shadowLm.setLastKnownLocation(LocationManager.GPS_PROVIDER, fix(LocationManager.GPS_PROVIDER, 1.0))
        ShadowSystemClock.advanceBy(Duration.ofHours(1))
    }

    @Test fun `indoors, GPS has no fix, so the network provider's fix is reported, not the old cached one`() {
        val networkFix = fix(LocationManager.NETWORK_PROVIDER, 2.0)
        // The network provider answers only once it is asked, as on a device.
        val network = thread {
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_FOR_REQUEST_SEC)
            while (!networkAsked() && System.nanoTime() < until) Thread.sleep(POLL_MS)
            if (networkAsked()) shadowLm.simulateLocation(LocationManager.NETWORK_PROVIDER, networkFix)
        }

        val reported = collector().collect()
        network.join()

        assertEquals(LocationManager.NETWORK_PROVIDER, reported?.provider)
        assertEquals(2.0, reported!!.lat, 0.0)
        assertEquals(networkFix.time, reported.capturedAt)
    }

    @Test fun `a GPS fix is used at once and the network provider is not asked`() {
        shadowLm.setLastKnownLocation(LocationManager.GPS_PROVIDER, fix(LocationManager.GPS_PROVIDER, 3.0))

        val reported = collector().collect()

        assertEquals(LocationManager.GPS_PROVIDER, reported?.provider)
        assertEquals(3.0, reported!!.lat, 0.0)
        assertFalse(networkAsked())
    }

    private fun networkAsked() = shadowLm.getLocationRequests(LocationManager.NETWORK_PROVIDER).isNotEmpty()

    private fun collector(): LocationCollector {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val access = LocationPermissionAccess(context, DpmHandle(dpm, ComponentName(context, "Admin")))
        return LocationCollector(context, LocationModeStore(context), access)
    }

    /** A complete fix taken now (Robolectric's clock), so the platform treats it as current. */
    private fun fix(provider: String, lat: Double) = Location(provider).apply {
        latitude = lat
        longitude = 4.0
        accuracy = 20f
        time = System.currentTimeMillis()
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }

    private companion object {
        const val WAIT_FOR_REQUEST_SEC = 15L
        const val POLL_MS = 20L
    }
}
