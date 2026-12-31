package com.mdmesh.core.kiosk

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.mdmesh.proto.KioskBackgroundImageDto
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/**
 * Fetches a kiosk's background image as soon as the kiosk is applied, on the network, with WorkManager's backoff,
 * so it is ready before the launcher next shows (a single-app kiosk's launcher stays behind its app). The image
 * shown meanwhile stays until the new one is verified and decoded.
 */
@HiltWorker
class KioskBackgroundPrefetchWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val store: KioskBackgroundImageStore,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val url = inputData.getString(KEY_URL)
        val sha = inputData.getString(KEY_SHA)
        if (url == null || sha == null) return Result.success()
        val image = KioskBackgroundImageDto(url, sha)
        val got = store.obtain(image)
        if (got is KioskBackgroundImageStore.Obtained.Deferred) {
            enqueue(
                applicationContext,
                image,
                initialDelayMs = got.inMs,
                policy = ExistingWorkPolicy.APPEND_OR_REPLACE,
            )
        }
        return outcome(got)
    }

    companion object {
        private const val NAME = "kiosk-background"
        private const val KEY_URL = "url"
        private const val KEY_SHA = "sha256"
        private const val BACKOFF_SECONDS = 30L

        /** Cached, deferred while closed, or invalid: done (no backoff). Failed download: WorkManager retries. */
        internal fun outcome(got: KioskBackgroundImageStore.Obtained): Result = when (got) {
            is KioskBackgroundImageStore.Obtained.Ready,
            KioskBackgroundImageStore.Obtained.Invalid,
            is KioskBackgroundImageStore.Obtained.Deferred,
            -> Result.success()
            is KioskBackgroundImageStore.Obtained.Retry -> Result.retry()
        }

        /**
         * Follows the kiosk's image: a prefetch of [image] replaces any of an earlier one; no image (a kiosk without
         * one, or none at all) cancels it, so an image nothing will show isn't downloaded or retried for hours.
         */
        fun follow(context: Context, image: KioskBackgroundImageDto?) {
            if (image == null) cancel(context) else enqueue(context, image)
        }

        /** Stops any prefetch (and its retries). */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }

        /** Replaces any prefetch of an earlier image (or schedules a delayed resume when deferred). */
        fun enqueue(
            context: Context,
            image: KioskBackgroundImageDto,
            initialDelayMs: Long = 0L,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE,
        ) {
            val builder = OneTimeWorkRequestBuilder<KioskBackgroundPrefetchWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
                .setInputData(workDataOf(KEY_URL to image.url, KEY_SHA to image.sha256))
            if (initialDelayMs > 0L) {
                builder.setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
            }
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, policy, builder.build())
        }
    }
}
