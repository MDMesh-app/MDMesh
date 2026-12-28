package com.mdmesh.core.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Process-wide mutual exclusion around enrollment state and single-use token consumption.
 *
 * Serializes [EnrollmentManager] and provisioning entry points (`AdminReceiver`,
 * `AdminPolicyComplianceActivity`, and future ADB enrollment) so concurrent paths never race on
 * token writes or enrollment handshakes. Backed by a non-reentrant [Mutex]: callers holding this
 * lock must not call [EnrollmentManager.ensureEnrolled] from inside the critical section.
 */
class EnrollmentLock(private val mutex: Mutex = Mutex()) {

    /** Suspends until the lock is free, then runs [block] exclusively. */
    suspend fun <T> withLock(block: suspend () -> T): T = mutex.withLock { block() }

    /**
     * Tries to acquire the lock within [timeoutMs] milliseconds and run [block]; returns `null` if
     * the lock could not be acquired in time. Once acquired, [block] itself is not bounded by
     * [timeoutMs] — the timeout caps waiting for the lock, not completing the work.
     */
    suspend fun <T> tryWithLock(timeoutMs: Long, block: suspend () -> T): T? {
        require(timeoutMs >= 0L) { "timeoutMs must be >= 0, was $timeoutMs" }
        if (!acquireWithin(timeoutMs)) return null
        return try {
            block()
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun acquireWithin(timeoutMs: Long): Boolean = when {
        mutex.tryLock() -> true
        timeoutMs == 0L -> false
        else -> {
            var locked = false
            try {
                withTimeoutOrNull(timeoutMs) {
                    mutex.lock()
                    locked = true
                }
            } catch (e: CancellationException) {
                if (locked) mutex.unlock()
                throw e
            }
            locked
        }
    }

    /** Process-wide default lock shared by [EnrollmentManager] and non-DI receivers. */
    companion object {
        val Process: EnrollmentLock = EnrollmentLock()

        suspend fun <T> withLock(block: suspend () -> T): T = Process.withLock(block)

        suspend fun <T> tryWithLock(timeoutMs: Long, block: suspend () -> T): T? =
            Process.tryWithLock(timeoutMs, block)
    }
}
