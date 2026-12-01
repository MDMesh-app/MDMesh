package com.mdmesh.agent.stress

import android.app.ActivityManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.view.ViewGroup
import com.mdmesh.agent.R
import com.mdmesh.agent.ui.BackdropDrawable
import com.mdmesh.agent.ui.BackdropFit
import com.mdmesh.agent.ui.DecodeLimits
import com.mdmesh.agent.ui.Focal
import com.mdmesh.agent.ui.KioskBackdrop
import com.mdmesh.agent.ui.KioskScrim
import com.mdmesh.agent.ui.TextPlate
import com.mdmesh.core.kiosk.KioskBackgroundImageStore.Obtained
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.proto.KioskBackgroundImageDto
import com.mdmesh.proto.KioskThemeDto
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * The kiosk background image on the real launcher (it replaces #170's source-shape tests): painted as the root's
 * background, kept through in-place rebuilds, retried on every return to the front, and never a reason to reopen
 * the pinned app or to lift a crash-loop hold.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KioskBackdropStressTest : KioskHarness() {

    /** A real PNG; its hash names the cache file the store would have written after a verified download. */
    private val png: ByteArray by lazy {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        for (x in 0 until 64) for (y in 0 until 64) {
            bmp.setPixel(x, y, if ((x / 8 + y / 8) % 2 == 0) Color.BLACK else Color.WHITE)
        }
        ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
    private val hash by lazy {
        MessageDigest.getInstance("SHA-256").digest(png).joinToString("") { "%02x".format(it) }
    }
    /** A URL that fails at once (nothing listens), so only the cache can supply the image. */
    private val image by lazy { KioskBackgroundImageDto("https://127.0.0.1:1/kiosk.png", hash) }

    private fun cache() {
        val dir = File(app.filesDir, "kiosk-background").also { it.mkdirs() }
        File(dir, "$hash.image").writeBytes(png)
    }

    private fun withImage(k: KioskApplyPayload) = k.copy(theme = KioskThemeDto(backgroundImage = image))

    private fun backdrop() = (activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)).background
        as? BackdropDrawable

    @Test fun imageIsTheRootBackgroundAndSurvivesARebuild() {
        cache()
        launch(withImage(grid))
        assertTrue("image painted", backdrop() != null)
        val rotated = Configuration(activity.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
        }
        ctl!!.configurationChange(rotated)
        settle()
        assertTrue("still painted after an in-place rebuild", backdrop() != null)
    }

    @Test fun anArrivingImageNeverReopensThePinnedApp() {
        cache()
        launch(withImage(single))
        assertEquals("opened once, not again when its backdrop arrived", 1, pinnedStarts())
    }

    @Test fun anImageDoesNotLiftACrashLoopHold() {
        cache()
        launch(withImage(single))
        bounce(4)
        assertTrue(holdShowing())
        drainStarts()
        coverAndReturn()
        assertTrue("still holding", holdShowing())
        assertEquals(0, pinnedStarts())
    }

    @Test fun aMissingImageIsRetriedWhenHomeComesBack() {
        launch(withImage(grid))
        assertFalse("not there yet: colour", backdrop() != null)
        cache()
        coverAndReturn()
        assertTrue("found on the next return to the front", backdrop() != null)
        assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, lockTaskState())
    }

    @Test fun textOverTheImageHasHuggingPlatesSharedPerRow() {
        cache()
        launch(withImage(grid))
        val plated = texts(activity.findViewById(android.R.id.content))
        assertTrue("some text shown", plated.isNotEmpty())
        assertTrue("every text off a fill of its own has a plate", plated.all { it.background is TextPlate })
        // A black and white checkerboard: plates are solid where the scrim alone leaves a text under 4.5:1, none where
        // it doesn't.
        assertTrue(plated.all { (it.background as TextPlate).step.let { s -> s == 0 || s == KioskScrim.STEPS } })
        val header = plated.first { it.text == s(R.string.kiosk_header) }
        val rect = (header.background as TextPlate).plateRect(android.graphics.RectF())
        assertTrue("the header plate hugs its text", rect.width() < header.width)
        for (t in plated) {
            assertFalse("a plate is never clipped by its parent's padding", (t.parent as ViewGroup).clipToPadding)
        }
        val labels = plated.filter { (it.background as TextPlate).inRow }
        labels.groupBy { IntArray(2).also(it::getLocationInWindow)[1] }.values.forEach { row ->
            val widths = row.map { (it.background as TextPlate).plateRect(android.graphics.RectF()).width() }.toSet()
            assertEquals("one width per row", 1, widths.size)
            assertEquals("one step per row", 1, row.map { (it.background as TextPlate).step }.toSet().size)
        }
    }

    @Test fun aNewImageReplacesTheOldWithoutRecyclingWhatWasDrawn() {
        cache()
        launch(withImage(grid))
        val old = backdrop()!!
        val other = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(30, 120, 200)) }
        val bytes = ByteArrayOutputStream().also { other.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val otherHash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        File(app.filesDir, "kiosk-background/$otherHash.image").writeBytes(bytes)
        saveKiosk(grid.copy(theme = KioskThemeDto(backgroundImage = KioskBackgroundImageDto(image.url, otherHash))))
        settle()
        assertTrue("the new image is drawn", backdrop()!!.bitmap !== old.bitmap)
        assertFalse("the old bitmap is never recycled under a drawable", old.bitmap.isRecycled)
        // Drawing the old drawable (still possibly on a frame in flight) must not throw.
        old.draw(android.graphics.Canvas(Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)))
    }

    /** A new fit or focal point is a configuration change like a new colour; the image itself isn't decoded again. */
    @Test fun aNewFitOrFocalPointRedrawsTheSameBitmap() {
        cache()
        launch(withImage(single))
        val before = backdrop()!!
        val fit = withImage(single).let { k -> k.copy(theme = k.theme.copy(backgroundImage = image.copy(fit = "fit"))) }
        saveKiosk(fit)
        settle()
        assertEquals(BackdropFit.FIT, backdrop()!!.placement.fit)
        assertTrue("no new decode", backdrop()!!.bitmap === before.bitmap)
        val focal = withImage(single).let { k ->
            k.copy(theme = k.theme.copy(backgroundImage = image.copy(focalX = 0.0, focalY = 1.0)))
        }
        saveKiosk(focal)
        settle()
        assertEquals(Focal(0.0, 1.0), backdrop()!!.placement.focal)
        assertTrue("still no new decode", backdrop()!!.bitmap === before.bitmap)
    }

    @Test fun aRecolourKeepsTheImageWithoutANewDecode() {
        cache()
        launch(withImage(grid))
        val before = backdrop()!!
        saveKiosk(withImage(grid).let { k -> k.copy(theme = k.theme.copy(backgroundColor = "#FFFFFF")) })
        settle()
        assertTrue("still the image, no flash of the plain colour", backdrop() != null)
        assertTrue("an opaque image needs no new decode", backdrop()!!.bitmap === before.bitmap)
    }

    @Test fun aNewUrlForTheSameImageChangesNothing() {
        cache()
        launch(withImage(single))
        val before = backdrop()!!.bitmap
        drainStarts()
        val moved = withImage(single).let { k ->
            k.copy(theme = k.theme.copy(backgroundImage = image.copy(url = "https://elsewhere.example/kiosk.png")))
        }
        saveKiosk(moved)
        settle()
        assertEquals("no re-pin, no relaunch", 0, pinnedStarts())
        assertTrue("the same bitmap, no flash of the colour", backdrop()!!.bitmap === before)
    }

    /** TextViews not inside a filled container or a button (those carry their own fill). */
    private fun texts(v: android.view.View): List<android.widget.TextView> = when (v) {
        is android.widget.Button -> emptyList()
        is android.widget.TextView -> listOf(v)
        is ViewGroup -> if (v.background is android.graphics.drawable.GradientDrawable) {
            emptyList()
        } else {
            (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        }
        else -> emptyList()
    }

    /**
     * Decodes run one at a time in the process: an image queued behind another one's decode (the CI flake: an earlier
     * test's decode still running) is still on its way, and settle() waits for it.
     */
    @Test fun anImageQueuedBehindAnotherDecodeIsAwaited() {
        cache()
        launch(grid)
        holdingTheDecodeLane(releaseAfterMs = 1_000) {
            saveKiosk(withImage(grid))
            settle()
            assertTrue("the queued image is painted once settled", backdrop() != null)
        }
    }

    /** A decode still holding the lane (a cleared or superseded one, another launcher's) keeps settle() waiting. */
    @Test fun aDecodeHoldingTheLaneIsBusy() {
        launch(grid)
        assertFalse(activity.backdropBusy)
        holdingTheDecodeLane { assertTrue("busy while the lane is held", activity.backdropBusy) }
    }

    /** A job cancelled while waiting to retry winds down after its successor started: the successor stays busy. */
    @Test fun anImageWantedWhileAnotherWaitsToRetryIsOnItsWay() {
        launch(grid)
        val scope = CoroutineScope(Dispatchers.Main)
        try {
            val other = KioskBackdrop(scope, activity.backgroundImages, DecodeLimits.NORMAL) { _, _ -> }
            other.want(image, 800, Color.BLACK) // not cached, the download fails: it waits to retry
            val deadline = System.currentTimeMillis() + 10_000
            while (other.busy) {
                check(System.currentTimeMillis() < deadline) { "never waited to retry" }
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(25)
            }
            val obtained = runBlocking { activity.backgroundImages.obtain(image) }
            assertTrue("the first load is in its retry wait, not finished", obtained is Obtained.Retry)
            other.want(image.copy(sha256 = "ab".repeat(32)), 800, Color.BLACK)
            assertTrue("the new image is on its way", other.busy)
        } finally {
            scope.cancel()
        }
    }

    /** Holds the process's decode lane for [block]: given back after [releaseAfterMs] (if set), always at the end. */
    private fun holdingTheDecodeLane(releaseAfterMs: Long? = null, block: () -> Unit) {
        val lane = KioskBackdrop.decodes
        runBlocking { withTimeout(10_000) { lane.lock() } } // after any decode left over from an earlier test
        val release = CountDownLatch(1)
        val holder = thread {
            release.await(releaseAfterMs ?: Long.MAX_VALUE, TimeUnit.MILLISECONDS)
            lane.unlock()
        }
        try {
            block()
        } finally {
            release.countDown()
            holder.join()
        }
    }

    @Test fun noImageMeansThePlainColour() {
        launch(grid)
        assertFalse(backdrop() != null)
    }
}
