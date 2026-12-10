/*
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Ported from hmdm-android InstallUtils.java and XapkUtils.java and changed for MDMesh:
 * rewritten in Kotlin with coroutines and OkHttp, split parts sent by the server rather
 * than unpacked from an XAPK, and SHA-256 checks added.
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 * Modifications Copyright (C) 2026 the MDMesh contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.mdmesh.core.install

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import com.mdmesh.core.di.DownloadHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton

/** One APK file of an install — a whole app, or a single split of a bundle. */
data class ApkPart(
    /** Remote APK URL; mutually exclusive-ish with [localPath] (URL preferred). */
    val url: String? = null,
    /** Absolute path to an already-present APK on the device. */
    val localPath: String? = null,
    /** Hex SHA-256 of this part; verified after fetch, and required when [InstallIntegrityPolicy.required]. */
    val sha256: String? = null,
)

/** What the caller wants installed. */
data class InstallRequest(
    /** Remote APK URL; mutually exclusive-ish with [localPath] (URL preferred). */
    val url: String? = null,
    /** Absolute path to an already-present APK on the device. */
    val localPath: String? = null,
    /** Target package name; required for [PackageInstaller.SessionParams.setAppPackageName]. */
    val packageName: String,
    /** Requested version code; `null`/`0` means "any" (see [VersionPolicy]). */
    val versionCode: Long? = null,
    /** Hex SHA-256 of the APK; verified after download, and required when [InstallIntegrityPolicy.required]. */
    val sha256: String? = null,
    /** When true and the install succeeds, launch the app's main activity. */
    val runAfterInstall: Boolean = false,
    /**
     * Split-APK bundle parts (base + config/feature splits). When non-empty this is a multi-APK
     * install and [url]/[localPath]/[sha256] are ignored; every part is written into ONE
     * PackageInstaller session (the only correct way to install splits). Empty = single-APK install.
     */
    val parts: List<ApkPart> = emptyList(),
) {
    /** Normalized part list: the explicit [parts], or the single [url]/[localPath] as one part. */
    val apkParts: List<ApkPart>
        get() = if (parts.isNotEmpty()) parts else listOf(ApkPart(url, localPath, sha256))

    /**
     * Why this request must not be installed, or null when every part names its bytes with a well-formed
     * hex SHA-256. A silent Device-Owner install never commits an APK it can't verify: the digest arrives
     * over the authenticated check-in, so it also covers plain-http APK hosts on a LAN.
     */
    val integrityProblem: String?
        get() = apkParts.withIndex().firstNotNullOfOrNull { (i, part) ->
            val sha = part.sha256?.trim().orEmpty()
            val where = part.url ?: part.localPath ?: "part $i"
            when {
                sha.isEmpty() -> "refused: no sha256 for $where (the server must send the APK's SHA-256)"
                !SHA256_HEX.matches(sha) -> "refused: malformed sha256 for $where (expected 64 hex characters)"
                else -> null
            }
        }

    private companion object {
        val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")
    }
}

/** Result of an install/uninstall attempt. */
sealed interface InstallOutcome {
    /** The package is installed at the requested version (or was just installed/removed). */
    data object Success : InstallOutcome

    /** No action needed (e.g. already at the requested version); [reason] explains. */
    data class Skipped(val reason: String) : InstallOutcome

    /** The attempt failed. [status] is a `PackageInstaller.STATUS_*` when one was reported. */
    data class Failure(val status: Int?, val reason: String) : InstallOutcome
}

/**
 * Silent (Device-Owner / privileged) app install + uninstall via [PackageInstaller].
 *
 * Modernized port of Headwind's `InstallUtils` serialized pump:
 *  - OkHttp download to [Context.getCacheDir] instead of `HttpURLConnection`.
 *  - One `suspend` call that commits a session and awaits its result through
 *    [InstallResultBus] (manifest receiver), instead of `AsyncTask` recursion.
 *  - The commit `PendingIntent` is **explicit** (action [InstallResultBus.ACTION],
 *    `setPackage(ctx.packageName)`), `FLAG_IMMUTABLE`, with `requestCode = sessionId`
 *    so each session's broadcast is uniquely addressable.
 *  - `setInstallReason(INSTALL_REASON_POLICY)` and, on API 31+,
 *    `setRequireUserAction(USER_ACTION_NOT_REQUIRED)`.
 *
 * Version gating is delegated to the pure [VersionPolicy]; downgrades are blocked so the
 * download/install loop can't churn forever (the caller must uninstall first).
 *
 * @see InstallResultBus for the action/extra constants the `:app` receiver consumes.
 */
