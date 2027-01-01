package com.mdmesh.core.di

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DispatcherModuleTest {

    @Test
    fun `an exception nobody caught in the agent scope is logged, not fatal`() {
        val scope = DispatcherModule.provideAgentScope(Dispatchers.IO)
        runBlocking { scope.launch { error("boom") }.join() }
        assertEquals(listOf("boom"), ShadowLog.getLogsForTag("AgentScope").map { it.throwable.message })
        assertTrue(scope.isActive)
    }
}
