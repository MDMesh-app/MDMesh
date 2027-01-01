package com.mdmesh.core.provisioning

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PersistableBundle
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.BuildConfig
import com.mdmesh.core.config.ServerConfigStore
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.store.EnrollTokenStore
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.sync.NoopEventSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EnrollmentBundleTest {

    @get:Rule val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @After
    fun tearDown() {
        storeScope.cancel()
    }

    private fun enrollTokenStore(): EnrollTokenStore {
        val stores = AgentDataStores(
            file = { name -> File(tmp.root, "datastore/$name.preferences_pb") },
            configStore = InMemoryConfigStateStore(),
            events = NoopEventSink,
            scope = storeScope,
        )
        return EnrollTokenStore(stores.enroll)
    }

    @Test
    fun `from PersistableBundle parses valid values and ignores unknown extras`() {
        val extras = PersistableBundle().apply {
            putString(EnrollmentBundle.EXTRA_SERVER_URL, "https://mdm.acme.test/")
            putString(EnrollmentBundle.EXTRA_ENROLL_TOKEN, "tok-abc-123")
            putString("com.mdmesh.UNKNOWN", "ignored")
            putInt("other.key", 42)
        }

        assertEquals(
            EnrollmentBundle(serverUrl = "https://mdm.acme.test/", enrollToken = "tok-abc-123"),
            EnrollmentBundle.from(extras),
        )
    }

    @Test
    fun `from Bundle parses valid values and trims whitespace`() {
        val extras = Bundle().apply {
            putString(EnrollmentBundle.EXTRA_SERVER_URL, "  https://mdm.acme.test/app  ")
            putString(EnrollmentBundle.EXTRA_ENROLL_TOKEN, "  tok-xyz  ")
            putString("extra.ignored", "value")
        }

        assertEquals(
            EnrollmentBundle(serverUrl = "https://mdm.acme.test/app", enrollToken = "tok-xyz"),
            EnrollmentBundle.from(extras),
        )
    }

    @Test
    fun `null bundles produce empty EnrollmentBundle`() {
        val nullPersistable: PersistableBundle? = null
        val nullBundle: Bundle? = null

        assertEquals(EnrollmentBundle(null, null), EnrollmentBundle.from(nullPersistable))
        assertEquals(EnrollmentBundle(null, null), EnrollmentBundle.from(nullBundle))
    }

    @Test
    fun `blank and whitespace-only values normalize to null`() {
        val persistable = PersistableBundle().apply {
            putString(EnrollmentBundle.EXTRA_SERVER_URL, "   \t\n ")
            putString(EnrollmentBundle.EXTRA_ENROLL_TOKEN, "")
        }
        val bundle = Bundle().apply {
            putString(EnrollmentBundle.EXTRA_SERVER_URL, "")
            putString(EnrollmentBundle.EXTRA_ENROLL_TOKEN, "   ")
        }

        assertEquals(EnrollmentBundle(null, null), EnrollmentBundle.from(persistable))
        assertEquals(EnrollmentBundle(null, null), EnrollmentBundle.from(bundle))
    }

    @Test
    fun `partial keys populate only the present field`() {
        val urlOnly = Bundle().apply {
            putString(EnrollmentBundle.EXTRA_SERVER_URL, "https://only-url.test")
        }
        val tokenOnly = PersistableBundle().apply {
            putString(EnrollmentBundle.EXTRA_ENROLL_TOKEN, "only-token")
        }

        assertEquals(EnrollmentBundle("https://only-url.test", null), EnrollmentBundle.from(urlOnly))
        assertEquals(EnrollmentBundle(null, "only-token"), EnrollmentBundle.from(tokenOnly))
    }

    @Test
    fun `fromProvisioningIntent reads admin extras bundle`() {
        val extras = PersistableBundle().apply {
            putString(EnrollmentBundle.EXTRA_SERVER_URL, "https://qr.acme.test")
            putString(EnrollmentBundle.EXTRA_ENROLL_TOKEN, "qr-token")
        }
        val intent = Intent().putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, extras)

        assertEquals(
            EnrollmentBundle("https://qr.acme.test", "qr-token"),
            EnrollmentBundle.fromProvisioningIntent(intent),
        )
        assertEquals(EnrollmentBundle(null, null), EnrollmentBundle.fromProvisioningIntent(null))
    }

    @Test
    fun `saveInto persists normalized serverUrl and enrollToken`() = runBlocking {
        val serverStore = ServerConfigStore(context)
        val tokenStore = enrollTokenStore()
        val bundle = EnrollmentBundle(
            serverUrl = "https://mdm.example.org/console/",
            enrollToken = "single-use-token",
        )

        bundle.saveInto(serverStore, tokenStore)

        assertEquals("https://mdm.example.org", serverStore.baseUrl())
        assertEquals("single-use-token", tokenStore.token())
    }

    @Test
    fun `saveInto skips blank fields without overwriting existing values`() = runBlocking {
        val serverStore = ServerConfigStore(context)
        val tokenStore = enrollTokenStore()
        serverStore.save("https://existing.acme.test")
        tokenStore.save("existing-token")

        EnrollmentBundle(serverUrl = "   ", enrollToken = "").saveInto(serverStore, tokenStore)
        EnrollmentBundle(serverUrl = null, enrollToken = null).saveInto(serverStore, tokenStore)

        assertEquals("https://existing.acme.test", serverStore.baseUrl())
        assertEquals("existing-token", tokenStore.token())
    }

    @Test
    fun `saveServerUrl preserves ServerConfigStore validation rules`() {
        val serverStore = ServerConfigStore(context)
        assertFalse(EnrollmentBundle(null, null).saveServerUrl(serverStore))
        assertEquals(BuildConfig.MDM_BASE_URL.trimEnd('/'), serverStore.baseUrl())

        assertTrue(EnrollmentBundle("mdm.acme.test:8443/path", null).saveServerUrl(serverStore))
        assertEquals("https://mdm.acme.test:8443", serverStore.baseUrl())

        // Invalid address never replaces a valid saved address.
        assertFalse(EnrollmentBundle("not a url", null).saveServerUrl(serverStore))
        assertEquals("https://mdm.acme.test:8443", serverStore.baseUrl())
    }

    @Test
    fun `saveEnrollToken trims non-blank tokens and ignores absent tokens`() = runBlocking {
        val tokenStore = enrollTokenStore()

        assertFalse(EnrollmentBundle(null, "  ").saveEnrollToken(tokenStore))
        assertNull(tokenStore.token())

        assertTrue(EnrollmentBundle(null, "  tok-42  ").saveEnrollToken(tokenStore))
        assertEquals("tok-42", tokenStore.token())
    }
}
