package com.mdmesh.agent.admin

import android.app.Application
import android.content.pm.PackageInfo
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.core.config.ServerConfigStore
import com.mdmesh.core.store.AgentDataStores
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NonQrProvisioningTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)

    @Before
    fun setUp() {
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters): Worker =
                object : Worker(appContext, params) { override fun doWork() = Result.success() }
        }
        val config = Configuration.Builder().setWorkerFactory(factory).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, config)
        shadowOf(dpm).setDeviceOwner(AdminReceiver.componentName(app))
    }

    @Test
    fun `applies managed server url token and package hides before enrollment`() = runBlocking {
        val restrictions = Bundle().apply {
            putString(AdminReceiver.EXTRA_SERVER_URL, "https://family.test")
            putString(AdminReceiver.EXTRA_ENROLL_TOKEN, "tok-first")
            putString(AdminReceiver.EXTRA_HIDE_PACKAGES, "com.example.browser, ${app.packageName}")
        }
        dpm.setApplicationRestrictions(AdminReceiver.componentName(app), app.packageName, restrictions)

        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.example.browser" })
        assertFalse(dpm.isApplicationHidden(AdminReceiver.componentName(app), "com.example.browser"))

        AdminReceiver.applyNonQrProvisioning(app)?.join()
        waitUntil { AgentDataStores.stores(app).enrollTokenStore().token() == "tok-first" }

        assertEquals("https://family.test", ServerConfigStore(app).baseUrl())
        assertTrue(dpm.isApplicationHidden(AdminReceiver.componentName(app), "com.example.browser"))
        assertFalse(dpm.isApplicationHidden(AdminReceiver.componentName(app), app.packageName))
    }

    @Test
    fun `replaces managed url and token while unenrolled but preserves enrolled device`() = runBlocking {
        val admin = AdminReceiver.componentName(app)
        dpm.setApplicationRestrictions(
            admin,
            app.packageName,
            Bundle().apply {
                putString(AdminReceiver.EXTRA_SERVER_URL, "https://mdm-a.test")
                putString(AdminReceiver.EXTRA_ENROLL_TOKEN, "tok-a")
            },
        )
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.example.browser" })
        assertFalse(dpm.isApplicationHidden(AdminReceiver.componentName(app), "com.example.browser"))

        AdminReceiver.applyNonQrProvisioning(app)?.join()
        waitUntil { AgentDataStores.stores(app).enrollTokenStore().token() == "tok-a" }

        dpm.setApplicationRestrictions(
            admin,
            app.packageName,
            Bundle().apply {
                putString(AdminReceiver.EXTRA_SERVER_URL, "https://mdm-b.test")
                putString(AdminReceiver.EXTRA_ENROLL_TOKEN, "tok-b")
            },
        )
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.example.browser" })
        assertFalse(dpm.isApplicationHidden(AdminReceiver.componentName(app), "com.example.browser"))

        AdminReceiver.applyNonQrProvisioning(app)?.join()
        waitUntil { AgentDataStores.stores(app).enrollTokenStore().token() == "tok-b" }
        assertEquals("https://mdm-b.test", ServerConfigStore(app).baseUrl())

        AgentDataStores.stores(app).deviceIdStore().saveCredentials("device-enrolled-1", "secret")
        dpm.setApplicationRestrictions(
            admin,
            app.packageName,
            Bundle().apply {
                putString(AdminReceiver.EXTRA_SERVER_URL, "https://mdm-evil.test")
                putString(AdminReceiver.EXTRA_ENROLL_TOKEN, "tok-evil")
            },
        )
        AdminReceiver.applyNonQrProvisioning(app)?.join()

        assertEquals("https://mdm-b.test", ServerConfigStore(app).baseUrl())
        assertEquals("tok-b", AgentDataStores.stores(app).enrollTokenStore().token())
    }

    private suspend fun waitUntil(predicate: suspend () -> Boolean) {
        repeat(50) {
            if (predicate()) return
            Thread.sleep(20)
        }
        assertTrue("Condition was not met in time", predicate())
    }
}
