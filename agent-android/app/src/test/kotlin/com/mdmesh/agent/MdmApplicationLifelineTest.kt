package com.mdmesh.agent

import android.app.AlarmManager
import android.content.Context
import android.database.sqlite.SQLiteFullException
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.agent.service.KeepAliveReceiver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Startup keeps the process and its wake alarm whatever WorkManager or an OEM's Android throws. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MdmApplicationLifelineTest {

    private val app: MdmApplication = ApplicationProvider.getApplicationContext()
    private val alarms = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun wakeAlarm() = shadowOf(alarms).scheduledAlarms.firstOrNull { scheduled ->
        scheduled.operation?.let { shadowOf(it).savedIntent.component?.className } == KeepAliveReceiver::class.java.name
    }

    @Test
    fun `WorkManager failing to open its database is logged, not thrown`() {
        val handler = app.workManagerConfiguration.initializationExceptionHandler
        assertNotNull("without a handler WorkManager throws, ending the process", handler)
        handler!!.accept(SQLiteFullException("database or disk is full"))
    }

    @Test
    fun `a startup call that throws neither ends startup nor costs the wake alarm`() {
        runBlocking { app.startupReconcileJob?.join() }
        shadowOf(alarms).scheduledAlarms.forEach { it.operation?.let(alarms::cancel) }
        val workerFactory = app.workerFactory
        try {
            // No WorkManager, and building its configuration throws: every worker schedule in onCreate fails.
            WorkManagerImpl.setDelegate(null)
            ReflectionHelpers.setStaticField(WorkManagerImpl::class.java, "sDefaultInstance", null)
            ReflectionHelpers.setField(app, "workerFactory", null)
            assertTrue(runCatching { WorkManager.getInstance(app) }.isFailure)

            val before = SystemClock.elapsedRealtime()
            app.onCreate()

            assertEquals(600_000L, wakeAlarm()!!.triggerAtTime - before)
            runBlocking { app.startupReconcileJob?.join() }
        } finally {
            app.workerFactory = workerFactory
            WorkManagerTestInitHelper.initializeTestWorkManager(app)
        }
    }
}
