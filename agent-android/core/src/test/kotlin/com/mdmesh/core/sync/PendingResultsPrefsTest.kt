package com.mdmesh.core.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.proto.CommandResult
import com.mdmesh.proto.CommandStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** The buffer on the real SharedPreferences. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PendingResultsPrefsTest {

    @Test
    fun `a result saved with addNow is there for a new process`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rebooting = CommandResult(
            commandId = "c1",
            status = CommandStatus.DONE,
            detail = "rebooting",
            completedAt = "2026-12-03T00:00:00Z",
        )

        PendingResults(context).addNow(rebooting)

        assertEquals(listOf(rebooting), PendingResults(context).drain())
    }

    @Test
    fun `flush never throws, and an interrupt stays set`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val stopped = Executors.newSingleThreadExecutor().apply { shutdown() }
        PendingResults.PrefsBackup(context, stopped).flush() // submit is rejected

        val busy = CountDownLatch(1)
        val writer = Executors.newSingleThreadExecutor().apply { execute { busy.await() } }
        try {
            Thread.currentThread().interrupt()
            PendingResults.PrefsBackup(context, writer).flush() // the wait is interrupted
            assertTrue("the interrupt is still set", Thread.interrupted())
        } finally {
            Thread.interrupted()
            busy.countDown()
            writer.shutdown()
        }
    }
}
