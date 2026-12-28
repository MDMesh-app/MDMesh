package com.mdmesh.policy.systemupdate

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.app.admin.SystemUpdatePolicy
import android.content.ComponentName
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.proto.ConfigFreezePeriod
import com.mdmesh.proto.ConfigSystemUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Robolectric framework tests exercising [DpmSystemUpdatePlatform] and [DpmSystemUpdateControl] directly
 * across API 27 (pre-FreezePeriod, no `NoClassDefFoundError`) and API 28/35 (including `02-29` -> `02-28` readback).
 */
@RunWith(RobolectricTestRunner::class)
class DpmSystemUpdatePlatformTest {

    private lateinit var app: Application
    private lateinit var dpm: DevicePolicyManager
    private lateinit var admin: ComponentName
    private lateinit var handle: DpmHandle
    private lateinit var platform: DpmSystemUpdatePlatform
    private lateinit var control: DpmSystemUpdateControl

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        dpm = app.getSystemService(DevicePolicyManager::class.java)
        admin = ComponentName(app.packageName, "com.mdmesh.agent.admin.AdminReceiver")
        shadowOf(dpm).setDeviceOwner(admin)
        handle = DpmHandle(
            dpm = dpm,
            admin = admin,
            users = app.getSystemService(UserManager::class.java),
        )
        platform = DpmSystemUpdatePlatform(handle)
        control = DpmSystemUpdateControl(platform)
    }

    @Test
    @Config(sdk = [27])
    fun `API 27 applies automatic, windowed, postpone and release without loading API 28 classes`() {
        assertEquals(PolicyOutcome.Applied, control.apply(ConfigSystemUpdate("automatic")))
        assertEquals(SystemUpdatePolicy.TYPE_INSTALL_AUTOMATIC, dpm.systemUpdatePolicy?.policyType)

        assertEquals(
            PolicyOutcome.Applied,
            control.apply(ConfigSystemUpdate("windowed", windowStart = 1380, windowEnd = 120)),
        )
        assertEquals(SystemUpdatePolicy.TYPE_INSTALL_WINDOWED, dpm.systemUpdatePolicy?.policyType)
        assertEquals(1380, dpm.systemUpdatePolicy?.installWindowStart)
        assertEquals(120, dpm.systemUpdatePolicy?.installWindowEnd)

        assertEquals(PolicyOutcome.Applied, control.apply(ConfigSystemUpdate("postpone")))
        assertEquals(SystemUpdatePolicy.TYPE_POSTPONE, dpm.systemUpdatePolicy?.policyType)

        assertEquals(PolicyOutcome.Applied, control.release())
        assertNull(dpm.systemUpdatePolicy)
    }

    @Test
    @Config(sdk = [27])
    fun `API 27 rejects non-empty freezePeriods cleanly without crashing`() {
        val freeze = listOf(ConfigFreezePeriod("11-20", "12-31"))
        assertEquals(
            PolicyOutcome.Unsupported,
            control.apply(ConfigSystemUpdate("automatic", freezePeriods = freeze)),
        )
        assertEquals(
            PolicyOutcome.Unsupported,
            platform.apply("automatic", null, null, freeze),
        )
        assertNull(dpm.systemUpdatePolicy)
    }

    @Test
    @Config(sdk = [28, 35])
    fun `API 28+ applies 02-29 freeze period and succeeds on both raw and canonicalized 02-28 readback`() {
        val config = ConfigSystemUpdate(
            policy = "windowed",
            windowStart = 120,
            windowEnd = 300,
            freezePeriods = listOf(
                ConfigFreezePeriod("11-01", "12-15"),
                ConfigFreezePeriod("02-29", "03-15"),
            ),
        )
        assertEquals(PolicyOutcome.Applied, control.apply(config))

        val readBack = platform.read().getOrThrow()
        assertNotNull(readBack)
        assertEquals("windowed", readBack!!.policy)
        assertEquals(120, readBack.windowStart)
        assertEquals(300, readBack.windowEnd)
        assertEquals(
            SystemUpdateValidator.canonicalDayPairs(config.freezePeriods!!),
            SystemUpdateValidator.canonicalDayPairs(readBack.freezePeriods),
        )

        // Simulate AOSP DevicePolicyManagerService canonicalization on readback (sorted + 02-29 -> 02-28).
        val canonicalizingPlatform = object : SystemUpdatePlatform by platform {
            override fun read(): Result<SystemUpdateSnapshot?> = platform.read().map { snap ->
                snap?.copy(
                    freezePeriods = listOf(
                        ConfigFreezePeriod("02-28", "03-15"),
                        ConfigFreezePeriod("11-01", "12-15"),
                    ),
                )
            }
        }
        assertEquals(PolicyOutcome.Applied, DpmSystemUpdateControl(canonicalizingPlatform).apply(config))

        assertEquals(PolicyOutcome.Applied, control.release())
        assertNull(dpm.systemUpdatePolicy)
    }
}
