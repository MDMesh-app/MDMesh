package com.mdmesh.core.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class EnrollmentLockTest {

    @Test
    fun `withLock enforces mutual exclusion across concurrent coroutines`() = runTest {
        val lock = EnrollmentLock()
        val active = AtomicInteger(0)
        val maxObserved = AtomicInteger(0)
        val completed = AtomicInteger(0)

        val jobs = (1..8).map {
            async {
                lock.withLock {
                    val now = active.incrementAndGet()
                    maxObserved.accumulateAndGet(now, ::maxOf)
                    delay(10)
                    active.decrementAndGet()
                    completed.incrementAndGet()
                }
            }
        }
        jobs.awaitAll()

        assertEquals(1, maxObserved.get())
        assertEquals(8, completed.get())
    }

    @Test
    fun `tryWithLock acquires immediately when unlocked, including with zero timeout`() = runTest {
        val lock = EnrollmentLock()

        val result = lock.tryWithLock(timeoutMs = 0L) { "acquired" }

        assertEquals("acquired", result)
    }

    @Test
    fun `tryWithLock returns null when lock stays held past timeout`() = runTest {
        val lock = EnrollmentLock()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch {
            lock.withLock {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()

        var ran = false
        val zeroResult = lock.tryWithLock(timeoutMs = 0L) { ran = true }
        val timedResult = lock.tryWithLock(timeoutMs = 50L) { ran = true }

        assertNull(zeroResult)
        assertNull(timedResult)
        assertFalse(ran)

        release.complete(Unit)
        holder.join()

        // Lock is usable again after timeout and holder release.
        assertEquals("ok", lock.tryWithLock(timeoutMs = 0L) { "ok" })
    }

    @Test
    fun `tryWithLock succeeds when holder releases before timeout`() = runTest {
        val lock = EnrollmentLock()
        val entered = CompletableDeferred<Unit>()
        val holder = launch {
            lock.withLock {
                entered.complete(Unit)
                delay(40)
            }
        }
        entered.await()

        val result = lock.tryWithLock(timeoutMs = 200L) { "after-release" }

        holder.join()
        assertEquals("after-release", result)
    }

    @Test
    fun `tryWithLock bounds lock wait only and does not cancel body work`() = runTest {
        val lock = EnrollmentLock()

        val result = lock.tryWithLock(timeoutMs = 10L) {
            delay(500)
            "finished"
        }

        assertEquals("finished", result)
    }

    @Test
    fun `tryWithLock releases lock when block throws`() = runTest {
        val lock = EnrollmentLock()

        val thrown = runCatching {
            lock.tryWithLock(timeoutMs = 100L) { error("boom") }
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertEquals("recovered", lock.tryWithLock(timeoutMs = 0L) { "recovered" })
    }

    @Test
    fun `tryWithLock rejects negative timeout`() {
        val lock = EnrollmentLock()
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                lock.tryWithLock(timeoutMs = -1L) { "never" }
            }
        }
    }

    @Test
    fun `separate EnrollmentManager instances sharing EnrollmentLock post the token once`() = runTest {
        val lock = EnrollmentLock()
        val api = FakeMdmApi().apply { enrollGate = CompletableDeferred() }
        val identity = FakeIdentity(initialId = null)
        val tokens = FakeTokenProvider("tok-shared", attempt = "attempt-0123456789abcdef")
        val env = EnrollmentEnvironment(lock = lock)
        val first = EnrollmentManager(api, identity, tokens, FakeCapabilitySource(), NoopEventSink, env)
        val second = EnrollmentManager(api, identity, tokens, FakeCapabilitySource(), NoopEventSink, env)

        val racers = listOf(
            async { first.ensureEnrolled() },
            async { second.ensureEnrolled() },
        )
        testScheduler.advanceUntilIdle()
        api.enrollGate!!.complete(Unit)

        assertEquals(listOf("srv-1", "srv-1"), racers.awaitAll())
        assertEquals(1, api.enrollRequests.size)
        assertEquals(1, identity.saveCount)
    }
}
