package com.mdmesh.agent.service

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A reboot or a self-update starts the check-in service, but not without the notification channel it needs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BootReceiverTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun `a reboot starts the service`() = assertStarts(Intent.ACTION_BOOT_COMPLETED)

    @Test fun `a reboot starts the service before the first unlock`() =
        assertStarts(Intent.ACTION_LOCKED_BOOT_COMPLETED)

    @Test fun `a self-update starts the service`() = assertStarts(Intent.ACTION_MY_PACKAGE_REPLACED)

    @Config(shadows = [CheckInServiceForegroundTest.NoChannels::class])
    @Test fun `a reboot does not start the service while its channel is refused`() =
        assertDoesNotStart(Intent.ACTION_BOOT_COMPLETED)

    @Config(shadows = [CheckInServiceForegroundTest.NoChannels::class])
    @Test fun `a reboot before the first unlock does not start the service while its channel is refused`() =
        assertDoesNotStart(Intent.ACTION_LOCKED_BOOT_COMPLETED)

    @Config(shadows = [CheckInServiceForegroundTest.NoChannels::class])
    @Test fun `a self-update does not start the service while its channel is refused`() =
        assertDoesNotStart(Intent.ACTION_MY_PACKAGE_REPLACED)

    private fun assertStarts(action: String) =
        assertEquals(CheckInService::class.java.name, startedBy(action)?.component?.className)

    private fun assertDoesNotStart(action: String) = assertNull(startedBy(action))

    private fun startedBy(action: String): Intent? {
        while (shadowOf(app).nextStartedService != null) Unit
        BootReceiver().onReceive(app, Intent(action))
        return shadowOf(app).nextStartedService
    }
}
