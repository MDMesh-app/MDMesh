package com.mdmesh.agent.service

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** The real heartbeat on the app's Hilt graph. The device isn't enrolled, so its check-in fails at once, offline. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeepAliveReceiverTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun `a heartbeat broadcast is released when its check-in ends`() {
        val released = deliverBroadcast(KeepAliveReceiver())

        // Well before Heartbeat.DEADLINE_MS, which would release it anyway.
        released.get(WAIT_SEC, TimeUnit.SECONDS)
    }

    @Test fun `a heartbeat called directly, with no broadcast to keep alive, ends without an exception`() {
        val receiver = KeepAliveReceiver()

        val uncaught = catchingUncaught {
            receiver.onReceive(context, Intent())
            // The failed check-in is the heartbeat's last step; its release follows.
            val failed = waitFor { receiver.syncStatus.lastError.value }
            assertNotNull("the heartbeat's check-in never ended", failed)
        }

        assertNull(uncaught)
    }

    private fun <T : Any> waitFor(value: () -> T?): T? {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SEC)
        while (System.nanoTime() < until) {
            value()?.let { return it }
            Thread.sleep(POLL_MS)
        }
        return value()
    }

    private companion object {
        const val WAIT_SEC = 20L
        const val POLL_MS = 20L
    }
}
