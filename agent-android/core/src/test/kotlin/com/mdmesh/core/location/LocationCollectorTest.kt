package com.mdmesh.core.location

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.proto.DeviceAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLocationManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/** Active mode ("GPS (fresh fix)") on the framework's LocationManager (Robolectric), API 30+. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [LocationCollectorTest.ScriptedLocationManager::class])
class LocationCollectorTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val lm = context.getSystemService(LocationManager::class.java)
    private val shadowLm: ScriptedLocationManager = Shadow.extract(lm)

    @Before fun activeModeWithGpsAndNetworkOn() {
        shadowOf(context as Application).grantPermissions(*LocationPermissions.forThisDevice().toTypedArray())
        LocationModeStore(context).set(DeviceAction.LOCATION_ACTIVE)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
    }

    @Test fun `indoors, GPS has no fix, so the network provider's fix is reported, not the old cached one`() {
        // An old outdoor GPS fix is all the device has cached (#335).
        shadowLm.setLastKnownLocation(LocationManager.GPS_PROVIDER, fix(LocationManager.GPS_PROVIDER, 1.0, DAY_MS))
        val networkFix = fix(LocationManager.NETWORK_PROVIDER, 2.0)
        shadowLm.answers[LocationManager.NETWORK_PROVIDER] = networkFix

        val reported = collector().collect()

        assertEquals(listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER), shadowLm.askedProviders())
        assertEquals(LocationManager.NETWORK_PROVIDER, reported?.provider)
        assertEquals(2.0, reported!!.lat, 0.0)
        assertEquals(networkFix.time, reported.capturedAt)
    }

    @Test fun `a GPS fix is used at once and the network provider is not asked`() {
        shadowLm.answers[LocationManager.GPS_PROVIDER] = fix(LocationManager.GPS_PROVIDER, 3.0)
        shadowLm.answers[LocationManager.NETWORK_PROVIDER] = fix(LocationManager.NETWORK_PROVIDER, 4.0)

        val reported = collector().collect()

        assertEquals(listOf(LocationManager.GPS_PROVIDER), shadowLm.askedProviders())
        assertEquals(LocationManager.GPS_PROVIDER, reported?.provider)
        assertEquals(3.0, reported!!.lat, 0.0)
    }

    @Test fun `with no position at all, GPS gets the 30 s cold start and network then gets 5 s`() {
        val reported = collector().collect()
        val ended = System.nanoTime()

        assertNull(reported)
        assertEquals(listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER), shadowLm.askedProviders())
        val (gps, network) = shadowLm.asked.map { it.second }
        val gpsWaitMs = TimeUnit.NANOSECONDS.toMillis(network - gps)
        val networkWaitMs = TimeUnit.NANOSECONDS.toMillis(ended - network)
        assertTrue("GPS waited $gpsWaitMs ms", gpsWaitMs >= COLD_START_MS)
        // 5 s; anything near 30 s means the network provider got the cold-start budget too.
        assertTrue("network waited $networkWaitMs ms", networkWaitMs in FIX_MS until COLD_START_MS / 2)
    }

    private fun collector(): LocationCollector {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val users = context.getSystemService(UserManager::class.java)
        val access = LocationPermissionAccess(context, DpmHandle(dpm, ComponentName(context, "Admin"), users))
        return LocationCollector(context, LocationModeStore(context), access)
    }

    private fun fix(provider: String, lat: Double, ageMs: Long = 0) = Location(provider).apply {
        latitude = lat
        longitude = 4.0
        accuracy = 20f
        time = System.currentTimeMillis() - ageMs
    }

    /**
     * Records each request for a current fix (provider, System.nanoTime) and answers it at once from [answers]. A
     * provider with no answer has no fix: it stays silent and the collector's own timeout ends the wait.
     */
    @Implements(LocationManager::class)
    class ScriptedLocationManager : ShadowLocationManager() {
        val asked = CopyOnWriteArrayList<Pair<String, Long>>()
        val answers = ConcurrentHashMap<String, Location>()

        fun askedProviders() = asked.map { it.first }

        @Implementation(minSdk = Build.VERSION_CODES.R)
        override fun getCurrentLocation(
            provider: String,
            cancellationSignal: CancellationSignal?,
            executor: Executor,
            consumer: Consumer<Location>,
        ) {
            asked += provider to System.nanoTime()
            answers[provider]?.let { executor.execute { consumer.accept(it) } }
        }
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60_000L
        const val COLD_START_MS = 30_000L
        const val FIX_MS = 5_000L
    }
}
