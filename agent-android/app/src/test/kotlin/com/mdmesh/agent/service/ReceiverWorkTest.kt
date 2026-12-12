package com.mdmesh.agent.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBroadcastPendingResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReceiverWorkTest {
    @Test fun `a receiver called directly, with no broadcast to keep alive, ends its work without an exception`() {
        val worked = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = Unit
        }

        val uncaught = catchingUncaught {
            receiver.runAsync("test work") { worked.countDown() }
            assertTrue(worked.await(WAIT_SEC, TimeUnit.SECONDS))
        }

        assertNull(uncaught)
    }

    @Test fun `a broadcast is kept alive until its work ends, then released`() {
        val gate = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = runAsync("test work") { gate.await() }
        }

        val released = deliverBroadcast(receiver)

        assertFalse(released.isDone)
        gate.countDown()
        released.get(WAIT_SEC, TimeUnit.SECONDS)
    }

    private companion object {
        const val WAIT_SEC = 2L
    }
}

/**
 * Sends [receiver] a real broadcast, so `goAsync` has a broadcast to keep alive, and returns a future that completes
 * when the receiver releases it (`PendingResult.finish`).
 */
internal fun deliverBroadcast(receiver: BroadcastReceiver): Future<*> {
    val context: Context = ApplicationProvider.getApplicationContext()
    val action = "com.mdmesh.test.${receiver.javaClass.simpleName}"
    context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
    context.sendBroadcast(Intent(action).setPackage(context.packageName))
    shadowOf(Looper.getMainLooper()).idle()
    val pending = shadowOf(receiver).originalPendingResult
    return Shadow.extract<ShadowBroadcastPendingResult>(pending).future
}

/**
 * Runs [block], then waits [graceSec] for the work it started to end, and returns the first exception any thread
 * left uncaught meanwhile (on a device, the one that would end the process), or null.
 */
internal fun catchingUncaught(graceSec: Long = 2, block: () -> Unit): Throwable? {
    val uncaught = LinkedBlockingQueue<Throwable>()
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught.add(e) }
    try {
        block()
        return uncaught.poll(graceSec, TimeUnit.SECONDS)
    } finally {
        Thread.setDefaultUncaughtExceptionHandler(previous)
    }
}
