package com.mdmesh.core.install

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Every way an install ends releases its download: deleted, and no longer shielded from the sweep. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InstallManagerDownloadTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val apk = "not really an apk".toByteArray()
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }

    private fun leftovers() =
        context.cacheDir.listFiles().orEmpty().filter { it.name.startsWith(DownloadSweep.PREFIX) }

    private fun manager(interceptor: Interceptor) = InstallManager(
        context,
        InstallResultBus(),
        OkHttpClient.Builder().addInterceptor(interceptor).build(),
        InstallIntegrityPolicy(),
    )

    private fun manager(interceptor: Interceptor, committer: InstallManager.SessionCommitter) = InstallManager(
        context,
        InstallResultBus(),
        OkHttpClient.Builder().addInterceptor(interceptor).build(),
        InstallIntegrityPolicy(),
        committer,
    )

    private fun respond(chain: Interceptor.Chain, code: Int, body: ByteArray) = Response.Builder()
        .request(chain.request())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("x")
        .body(body.toResponseBody("application/octet-stream".toMediaType()))
        .build()

    /** A 200 whose body is [bytes], then whatever [atEnd] does: -1 to end it, or throw. */
    private fun respond(chain: Interceptor.Chain, bytes: ByteArray, atEnd: () -> Long): Response {
        val left = Buffer().write(bytes)
        val source = object : Source {
            override fun read(sink: Buffer, byteCount: Long) =
                if (left.size > 0) left.read(sink, byteCount) else atEnd()
            override fun timeout() = Timeout.NONE
            override fun close() = Unit
        }
        return respond(chain, 200, ByteArray(0)).newBuilder()
            .body(source.buffer().asResponseBody("application/octet-stream".toMediaType()))
            .build()
    }

    private fun request(sha256: String = sha) =
        InstallRequest(url = "http://lan/app.apk", packageName = "com.example.absent", sha256 = sha256)

    private fun request(url: String, packageName: String, sha256: String = sha) =
        InstallRequest(url = url, packageName = packageName, sha256 = sha256)

    private val succeedsImmediately = InstallManager.SessionCommitter { _, _, committed ->
        committed()
        InstallOutcome.Success
    }

    @Test
    fun `an install cancelled mid-download releases its file`() = runBlocking {
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val manager = manager { chain ->
            entered.countDown()
            proceed.await(10, TimeUnit.SECONDS)
            respond(chain, 200, apk)
        }
        val job = launch(Dispatchers.Default) { manager.install(request()) }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        job.cancel()
        proceed.countDown() // the blocking download finishes and writes its file; then the cancellation lands
        job.join()
        assertEquals(emptyList<java.io.File>(), leftovers())
        assertEquals(listOf("stopped"), endings()) // the cancellation goes on, not "apk fetch failed"
    }

    @Test
    fun `a download that fails part-way releases its file`() = runBlocking {
        val half = "half an apk".toByteArray()
        val outcome = manager { chain -> respond(chain, half) { throw IOException("connection reset") } }
            .install(request())
        assertEquals("apk fetch failed: connection reset", (outcome as InstallOutcome.Failure).reason)
        assertEquals(emptyList<java.io.File>(), leftovers())
    }

    @Test
    fun `a checksum mismatch releases its file`() = runBlocking {
        val outcome = manager { chain -> respond(chain, 200, apk) }.install(request(sha256 = "0".repeat(64)))
        assertTrue((outcome as InstallOutcome.Failure).reason.startsWith("checksum mismatch"))
        assertEquals(emptyList<java.io.File>(), leftovers())
    }

    /** The first group of [pattern] in each log line that has it. */
    private fun logged(pattern: String) = ShadowLog.getLogsForTag("InstallManager")
        .mapNotNull { Regex(pattern).find(it.msg)?.groupValues?.get(1) }

    /** How each install ended, from its log line ("installed", "skipped", "failed", "stopped" or "error: <class>"). */
    private fun endings() = logged(""": (\w+(?:: \w+)?) after \d+ ms$""")

    @Test
    fun `an install logs how it ended once, also when it returns early or throws`() = runBlocking {
        manager { chain -> respond(chain, 200, apk) }.install(request(sha256 = "0".repeat(64)))

        val missing = request().copy(url = null, localPath = context.cacheDir.resolve("missing.apk").path)
        val unread = manager { error("no network here") }.install(missing)
        assertTrue((unread as InstallOutcome.Failure).reason.startsWith("apk read failed"))

        // The download is gone before its check, so hashing it throws.
        val vanishing = manager { chain -> respond(chain, apk) { leftovers().forEach { it.delete() }; -1 } }
        val thrown = runCatching { vanishing.install(request()) }.exceptionOrNull()
        assertTrue("$thrown", thrown is FileNotFoundException)
        assertEquals(listOf("failed", "failed", "error: FileNotFoundException"), endings())
    }

    @Test
    fun `a part that fails its check stops the install before the next download`() = runBlocking {
        val asked = mutableListOf<String>()
        val parts = listOf(ApkPart("http://lan/base.apk", sha256 = "0".repeat(64)), ApkPart("http://lan/split.apk"))
        manager { chain -> asked += chain.request().url.encodedPath; respond(chain, 200, apk) }
            .install(InstallRequest(packageName = "com.example.absent", parts = parts))
        assertEquals(listOf("/base.apk"), asked)
    }

    @Test
    fun `the download line counts only what was downloaded`() = runBlocking {
        val local = context.cacheDir.resolve("split.apk").apply { writeBytes(apk) }
        val parts = listOf(ApkPart(localPath = local.path, sha256 = sha), ApkPart("http://lan/a.apk", sha256 = sha))
        // Both parts pass their checks. The local one is gone by the commit, which then fails at once (no result would
        // ever come back for a real commit here).
        val outcome = manager { chain -> respond(chain, apk) { local.delete(); -1 } }
            .install(InstallRequest(packageName = "com.example.absent", parts = parts))
        assertTrue("$outcome", (outcome as InstallOutcome.Failure).reason.startsWith("install session error"))
        assertEquals(listOf("${apk.size}"), logged("""downloaded (\d+) bytes"""))
    }

    /** Installs from an [https] (else HTTP) address redirecting to the other kind: its outcome, and was that asked? */
    private fun followRedirect(https: Boolean): Pair<InstallOutcome, Boolean> = runBlocking {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).addTrustedCertificate(cert.certificate).build()
        MockWebServer().use { secure ->
            MockWebServer().use { plain ->
                secure.useHttps(tls.sslSocketFactory(), false)
                val (from, to) = if (https) secure to plain else plain to secure
                to.enqueue(MockResponse().setBody("not the APK"))
                from.enqueue(MockResponse().setResponseCode(302).setHeader("Location", to.url("/app.apk?token=secret")))
                val client = OkHttpClient.Builder().sslSocketFactory(tls.sslSocketFactory(), tls.trustManager).build()
                val outcome = InstallManager(context, InstallResultBus(), client, InstallIntegrityPolicy())
                    .install(request().copy(url = from.url("/app.apk").toString()))
                outcome to (to.requestCount > 0)
            }
        }
    }

    @Test
    fun `an APK named over HTTPS is not fetched over HTTP after a redirect, one named over HTTP may move to HTTPS`() {
        val (secure, toPlain) = followRedirect(https = true)
        assertTrue(secure is InstallOutcome.Failure)
        assertFalse(toPlain)
        val (plain, toSecure) = followRedirect(https = false)
        assertTrue(plain is InstallOutcome.Failure)
        assertTrue(toSecure)
    }

    @Test
    fun `a refused redirect says so and where it led, without the target's path and query`() {
        val reason = (followRedirect(https = true).first as InstallOutcome.Failure).reason
        val expected = Regex("apk fetch failed: refused redirect from HTTPS to http://[^/ ]+/\\.\\.\\.")
        assertTrue(reason, expected.matches(reason))
    }

    @Test
    fun `a redirect to another scheme is unfollowable, not a move to HTTP`() = runBlocking {
        val outcome = manager { chain ->
            respond(chain, 302, ByteArray(0)).newBuilder().header("Location", "market://details?id=x").build()
        }.install(request().copy(url = "https://lan/app.apk"))
        assertEquals("apk fetch failed: unfollowable redirect (HTTP 302)", (outcome as InstallOutcome.Failure).reason)
    }

    @Test
    fun `a failed fetch names the address without its query`() = runBlocking {
        val outcome = manager { chain -> respond(chain, 403, ByteArray(0)) }
            .install(request().copy(url = "http://lan/app.apk?X-Amz-Signature=secret"))
        assertEquals("apk fetch failed: HTTP 403 for http://lan/...", (outcome as InstallOutcome.Failure).reason)
    }

    @Test
    fun `an install cancelled while it waits for the platform releases its file`() = runBlocking {
        // No result broadcast comes here, so the install waits on the platform until the timeout cancels it (or
        // fails at the session, which also ends it).
        withTimeoutOrNull(3_000L) { manager { chain -> respond(chain, 200, apk) }.install(request()) }
        assertEquals(emptyList<java.io.File>(), leftovers())
    }

    @Test
    fun `the following verified APK is prefetched after the first session commits and then reused`() = runBlocking {
        val urls = mutableListOf<String>()
        var committed = false
        val committer = InstallManager.SessionCommitter { _, _, afterCommit ->
            committed = true
            afterCommit()
            InstallOutcome.Success
        }
        val manager = manager({ chain ->
            urls += chain.request().url.toString()
            if (chain.request().url.toString().endsWith("second.apk")) assertTrue(committed)
            respond(chain, 200, apk)
        }, committer)
        val first = request("http://lan/first.apk", "com.example.first")
        val second = request("http://lan/second.apk", "com.example.second")

        assertEquals(InstallOutcome.Success, manager.install(first, second))
        assertEquals(InstallOutcome.Success, manager.install(second))

        assertEquals(listOf("http://lan/first.apk", "http://lan/second.apk"), urls)
        assertEquals(emptyList<java.io.File>(), leftovers())
    }

    @Test
    fun `a cancelled prefetch releases its staged download`() = runBlocking {
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val manager = manager({ chain ->
            if (chain.request().url.toString().endsWith("second.apk")) {
                entered.countDown()
                proceed.await(10, TimeUnit.SECONDS)
            }
            respond(chain, 200, apk)
        }, succeedsImmediately)
        val first = request("http://lan/first.apk", "com.example.first")
        val second = request("http://lan/second.apk", "com.example.second")

        assertEquals(InstallOutcome.Success, withTimeout(5_000) { manager.install(first, second) })
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            // Enter the await of the staging job before cancelling, so the batch has already detached it.
            val job = launch(start = CoroutineStart.UNDISPATCHED) { manager.install(second) }
            job.cancel()
            job.join()
        } finally {
            proceed.countDown()
        }
        withTimeout(5_000) { while (leftovers().isNotEmpty()) delay(10) }
    }

    @Test
    fun `discarding a streaming prefetch cancels the HTTP read and removes its cache file`() = runBlocking {
        MockWebServer().use { server ->
            val reading = CountDownLatch(1)
            val failed = CountDownLatch(1)
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun responseBodyStart(call: Call) {
                    if (call.request().url.encodedPath == "/next.apk") reading.countDown()
                }

                override fun callFailed(call: Call, ioe: IOException) {
                    if (call.request().url.encodedPath == "/next.apk" && call.isCanceled()) failed.countDown()
                }
            }).build()
            val manager = InstallManager(
                context, InstallResultBus(), client, InstallIntegrityPolicy(), succeedsImmediately,
            )
            server.enqueue(MockResponse().setBody(Buffer().write(apk)))
            server.enqueue(MockResponse().setBody("a".repeat(8192)).throttleBody(1, 1, TimeUnit.SECONDS))
            val first = request(server.url("/first.apk").toString(), "com.example.first")
            val next = request(server.url("/next.apk").toString(), "com.example.next")

            assertEquals(InstallOutcome.Success, manager.install(first, next))
            try {
                assertTrue("the speculative body is streaming", reading.await(5, TimeUnit.SECONDS))
            } finally {
                manager.discardPrefetch()
            }
            assertTrue("the read exited because the call was cancelled", failed.await(5, TimeUnit.SECONDS))
            withTimeout(5_000) { while (leftovers().isNotEmpty()) delay(10) }
        }
    }

    @Test
    fun `a mismatched following command releases staged bytes and downloads the requested command`() = runBlocking {
        val urls = java.util.Collections.synchronizedList(mutableListOf<String>())
        val stagedStarted = CountDownLatch(1)
        val manager = manager({ chain ->
            urls += chain.request().url.toString()
            if (chain.request().url.encodedPath == "/staged.apk") stagedStarted.countDown()
            respond(chain, 200, apk)
        }, succeedsImmediately)
        val first = request("http://lan/first.apk", "com.example.first")
        val stagedButNeverRun = request("http://lan/staged.apk", "com.example.staged")
        val actualNext = request("http://lan/actual.apk", "com.example.actual")

        assertEquals(InstallOutcome.Success, manager.install(first, stagedButNeverRun))
        assertTrue(stagedStarted.await(10, TimeUnit.SECONDS))
        assertEquals(InstallOutcome.Success, manager.install(actualNext))

        assertEquals(listOf("http://lan/first.apk", "http://lan/staged.apk", "http://lan/actual.apk"), urls)
        withTimeout(5_000) { while (leftovers().isNotEmpty()) delay(10) }
    }

    @Test
    fun `a failed prefetch is discarded and the command later reports its own checksum failure`() = runBlocking {
        val urls = mutableListOf<String>()
        val manager = manager({ chain ->
            urls += chain.request().url.toString()
            respond(chain, 200, apk)
        }, succeedsImmediately)
        val first = request("http://lan/first.apk", "com.example.first")
        val badSecond = request("http://lan/second.apk", "com.example.second", "0".repeat(64))

        assertEquals(InstallOutcome.Success, manager.install(first, badSecond))
        val second = manager.install(badSecond)

        assertTrue(second is InstallOutcome.Failure)
        assertEquals(listOf("http://lan/first.apk", "http://lan/second.apk", "http://lan/second.apk"), urls)
        assertEquals(emptyList<java.io.File>(), leftovers())
    }

    @Test
    fun `a prefetched split bundle is reused as one serial install session`() = runBlocking {
        val urls = mutableListOf<String>()
        val partCounts = mutableListOf<Int>()
        val committer = InstallManager.SessionCommitter { _, apks, committed ->
            partCounts += apks.size
            committed()
            InstallOutcome.Success
        }
        val manager = manager({ chain ->
            urls += chain.request().url.toString()
            respond(chain, 200, apk)
        }, committer)
        val first = request("http://lan/first.apk", "com.example.first")
        val split = InstallRequest(
            packageName = "com.example.split",
            parts = listOf(
                ApkPart(url = "http://lan/base.apk", sha256 = sha),
                ApkPart(url = "http://lan/config.apk", sha256 = sha),
            ),
        )

        assertEquals(InstallOutcome.Success, manager.install(first, split))
        assertEquals(InstallOutcome.Success, manager.install(split))

        assertEquals(listOf(1, 2), partCounts)
        assertEquals(listOf("http://lan/first.apk", "http://lan/base.apk", "http://lan/config.apk"), urls)
        assertEquals(emptyList<java.io.File>(), leftovers())
    }

    @Test
    fun `a caller owned APK changed after staging is refused without deleting it`() = runBlocking {
        val obtainedLocalPart = CountDownLatch(1)
        val localPart = java.io.File.createTempFile("caller-apk", ".apk", context.cacheDir)
        try {
            localPart.writeBytes(apk)
            val manager = manager({ chain ->
                if (chain.request().url.encodedPath == "/split.apk") obtainedLocalPart.countDown()
                respond(chain, 200, apk)
            }, succeedsImmediately)
            val first = request("http://lan/first.apk", "com.example.first")
            val second = InstallRequest(
                packageName = "com.example.second",
                parts = listOf(
                    ApkPart(localPath = localPart.path, sha256 = sha),
                    ApkPart(url = "http://lan/split.apk", sha256 = sha),
                ),
            )
            assertEquals(InstallOutcome.Success, manager.install(first, second))
            assertTrue(obtainedLocalPart.await(10, TimeUnit.SECONDS))
            localPart.writeText("changed")
            val outcome = manager.install(second) as InstallOutcome.Failure
            assertTrue(outcome.reason.startsWith("checksum mismatch"))
            assertTrue(localPart.exists())
            assertTrue(leftovers().isEmpty())
        } finally {
            localPart.delete()
        }
    }
}
