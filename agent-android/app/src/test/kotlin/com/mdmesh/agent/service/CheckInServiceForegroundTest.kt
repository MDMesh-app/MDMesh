package com.mdmesh.agent.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationManager

/** When Android refuses the foreground, the service stops itself and isn't restarted; the agent's process goes on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckInServiceForegroundTest {
    private val intent = Intent(ApplicationProvider.getApplicationContext(), CheckInService::class.java)
    private val service = Robolectric.buildService(CheckInService::class.java, intent).create().get()

    @Test fun `a background start Android refuses stops the service`() {
        shadowOf(service).setThrowInStartForeground(ForegroundServiceStartNotAllowedException("not allowed"))
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 1))
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test fun `a missing foreground-service permission stops the service`() {
        shadowOf(service).setThrowInStartForeground(SecurityException("FOREGROUND_SERVICE_SPECIAL_USE"))
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 1))
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Config(shadows = [NoChannels::class])
    @Test fun `a notification channel Android refuses does not stop the service`() {
        assertEquals(Service.START_STICKY, service.onStartCommand(intent, 0, 1))
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test fun `an allowed start runs in the foreground as before`() {
        assertEquals(Service.START_STICKY, service.onStartCommand(intent, 0, 1))
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertNotNull(shadowOf(service).lastForegroundNotification)
    }

    /** An OEM's Android that throws where the platform's doesn't. */
    @Implements(NotificationManager::class)
    class NoChannels : ShadowNotificationManager() {
        @Implementation
        override fun createNotificationChannel(channel: NotificationChannel): Unit = throw SecurityException("OEM")
    }
}