@Singleton
class InstallManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val resultBus: InstallResultBus,
    @DownloadHttpClient private val httpClient: OkHttpClient,
    private val integrity: InstallIntegrityPolicy,
) {

    /**
     * A narrow test seam around Android's PackageInstaller. Production always uses [commitInstall]; tests can make
     * the platform result immediate and assert the download/prefetch lifecycle without a real install session.
     */
    internal fun interface SessionCommitter {
        suspend fun commit(packageName: String, apks: List<File>, committed: () -> Unit): InstallOutcome
    }

    private var testCommitter: SessionCommitter? = null

    internal constructor(
        context: Context,
        resultBus: InstallResultBus,
        httpClient: OkHttpClient,
        integrity: InstallIntegrityPolicy,
        testCommitter: SessionCommitter,
    ) : this(context, resultBus, httpClient, integrity) {
        this.testCommitter = testCommitter
    }

    private val packageInstaller: PackageInstaller
        get() = context.packageManager.packageInstaller

    /** For an APK named over HTTPS: a redirect doesn't take it to HTTP. One from HTTP to HTTPS is still followed. */
    private val httpsClient by lazy { httpClient.newBuilder().followSslRedirects(false).build() }

    private val downloads = DownloadCache({ context.cacheDir }, owner = Process.myPid())
    private val prefetchLock = Any()
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prefetched: PrefetchJob? = null

    /** Verified private bytes retained only for the immediately following install command. */
    private data class PrefetchedInstall(val files: List<File>, val downloaded: List<File>)
    private data class PrefetchJob(
        val key: String,
        val deferred: Deferred<PrefetchedInstall?>,
        val downloaded: MutableList<File>,
    )

    /**
     * Downloads (or reads) the APK, applies the version policy, then performs a silent
     * install and awaits the platform's result. Returns the mapped [InstallOutcome].
     */
    suspend fun install(req: InstallRequest, prefetchNext: InstallRequest? = null): InstallOutcome {
        val started = SystemClock.elapsedRealtime()
        fun ended(how: String) =
            Log.i(TAG, "install ${req.packageName}: $how after ${SystemClock.elapsedRealtime() - started} ms")
        return try {
            installOnce(req, prefetchNext).also { ended(logName(it)) }
        } catch (e: CancellationException) {
            ended("stopped")
            throw e
        } catch (e: Exception) {
            ended("error: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private suspend fun installOnce(
        req: InstallRequest,
        prefetchNext: InstallRequest?,
    ): InstallOutcome = coroutineScope {
        blockedInstall(req)?.let { outcome ->
            discardPrefetch()
            return@coroutineScope outcome
        }

        // Verify each part before installing a single APK or all parts of a split bundle in one session.
        val staged = takePrefetched(req)
        val parts = req.apkParts
        val fetched = staged?.files?.toMutableList() ?: ArrayList(parts.size)
        // Every file we download, recorded as soon as it is named, so it is released even when this is cancelled
        // between the download and the line that would have kept it. Never a caller-provided APK.
        val downloaded: MutableList<File> = Collections.synchronizedList(
            staged?.downloaded?.toMutableList() ?: mutableListOf(),
        )
        var fetchMs = 0L
        if (staged == null) Log.i(TAG, "install ${req.packageName}: fetching ${parts.size} part(s)")
        try {
            for (part in if (staged == null) parts else emptyList()) {
                val partStarted = SystemClock.elapsedRealtime()
                val file = runCatching { obtainPart(part, downloaded) }
                    .getOrElse {
                        if (it is CancellationException) throw it
                        val what = if (part.localPath != null) "read" else "fetch"
                        return@coroutineScope InstallOutcome.Failure(null, "apk $what failed: ${it.message}")
                    }
                fetchMs += SystemClock.elapsedRealtime() - partStarted
                checksumProblem(part, file)?.let { problem ->
                    return@coroutineScope InstallOutcome.Failure(null, problem)
                }
                fetched += file
            }
            // A staged localPath remains caller-owned and can change after prefetch. Re-verify every part immediately
            // before it enters PackageInstaller; downloaded files are cheap to verify again and follow the same rule.
            staged?.let { checksumProblem(parts, it.files) }?.let { problem ->
                return@coroutineScope InstallOutcome.Failure(null, problem)
            }

            return@coroutineScope commitAndPrefetch(req, fetched, downloaded, fetchMs, staged != null, prefetchNext)
        } finally {
            releaseDownloads(downloaded)
        }
    }

    /** Commands that fail integrity or version checks never download or enter a session. */
    private fun blockedInstall(req: InstallRequest): InstallOutcome? {
        integrity.problem(req)?.let { return InstallOutcome.Failure(status = null, reason = it) }
        val decision = VersionPolicy.shouldInstall(installedVersionCode(req.packageName), req.versionCode)
        return when (decision) {
            VersionPolicy.Decision.Install -> null
            is VersionPolicy.Decision.Skip -> InstallOutcome.Skipped(decision.reason)
            VersionPolicy.Decision.DowngradeBlocked -> InstallOutcome.Failure(
                status = null,
                reason = "downgrade blocked for ${req.packageName}: uninstall the current version first",
            )
        }
    }

    /** Commits serially; only the following verified download may overlap the platform install. */
    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    private suspend fun commitAndPrefetch(
        req: InstallRequest,
        fetched: List<File>,
        downloaded: MutableList<File>,
        fetchMs: Long,
        usedPrefetched: Boolean,
        prefetchNext: InstallRequest?,
    ): InstallOutcome {
        val bytes = synchronized(downloaded) { downloaded.sumOf { it.length() } }
        val fetchSummary = if (usedPrefetched) {
            "using prefetched $bytes bytes"
        } else {
            "downloaded $bytes bytes in $fetchMs ms"
        }
        Log.i(TAG, "install ${req.packageName}: $fetchSummary, committing")
        val outcome = try {
            commit(req.packageName, fetched) {
                if (prefetchNext != null) startPrefetch(prefetchNext)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return InstallOutcome.Failure(null, "install session error: ${error.message}")
        }
        // The speculative job belongs to the following install; never make this command's outcome, launch, rules, or
        // kiosk reconciliation wait for a network download.
        if (outcome is InstallOutcome.Success && req.runAfterInstall) launchApp(req.packageName)
        return outcome
    }

    /**
     * Deletes APK downloads a dead process left behind (a download also does this when it starts), and this process's
     * own that no install holds and that are past [DownloadSweep.MIN_AGE_MS]. At service start, so a leftover doesn't
     * wait for the next install; [ifDue] for the heartbeat, which lists the cache at most every
     * [DownloadSweep.PERIOD_MS], so a leftover of this process goes soon after that age while the agent keeps running.
     * Never throws.
     */
    suspend fun sweepLeftoverDownloads(ifDue: Boolean = false) = withContext(Dispatchers.IO) {
        runCatching { if (ifDue) downloads.sweepIfDue() else downloads.sweep() }
            .onSuccess { if (it.isNotEmpty()) Log.i(TAG, "removed ${it.size} leftover APK download(s)") }
            .onFailure { Log.w(TAG, "leftover APK sweep failed", it) }
        Unit
    }

    /** Silently uninstalls [packageName], awaiting the platform's result. */
    @SuppressLint("MissingPermission") // Device Owner holds DELETE_PACKAGES (declared in the app)
    suspend fun uninstall(packageName: String): InstallOutcome {
        if (installedVersionCode(packageName) == null) {
            return InstallOutcome.Skipped("not installed: $packageName")
        }
        // Reuse a stable session id derived from the package so the PendingIntent is unique.
        val sessionId = -(packageName.hashCode() and 0x7fff_ffff) - 1
        return try {
            resultBus.expect(sessionId)
            packageInstaller.uninstall(packageName, resultSender(sessionId).intentSender)
            resultBus.await(sessionId, RESULT_TIMEOUT_MS)?.let(::mapResult)
                ?: InstallOutcome.Failure(null, "uninstall result timed out")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            InstallOutcome.Failure(null, "uninstall error: ${e.message}")
        }
    }

    // --- internals -----------------------------------------------------------------

    /**
     * Writes ALL [apks] into a single install session and commits once. One apk installs a whole
     * app; several install a split set (base + config/feature splits) atomically — the platform
     * validates on commit that they share package, version, and signing cert.
     */
    private suspend fun commitInstall(
        packageName: String,
        apks: List<File>,
        committed: () -> Unit = {},
    ): InstallOutcome =
        withContext(Dispatchers.IO) {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(packageName)
                setSize(apks.sumOf { it.length() })
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    setInstallReason(PackageManager.INSTALL_REASON_POLICY) // API 26+ (advisory metadata)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }

            val sessionId = packageInstaller.createSession(params)
            packageInstaller.openSession(sessionId).use { session ->
                // Each split needs a distinct name within the session; the platform reads the real
                // split identity from each APK's manifest, so index-based names are fine.
                apks.forEachIndexed { i, apk ->
                    FileInputStream(apk).use { input ->
                        session.openWrite("part_$i.apk", 0, apk.length()).use { output ->
                            input.copyTo(output, bufferSize = 64 * 1024)
                            session.fsync(output)
                        }
                    }
                }
                resultBus.expect(sessionId)
                session.commit(resultSender(sessionId).intentSender)
                committed()
            }

            resultBus.await(sessionId, RESULT_TIMEOUT_MS)?.let(::mapResult) ?: run {
                // Never heard back. Abandoning frees the session if the platform still holds it open; it cannot stop
                // a commit already under way, so the app may yet install after this failure is reported (the device's
                // app list and, for the agent itself, its reported version then show it).
                runCatching { packageInstaller.abandonSession(sessionId) }
                InstallOutcome.Failure(null, "install result timed out")
            }
        }

    private suspend fun commit(packageName: String, apks: List<File>, committed: () -> Unit): InstallOutcome =
        testCommitter?.commit(packageName, apks, committed) ?: commitInstall(packageName, apks, committed)

    /**
     * Builds the explicit, immutable [PendingIntent] for a session's result broadcast.
     * The intent action is [InstallResultBus.ACTION], scoped to our own package, and
     * carries the session id so the (single) manifest receiver can correlate it.
     */
    private fun resultSender(sessionId: Int): PendingIntent {
        val intent = Intent(InstallResultBus.ACTION)
            .setPackage(context.packageName)
            .putExtra(InstallResultBus.EXTRA_SESSION_ID, sessionId)
        // MUST be MUTABLE: PackageInstaller.commit() fills the result extras (EXTRA_STATUS...)
        // into this PendingIntent. FLAG_IMMUTABLE makes commit() throw
        // "the status receiver should come from a mutable PendingIntent". The intent is
        // explicit (setPackage), so a mutable PendingIntent is not the unsafe-implicit case.
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or PendingIntent.FLAG_MUTABLE
        }
        return PendingIntent.getBroadcast(context, sessionId, intent, flags)
    }

    private fun mapResult(event: InstallResultBus.InstallResultEvent): InstallOutcome =
        when (event.status) {
            PackageInstaller.STATUS_SUCCESS -> InstallOutcome.Success
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                // A true Device Owner should never get this; surface it clearly rather
                // than launch the confirm dialog (which the explicit/immutable PendingIntent
                // and Intent-Redirection mitigation deliberately avoid).
                InstallOutcome.Failure(
                    event.status,
                    "unexpected STATUS_PENDING_USER_ACTION — silent install requires Device Owner / privilege",
                )
            else -> InstallOutcome.Failure(event.status, event.message ?: statusName(event.status))
        }

    private suspend fun obtainPart(part: ApkPart, downloaded: MutableList<File>): File {
        part.localPath?.let { path ->
            val file = File(path)
            if (!file.isFile || !file.canRead()) throw FileNotFoundException("$path is missing or unreadable")
            return file
        }
        val url = requireNotNull(part.url) { "install part needs either url or localPath" }
        return withContext(Dispatchers.IO) { download(url, downloaded) }
    }

    /** Protected from the sweep before its first byte; [install] releases it (also when this fails). */
    private suspend fun download(url: String, downloaded: MutableList<File>): File {
        val dest = downloads.newFile()
        downloaded += dest
        val request = Request.Builder().url(url).build()
        val client = if (request.isHttps) httpsClient else httpClient
        val call = client.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            // This body runs on the IO dispatcher. Keep ownership of dest until the socket read has stopped.
            continuation.invokeOnCancellation { call.cancel() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            continuation.resumeWith(runCatching {
                call.execute().use { writeDownload(it, request, dest) }
                dest
            })
        }
    }

    private fun writeDownload(response: Response, request: Request, dest: File) {
        val refused = response.header("Location")?.takeIf { request.isHttps && response.isRedirect }
        if (refused != null) {
            val target = response.request.url.resolve(refused)
            if (target?.scheme == "http") error("refused redirect from HTTPS to ${target.redact()}")
            error("unfollowable redirect (HTTP ${response.code})")
        }
        if (!response.isSuccessful) error("HTTP ${response.code} for ${request.url.redact()}")
        val body = response.body ?: error("empty response body for ${request.url.redact()}")
        body.byteStream().use { input -> dest.outputStream().use { input.copyTo(it) } }
    }

    // Download/verification failures are intentionally non-fatal to this install.
    // Cancellation must propagate, while speculative failures stay non-fatal.
    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    private suspend fun prefetch(req: InstallRequest, downloaded: MutableList<File>): PrefetchedInstall? {
        // A following command is speculative. Do not spend bandwidth on one the real install path would skip or block.
        if (blockedInstall(req) != null) return null
        return try {
            val files = req.apkParts.map { part ->
                obtainPart(part, downloaded).also { file ->
                    checksumProblem(part, file)?.let { error(it) }
                }
            }
            PrefetchedInstall(files, downloaded)
        } catch (error: CancellationException) {
            releaseDownloads(downloaded)
            throw error
        } catch (error: Exception) {
            runCatching { android.util.Log.w(TAG, "APK prefetch failed for ${req.packageName}", error) }
            releaseDownloads(downloaded)
            null
        }
    }

    private suspend fun checksumProblem(parts: List<ApkPart>, files: List<File>): String? {
        return parts.indices.firstNotNullOfOrNull { index -> checksumProblem(parts[index], files[index]) }
    }

    private suspend fun checksumProblem(part: ApkPart, file: File): String? {
        val expected = part.sha256?.trim() ?: return null
        val actual = sha256Of(file)
        return if (actual.equals(expected, ignoreCase = true)) null
        else "checksum mismatch: expected $expected got $actual"
    }

    /** Stable enough to prevent a staged download being used for a different command after a retry/reorder. */
    private fun requestKey(req: InstallRequest): String = buildString {
        append(req.packageName).append('|').append(req.versionCode).append('|')
        req.apkParts.forEach { part ->
            append(part.url).append('|').append(part.localPath).append('|').append(part.sha256).append('\n')
        }
    }
    private suspend fun takePrefetched(req: InstallRequest): PrefetchedInstall? {
        val value = synchronized(prefetchLock) {
            val current = prefetched ?: return@synchronized null
            prefetched = null
            if (current.key == requestKey(req)) current else {
                discard(current)
                null
            }
        } ?: return null
        return try {
            value.deferred.await()
        } catch (error: CancellationException) {
            discard(value)
            throw error
        } catch (_: Exception) {
            null
        }
    }

    /** Called when the following command is skipped, expires, or the batch is cancelled. */
    fun discardPrefetch() = synchronized(prefetchLock) {
        prefetched?.let(::discard)
        prefetched = null
    }
    private fun startPrefetch(req: InstallRequest) {
        val downloaded = Collections.synchronizedList(mutableListOf<File>())
        val value = PrefetchJob(requestKey(req), prefetchScope.async { prefetch(req, downloaded) }, downloaded)
        synchronized(prefetchLock) {
            prefetched?.let(::discard)
            prefetched = value
        }
    }
    private fun discard(value: PrefetchJob) {
        value.deferred.cancel()
        prefetchScope.launch {
            value.deferred.join()
            releaseDownloads(value.downloaded)
        }
    }

    private fun releaseDownloads(files: MutableList<File>) = synchronized(files) {
        files.forEach(downloads::release)
        files.clear()
    }

    private fun installedVersionCode(packageName: String): Long? = runCatching {
        @Suppress("DEPRECATION")
        val info: PackageInfo = context.packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
    }.getOrNull()

    private fun launchApp(packageName: String) {
        context.packageManager.getLaunchIntentForPackage(packageName)?.let { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        }
    }

    /** Reads the whole APK (can be hundreds of MB), so never on the caller's thread. */
    private suspend fun sha256Of(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { stream: InputStream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun statusName(status: Int): String = when (status) {
        PackageInstaller.STATUS_FAILURE -> "FAILURE_UNKNOWN"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "FAILURE_BLOCKED"
        PackageInstaller.STATUS_FAILURE_ABORTED -> "FAILURE_ABORTED"
        PackageInstaller.STATUS_FAILURE_INVALID -> "FAILURE_INVALID"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "FAILURE_CONFLICT"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "FAILURE_STORAGE"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "FAILURE_INCOMPATIBLE"
        else -> "STATUS_$status"
    }

    /** Named here, not by class: a release build renames the classes. No reason: it can carry the APK's URL. */
    private fun logName(outcome: InstallOutcome): String = when (outcome) {
        InstallOutcome.Success -> "installed"
        is InstallOutcome.Skipped -> "skipped"
        is InstallOutcome.Failure -> "failed"
    }

    private companion object {
        /** How long a committed session may take to report back before the install counts as failed. */
        const val RESULT_TIMEOUT_MS = 10 * 60_000L
        const val TAG = "InstallManager"
    }
}
