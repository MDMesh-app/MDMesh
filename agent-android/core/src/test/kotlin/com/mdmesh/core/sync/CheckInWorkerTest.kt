package com.mdmesh.core.sync

import androidx.work.ExistingWorkPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CheckInWorkerTest {

    /** WorkManager's unique-work rules: KEEP leaves a pending work alone, REPLACE/APPEND adds a new one. */
    private class FakeQueue : CheckInWorker.Companion.CheckInQueue {
        val pending = linkedMapOf<String, Int>()
        val startupPolicies = mutableListOf<ExistingWorkPolicy>()
        private var nextId = 100
        override fun enqueue(name: String, policy: ExistingWorkPolicy) {
            if (policy == ExistingWorkPolicy.KEEP && name in pending) return
            pending[name] = ++nextId
        }
        override fun enqueueStartup(policy: ExistingWorkPolicy, handledBeforeReconcile: Long?) {
            startupPolicies += policy
            enqueue(CheckInWorker.START_NAME, policy)
        }
        override suspend fun enqueueRetryHandoff(delaySeconds: Long, retryAfterSuccessSeq: Long) =
            enqueue(CheckInWorker.NOW_NAME, ExistingWorkPolicy.KEEP)
        override fun cancel(name: String) {
            pending.remove(name)
        }
    }

    @Test
    fun `a boot makes one start-up check-in through the worker, as before`() {
        // Application.onCreate, then BootReceiver (or a self-update, or provisioning) ask for one each: they must
        // collapse into one work, as they did when both used scheduleNow.
        val queue = FakeQueue()
        CheckInWorker.scheduleOnProcessStart(queue)
        CheckInWorker.scheduleNow(queue)
        assertEquals(listOf("mdm-checkin-now"), queue.pending.keys.toList())
    }

    @Test
    fun `the start-up check-in replaces one a dead process left waiting in backoff`() {
        val queue = FakeQueue().apply { pending["mdm-checkin-now"] = 1 } // hours into its retry backoff
        CheckInWorker.scheduleOnProcessStart(queue)
        assertNotEquals("replaced, not kept", 1, queue.pending["mdm-checkin-now"])
    }

    @Test
    fun `a start-up work left by a pre-release build is cancelled`() {
        val queue = FakeQueue().apply { pending["mdm-checkin-start"] = 1 }
        CheckInWorker.scheduleOnProcessStart(queue)
        assertFalse("mdm-checkin-start" in queue.pending)
    }

    @Test
    fun `a later scheduleNow never replaces the pending one`() {
        // It may be mid-enroll: replacing it could burn the single-use token.
        val queue = FakeQueue().apply { pending["mdm-checkin-now"] = 1 }
        CheckInWorker.scheduleNow(queue)
        assertEquals(1, queue.pending["mdm-checkin-now"])
    }

    @Test
    fun `post-reconciliation startup uses KEEP on start work without cancelling now or prior start work`() {
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
        // Neither existing mdm-checkin-now nor an unfinished mdm-checkin-start work is cancelled or replaced.
        val queue = FakeQueue().apply {
            pending[CheckInWorker.NOW_NAME] = 1
            pending[CheckInWorker.START_NAME] = 2
        }
        CheckInWorker.scheduleAfterStartupReconcile(queue)
        assertEquals("mdm-checkin-now must stay untouched", 1, queue.pending[CheckInWorker.NOW_NAME])
        assertEquals("existing mdm-checkin-start must be kept", 2, queue.pending[CheckInWorker.START_NAME])
        assertEquals(listOf(ExistingWorkPolicy.KEEP), queue.startupPolicies)

        // Repeated calls coalesce to a single mdm-checkin-start work under KEEP.
        val freshQueue = FakeQueue()
        repeat(12) { CheckInWorker.scheduleAfterStartupReconcile(freshQueue) }
        assertEquals(listOf(CheckInWorker.START_NAME), freshQueue.pending.keys.toList())
        assertEquals(101, freshQueue.pending[CheckInWorker.START_NAME])

        // When a prior startup worker timed out while Loading, reconcile uses APPEND_OR_REPLACE once on START_NAME,
        // then returns to KEEP with zero second unique work name.
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(true)
        CheckInWorker.scheduleAfterStartupReconcile(freshQueue)
        assertEquals(listOf(CheckInWorker.START_NAME), freshQueue.pending.keys.toList())
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, freshQueue.startupPolicies.last())
        assertFalse("recovery flag consumed once", CheckInWorker.timedOutLoadingWithoutCheckIn.get())

        CheckInWorker.scheduleAfterStartupReconcile(freshQueue)
        assertEquals(ExistingWorkPolicy.KEEP, freshQueue.startupPolicies.last())
        assertEquals(listOf(CheckInWorker.START_NAME), freshQueue.pending.keys.toList())
    }

    @Test
    fun `scheduleAfterStartupReconcile skips enqueue when startupHandledSeq incremented during reconcile`() {
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(false)
        val before = CheckInWorker.startupHandledSeq.get()

        // Unchanged sequence -> enqueues START_NAME normally.
        val unchangedQueue = FakeQueue()
        CheckInWorker.scheduleAfterStartupReconcile(unchangedQueue, handledBeforeReconcile = before)
        assertEquals(listOf(CheckInWorker.START_NAME), unchangedQueue.pending.keys.toList())

        // Sequence incremented while reconciliation ran -> skips enqueue and clears any stale timeout flag.
        CheckInWorker.timedOutLoadingWithoutCheckIn.set(true)
        CheckInWorker.startupHandledSeq.incrementAndGet()
        val handledQueue = FakeQueue()
        CheckInWorker.scheduleAfterStartupReconcile(handledQueue, handledBeforeReconcile = before)
        assertEquals(emptyList<String>(), handledQueue.pending.keys.toList())
        assertEquals(emptyList<ExistingWorkPolicy>(), handledQueue.startupPolicies)
        assertFalse(CheckInWorker.timedOutLoadingWithoutCheckIn.get())
    }
}
