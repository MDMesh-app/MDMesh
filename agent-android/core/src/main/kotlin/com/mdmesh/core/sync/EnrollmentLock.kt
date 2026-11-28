package com.mdmesh.core.sync

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The lock an enrollment and its credential save hold ([EnrollmentManager], through [EnrollmentEnvironment]): the
 * enroll token is single-use, so one enroll at a time. Provisioning that changes the server or the token after the
 * agent is Device Owner (enroll.json over adb) takes it too, so an enroll answer is never saved for one server after
 * that moved the agent to another. Not reentrant: a block run under it must not enroll.
 */
@Singleton
class EnrollmentLock @Inject constructor() {
    private val mutex = Mutex()

    suspend fun <T> withLock(block: suspend () -> T): T = mutex.withLock { block() }
}
