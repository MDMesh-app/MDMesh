package com.mdmesh.core.telemetry

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.app.admin.SystemUpdateInfo
import android.content.ComponentName
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecurityCollectorTest {
    // 2024-01-01 is epoch day 19723.
    @Test fun computesPatchAgeInDays() {
        assertEquals(31, SecurityCollector.patchAgeDays("2023-12-01", nowEpochDay = 19723))
    }

    @Test fun nullPatchYieldsNull() {
        assertNull(SecurityCollector.patchAgeDays(null, nowEpochDay = 19723))
    }

    @Test fun unparseablePatchYieldsNull() {
        assertNull(SecurityCollector.patchAgeDays("not-a-date", nowEpochDay = 19723))
    }

    @Test fun mapsPendingUpdateSecurityPatchState() {
        assertEquals(true, SecurityCollector.mapSecurityPatchState(SystemUpdateInfo.SECURITY_PATCH_STATE_TRUE))
        assertEquals(false, SecurityCollector.mapSecurityPatchState(SystemUpdateInfo.SECURITY_PATCH_STATE_FALSE))
        assertNull(SecurityCollector.mapSecurityPatchState(SystemUpdateInfo.SECURITY_PATCH_STATE_UNKNOWN))
    }

    @Test fun guardsPendingUpdateTimestamp() {
        val ts = 1_735_689_600_000L
        assertEquals(
            ts to true,
            SecurityCollector.toPendingSystemUpdate(ts, SystemUpdateInfo.SECURITY_PATCH_STATE_TRUE),
        )
        assertEquals(
            ts to false,
            SecurityCollector.toPendingSystemUpdate(ts, SystemUpdateInfo.SECURITY_PATCH_STATE_FALSE),
        )
        assertEquals(
            ts to null,
            SecurityCollector.toPendingSystemUpdate(ts, SystemUpdateInfo.SECURITY_PATCH_STATE_UNKNOWN),
        )
        assertNull(
            SecurityCollector.toPendingSystemUpdate(0L, SystemUpdateInfo.SECURITY_PATCH_STATE_TRUE),
        )
        assertNull(
            SecurityCollector.toPendingSystemUpdate(-1L, SystemUpdateInfo.SECURITY_PATCH_STATE_FALSE),
        )
    }

    @Test fun collectsPasswordCompliantWhenDeviceOwnerAndNullWhenNot() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dpm = app.getSystemService(DevicePolicyManager::class.java)
        val users = app.getSystemService(UserManager::class.java)
        val admin = ComponentName(app, "com.mdmesh.agent.admin.AdminReceiver")
        val collector = SecurityCollector(app, DpmHandle(dpm, admin, users))

        // Not Device Owner -> passwordCompliant is null.
        assertNull(collector.collect().passwordCompliant)

        // Device Owner -> reflects DevicePolicyManager.isActivePasswordSufficient().
        shadowOf(dpm).setDeviceOwner(admin)
        shadowOf(dpm).setActivePasswordSufficient(true)
        assertEquals(true, collector.collect().passwordCompliant)

        shadowOf(dpm).setActivePasswordSufficient(false)
        assertEquals(false, collector.collect().passwordCompliant)
    }
}
