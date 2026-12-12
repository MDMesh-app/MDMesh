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
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.concurrent.thread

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

        // On disk, not only in the preferences this process caches (the second PendingResults shares them).
        val file = File(context.dataDir, "shared_prefs/mdm_pending_results.xml")
        assertTrue(file.readText(), file.readText().contains("rebooting"))
        assertEquals(listOf(rebooting), PendingResults(context).drain())
    }

    @Test
    fun `flush never throws, and waits for the write through an interrupt, keeping it set`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val stopped = Executors.newSingleThreadExecutor().apply { shutdown() }
        PendingResults.PrefsBackup(context, stopped).flush() // submit is rejected

        val busy = CountDownLatch(1)
        val writer = Executors.newSingleThreadExecutor().apply { execute { busy.await() } }
        val backup = PendingResults.PrefsBackup(context, writer)
        backup.write("saved")
        val caller = Thread.currentThread()
        thread(isDaemon = true) { // frees the writer once flush is waiting
            while (caller.state != Thread.State.WAITING) Thread.yield()
            busy.countDown()
        }
        try {
            caller.interrupt()
            backup.flush()
            assertEquals("on disk", "saved", backup.read())
            assertTrue("the interrupt is still set", Thread.interrupted())
        } finally {
            Thread.interrupted()
            busy.countDown()
            writer.shutdown()
        }
    }
}
