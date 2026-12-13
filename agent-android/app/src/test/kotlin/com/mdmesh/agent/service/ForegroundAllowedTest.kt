package com.mdmesh.agent.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A refused `startForeground` stops the service; it never ends the process. */
class ForegroundAllowedTest {

    @Test
    fun `a foreground start that goes through is allowed`() {
        val refused = mutableListOf<Exception>()
        assertTrue(foregroundAllowed(start = {}, onRefused = { refused += it }))
        assertTrue(refused.isEmpty())
    }

    @Test
    fun `a background start Android does not allow is refused, not thrown`() {
        // ForegroundServiceStartNotAllowedException is an IllegalStateException.
        val refused = mutableListOf<Exception>()
        val e = IllegalStateException("startForegroundService() not allowed")
        assertFalse(foregroundAllowed(start = { throw e }, onRefused = { refused += it }))
        assertEquals(listOf<Exception>(e), refused)
    }

    @Test
    fun `a missing foreground-service permission is refused, not thrown`() {
        val refused = mutableListOf<Exception>()
        val e = SecurityException("FOREGROUND_SERVICE_SPECIAL_USE")
        assertFalse(foregroundAllowed(start = { throw e }, onRefused = { refused += it }))
        assertEquals(listOf<Exception>(e), refused)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `any other failure is not hidden`() {
        foregroundAllowed(start = { throw IllegalArgumentException("bug") }, onRefused = {})
    }
}
