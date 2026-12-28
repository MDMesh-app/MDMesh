package com.mdmesh.agent.provisioning

import android.Manifest
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.mdmesh.agent.admin.AdminReceiver
import com.mdmesh.agent.service.CheckInService
import com.mdmesh.core.BuildConfig
import com.mdmesh.core.config.ServerConfigStore
import com.mdmesh.core.provisioning.EnrollmentBundle
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.store.DeviceIdStore
import com.mdmesh.core.store.EnrollTokenStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.SharedPrefsConfigStateStore
import com.mdmesh.core.sync.EnrollmentLock
import com.mdmesh.core.telemetry.EventLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBroadcastPendingResult
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AdbEnrollReceiverTest {

    @get:Rule val tmp = TemporaryFolder()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dpm: DevicePolicyManager = app.getSystemService(DevicePolicyManager::class.java)
    private val admin: ComponentName = AdminReceiver.componentName(app)
    private val testScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lock = EnrollmentLock()

    private lateinit var serverStore: ServerConfigStore
    private lateinit var identityStore: DeviceIdStore
    private lateinit var tokenStore: EnrollTokenStore

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        // Robolectric pre-registers manifest receivers; unregister the default no-arg instance so
        // sendBroadcast() delivers only to the receiver under test with injected stores.
        shadowOf(app).registeredReceivers
            .map { it.broadcastReceiver }
            .filterIsInstance<AdbEnrollReceiver>()
            .forEach(app::unregisterReceiver)
        serverStore = ServerConfigStore(app)
        val stores = AgentDataStores(
            file = { name -> File(tmp.root, "datastore/$name.preferences_pb") },
            configStore = InMemoryConfigStateStore(),
            events = EventLog(app),
            scope = testScope,
        )
        identityStore = DeviceIdStore(stores.identity)
        tokenStore = EnrollTokenStore(stores.enroll)
    }

    @After
    fun tearDown() {
        testScope.cancel()
    }

    @Test
    fun `manifest exports receiver gated by DUMP permission for ADB_ENROLL action`() {
        val component = ComponentName(app, AdbEnrollReceiver::class.java)
        val info = app.packageManager.getReceiverInfo(component, 0)
        assertTrue(info.exported)
        assertEquals(Manifest.permission.DUMP, info.permission)

        val matches = app.packageManager.queryBroadcastReceivers(
            Intent(AdbEnrollReceiver.ACTION_ADB_ENROLL).setPackage(app.packageName),
            0,
        )
        assertTrue(
            "expected AdbEnrollReceiver to resolve ${AdbEnrollReceiver.ACTION_ADB_ENROLL}",
            matches.any { it.activityInfo.name == AdbEnrollReceiver::class.java.name },
        )
    }

    @Test
    fun `refuses when app is not Device Owner without writing prefs or token`() = runBlocking {
        val result = sendEnroll(
            serverUrl = "https://mdm.acme.test",
            enrollToken = "tok-not-do",
        )

        assertEquals(AdbEnrollReceiver.RESULT_NOT_DEVICE_OWNER, result.resultCode)
        assertEquals(AdbEnrollReceiver.DATA_NOT_DEVICE_OWNER, result.resultData)
        assertEquals(BuildConfig.MDM_BASE_URL.trimEnd('/'), serverStore.baseUrl())
        assertNull(tokenStore.token())
        assertTrue(workInfos(CHECKIN_PERIODIC).isEmpty())
        assertTrue(workInfos(CHECKIN_NOW).isEmpty())
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun `refuses missing or blank serverUrl and enrollToken`() = runBlocking {
        shadowOf(dpm).setDeviceOwner(admin)

        val missingUrl = sendEnroll(serverUrl = null, enrollToken = "tok-1")
        assertEquals(AdbEnrollReceiver.RESULT_INVALID_ARGS, missingUrl.resultCode)
        assertEquals(AdbEnrollReceiver.DATA_MISSING_SERVER_URL, missingUrl.resultData)

        val blankUrl = sendEnroll(serverUrl = "   ", enrollToken = "tok-1")
        assertEquals(AdbEnrollReceiver.RESULT_INVALID_ARGS, blankUrl.resultCode)
        assertEquals(AdbEnrollReceiver.DATA_MISSING_SERVER_URL, blankUrl.resultData)

        val missingToken = sendEnroll(serverUrl = "https://mdm.acme.test", enrollToken = null)
        assertEquals(AdbEnrollReceiver.RESULT_INVALID_ARGS, missingToken.resultCode)
        assertEquals(AdbEnrollReceiver.DATA_MISSING_ENROLL_TOKEN, missingToken.resultData)

        val blankToken = sendEnroll(serverUrl = "https://mdm.acme.test", enrollToken = "  ")
        assertEquals(AdbEnrollReceiver.RESULT_INVALID_ARGS, blankToken.resultCode)
        assertEquals(AdbEnrollReceiver.DATA_MISSING_ENROLL_TOKEN, blankToken.resultData)

        assertEquals(BuildConfig.MDM_BASE_URL.trimEnd('/'), serverStore.baseUrl())
        assertNull(tokenStore.token())
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun `refuses invalid serverUrl without polluting ServerConfigStore`() = runBlocking {
        shadowOf(dpm).setDeviceOwner(admin)

        for (badUrl in listOf("ftp://mdm.acme.test", "not a url", "https://")) {
            val result = sendEnroll(serverUrl = badUrl, enrollToken = "tok-bad-url")
            assertEquals("expected invalid args for $badUrl", AdbEnrollReceiver.RESULT_INVALID_ARGS, result.resultCode)
            assertEquals(AdbEnrollReceiver.DATA_INVALID_SERVER_URL, result.resultData)
        }

        assertEquals(BuildConfig.MDM_BASE_URL.trimEnd('/'), serverStore.baseUrl())
        assertNull(tokenStore.token())
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun `refuses when already enrolled and preserves existing credentials and serverUrl`() = runBlocking {
        shadowOf(dpm).setDeviceOwner(admin)
        serverStore.save("https://original.acme.test")
        identityStore.saveCredentials(id = "dev-existing-1", secret = "secret-existing")
        tokenStore.save("old-consumed-token")

        val result = sendEnroll(
            serverUrl = "https://attacker.example",
            enrollToken = "new-token",
        )

        assertEquals(AdbEnrollReceiver.RESULT_ALREADY_ENROLLED, result.resultCode)
        assertEquals(AdbEnrollReceiver.DATA_ALREADY_ENROLLED, result.resultData)
        assertEquals("https://original.acme.test", serverStore.baseUrl())
        assertEquals("dev-existing-1", identityStore.current())
        assertEquals("secret-existing", identityStore.secret())
        assertEquals("old-consumed-token", tokenStore.token())
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun `returns RESULT_BUSY quickly when EnrollmentLock is held`() = runBlocking {
        shadowOf(dpm).setDeviceOwner(admin)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = testScope.launch {
            lock.withLock {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()

        val result = try {
            sendEnroll(
                serverUrl = "https://mdm.acme.test",
                enrollToken = "tok-busy",
                lockTimeoutMs = SHORT_LOCK_TIMEOUT_MS,
            )
        } finally {
            release.complete(Unit)
            holder.join()
        }

        assertEquals(AdbEnrollReceiver.RESULT_BUSY, result.resultCode)
        assertEquals(AdbEnrollReceiver.DATA_BUSY, result.resultData)
        assertEquals(BuildConfig.MDM_BASE_URL.trimEnd('/'), serverStore.baseUrl())
        assertNull(tokenStore.token())
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun `enrolls valid unenrolled Device Owner, applies baseline, schedules check-in, and finishes`() = runBlocking {
        shadowOf(dpm).setDeviceOwner(admin)

        val result = sendEnroll(
            serverUrl = "  https://mdm.acme.test/console/  ",
            enrollToken = "  tok-fresh-123  ",
        )

        assertNotEquals("enrolling result code must never be 0", 0, result.resultCode)
        assertEquals(AdbEnrollReceiver.RESULT_ENROLLING, result.resultCode)
        assertEquals(AdbEnrollReceiver.DATA_ENROLLING, result.resultData)
        assertEquals("https://mdm.acme.test", serverStore.baseUrl())
        assertEquals("tok-fresh-123", tokenStore.token())
        assertEquals(true, SharedPrefsConfigStateStore(app).grantAllManaged)
        assertEquals(
            DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
            dpm.getPermissionGrantState(admin, app.packageName, Manifest.permission.ACCESS_FINE_LOCATION),
        )
        assertTrue("periodic check-in scheduled", workInfos(CHECKIN_PERIODIC).isNotEmpty())
        assertTrue("immediate check-in scheduled", workInfos(CHECKIN_NOW).isNotEmpty())
        val startedService = shadowOf(app).nextStartedService
        assertNotNull("CheckInService started", startedService)
        assertEquals(CheckInService::class.java.name, startedService.component?.className)
    }

    @Test
    fun `replaces prior unconsumed pending token cleanly when unenrolled`() = runBlocking {
        shadowOf(dpm).setDeviceOwner(admin)
        serverStore.save("https://stale.acme.test")
        tokenStore.save("stuck-bad-token")
        val oldAttempt = tokenStore.enrollAttempt("stuck-bad-token")
        assertNotNull(oldAttempt)

        val result = sendEnroll(
            serverUrl = "https://new.acme.test",
            enrollToken = "replacement-token",
        )

        assertEquals(AdbEnrollReceiver.RESULT_ENROLLING, result.resultCode)
        assertEquals(AdbEnrollReceiver.DATA_ENROLLING, result.resultData)
        assertEquals("https://new.acme.test", serverStore.baseUrl())
        assertEquals("replacement-token", tokenStore.token())
        val newAttempt = tokenStore.enrollAttempt("replacement-token")
        assertNotNull(newAttempt)
        assertNotEquals("new token must generate a fresh attempt id", oldAttempt, newAttempt)
    }

    private fun sendEnroll(
        serverUrl: String?,
        enrollToken: String?,
        lockTimeoutMs: Long = DEFAULT_TEST_TIMEOUT_MS,
    ): BroadcastReceiver.PendingResult {
        val receiver = AdbEnrollReceiver(
            lock = lock,
            lockTimeoutMs = lockTimeoutMs,
            scopeProvider = { testScope },
            serverConfigProvider = { serverStore },
            identityProvider = { identityStore },
            tokenStoreProvider = { tokenStore },
        )
        val filter = IntentFilter(AdbEnrollReceiver.ACTION_ADB_ENROLL)
        app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        return try {
            val intent = Intent(AdbEnrollReceiver.ACTION_ADB_ENROLL).setPackage(app.packageName).apply {
                if (serverUrl != null) putExtra(EnrollmentBundle.EXTRA_SERVER_URL, serverUrl)
                if (enrollToken != null) putExtra(EnrollmentBundle.EXTRA_ENROLL_TOKEN, enrollToken)
            }
            app.sendBroadcast(intent)
            shadowOf(Looper.getMainLooper()).idle()
            val pending = shadowOf(receiver).originalPendingResult
            assertNotNull("goAsync() must have captured PendingResult", pending)
            Shadow.extract<ShadowBroadcastPendingResult>(pending).future.get(WAIT_SEC, TimeUnit.SECONDS)
            pending
        } finally {
            app.unregisterReceiver(receiver)
        }
    }

    private fun workInfos(uniqueName: String) =
        WorkManager.getInstance(app).getWorkInfosForUniqueWork(uniqueName).get(WAIT_SEC, TimeUnit.SECONDS)

    private companion object {
        const val WAIT_SEC = 5L
        const val SHORT_LOCK_TIMEOUT_MS = 50L
        const val DEFAULT_TEST_TIMEOUT_MS = 1_000L
        const val CHECKIN_PERIODIC = "mdm-checkin"
        const val CHECKIN_NOW = "mdm-checkin-now"
    }
}
