package com.mdmesh.core.telemetry

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.BatteryManager
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.kiosk.AndroidUserSetup
import com.mdmesh.core.location.LocationCollector
import com.mdmesh.core.location.LocationModeStore
import com.mdmesh.core.location.LocationPermissionAccess
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DynamicStateCollectorTest {
    @Test fun batteryPercent() {
        assertEquals(25, DynamicStateCollector.batteryPercent(level = 50, scale = 200))
        assertEquals(-1, DynamicStateCollector.batteryPercent(level = 50, scale = 0))
    }

    @Test fun chargingSourceMapping() {
        assertEquals("ac", DynamicStateCollector.chargingSource(BatteryManager.BATTERY_PLUGGED_AC))
        assertEquals("usb", DynamicStateCollector.chargingSource(BatteryManager.BATTERY_PLUGGED_USB))
        assertEquals("wireless", DynamicStateCollector.chargingSource(BatteryManager.BATTERY_PLUGGED_WIRELESS))
        assertEquals("none", DynamicStateCollector.chargingSource(0))
    }

    @Test fun `kioskWaitsFor names the setup wizard only while no kiosk runs`() {
        assertEquals("setupWizard", DynamicStateCollector.kioskWaitsFor(lockTask = false) { true })
        assertNull(DynamicStateCollector.kioskWaitsFor(lockTask = true) { true })
        assertNull(DynamicStateCollector.kioskWaitsFor(lockTask = false) { false })
        assertNull("a read that fails reports nothing", DynamicStateCollector.kioskWaitsFor(lockTask = false) {
            error("prefs")
        })
    }

    @Test fun `screen pinning reads as kiosk active and locked`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val am = context.getSystemService(ActivityManager::class.java)
        shadowOf(am).setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_PINNED)
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val users = context.getSystemService(UserManager::class.java)
        val access = LocationPermissionAccess(context, DpmHandle(dpm, ComponentName(context, "Admin"), users))
        val collector = DynamicStateCollector(
            context,
            LocationCollector(context, LocationModeStore(context), access),
            AndroidUserSetup(context, bootCount = { 1L }),
        )

        val state = collector.collect()

        assertTrue(state.kioskActive)
        assertTrue(state.locked)
        assertNull(state.kioskWaitsFor)
    }
}
