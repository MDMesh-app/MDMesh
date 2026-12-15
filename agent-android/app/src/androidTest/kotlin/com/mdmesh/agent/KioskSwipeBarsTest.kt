package com.mdmesh.agent

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.telecom.TelecomManager
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mdmesh.core.config.ConfigApplier
import com.mdmesh.kiosk.SharedPrefsFaultStore
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.proto.KioskFeaturesDto
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * #374: an edge swipe in a kiosk whose app hides the system bars. Android lets the swipe show the bars whatever a
 * device owner sets (lock task never disables Back, and the swipe handler reads no device policy), so this pins what
 * they hold with the default kiosk settings: nothing but Back, a shade that can't open, and a Back that can't leave the
 * kiosk. Every check first shows its probe saw something: the app had hidden its bars, and the swipe did show them.
 *
 * The probe is the screen. [SwipeBarsStandInActivity], the pinned app, paints itself magenta, or green once Android
 * tells it the bars show; any other colour is Android's. What the bars hold is read from the accessibility windows.
 * What isn't asserted (a tablet's taskbar, the power menu's entries) is written
 * to kiosk-swipe-bars.txt in the app's external files directory. Nothing here dials a number.
 * Manual only, on the [OfflineKioskRig] with Android 11 or later.
 */
@RunWith(AndroidJUnit4::class)
class KioskSwipeBarsTest : OfflineKioskRig("kiosk-swipe-bars") {
    private enum class Edge { TOP, BOTTOM, LEFT, RIGHT }

    /** What the bars may hold: Back alone ([BUTTONS]), nothing ([GESTURES]), or Back alone from SystemUI ([TABLET]). */
    private enum class Nav { BUTTONS, GESTURES, TABLET }

    private val standIn get() = instrumentation.context.packageName
    private val notes = StringBuilder()
    private var navigationOverlay: String? = null
    private var resized = false

    @Before
    fun setUp() {
        assumeTrue("The stand-in hides its bars with Android 11 APIs", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        ui.serviceInfo = ui.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        notes.appendLine("API ${Build.VERSION.SDK_INT} ${Build.FINGERPRINT}")
    }

    @After
    fun tearDown() {
        if (resized) {
            shell("wm size reset")
            shell("wm density reset")
        }
        navigationOverlay?.let { shell("cmd overlay enable-exclusive --category $it") }
        File(context.getExternalFilesDir(null), "kiosk-swipe-bars.txt").appendText(notes.toString())
    }

    @Test
    fun withNavigationButtonsTheBarsHoldOnlyBack() = runBlocking {
        navigation(THREE_BUTTON)
        enterKiosk()
        for (behavior in BEHAVIORS) for (edge in Edge.entries) swipe(behavior, edge, Nav.BUTTONS)
        backStaysInTheKiosk {
            swipe(Edge.BOTTOM)
            val back = awaitValue("a Back button after a swipe") { actionable().firstOrNull(::isBack) }
            back.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    /** Side swipes are Back here, so only the top and bottom edges show the bars. */
    @Test
    fun withGestureNavigationTheBarsHoldNothing() = runBlocking {
        navigation(GESTURAL)
        enterKiosk()
        for (behavior in BEHAVIORS) for (edge in listOf(Edge.TOP, Edge.BOTTOM)) swipe(behavior, edge, Nav.GESTURES)
        backStaysInTheKiosk { swipe(Edge.LEFT) }
    }

    /** 12L+ tablets may draw a taskbar instead of SystemUI's navigation bar: what it shows is recorded. */
    @Test
    fun onATabletTheBarsHoldOnlyBack() = runBlocking {
        resized = true
        shell("wm size $TABLET_SIZE")
        shell("wm density $TABLET_DENSITY")
        awaitCondition { context.resources.configuration.smallestScreenWidthDp >= TABLET_DP }
        enterKiosk()
        for (behavior in BEHAVIORS) for (edge in listOf(Edge.TOP, Edge.BOTTOM)) swipe(behavior, edge, Nav.TABLET)
    }

    /** The control: with the shade allowed, the same probe sees it open, so "no shade" isn't a blind probe. */
    @Test
    fun theProbeSeesTheShadeWhenNotificationsAreAllowed() = runBlocking {
        enterKiosk(KioskFeaturesDto(home = true, notifications = true))
        show(TRANSIENT)
        swipe(Edge.TOP)
        awaitBarsShown(TRANSIENT, "control")
        swipe(Edge.TOP, SHADE_PULL)
        awaitValue("an open shade over the app") { shot().takeIf { it.share(MIDDLE, MAGENTA, GREEN) < SHOWN } }
    }

    /** Emergency calls start from the power menu, which the kiosk leaves on unless its hardware buttons are locked. */
    @Test
    fun thePowerMenuStillOpensInTheKiosk() = runBlocking {
        enterKiosk()
        show(TRANSIENT)
        shell("input keyevent --longpress KEYCODE_POWER")
        val entries = awaitValue("the power menu") { powerMenu().ifEmpty { null } }
        notes.appendLine("power menu: $entries")
        // Its Emergency entry, where there is one: what lock task did with it (Lock screen is Block here).
        val emergency = ui.windows.flatMap { all(it.root) }
            .firstOrNull { (it.text ?: it.contentDescription)?.toString().equals("Emergency", ignoreCase = true) }
        if (emergency != null) {
            emergency.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            SystemClock.sleep(REVEAL_MS)
            notes.appendLine("power menu Emergency, Lock screen Block: ${front()} in front")
        }
        if (front() != standIn || powerMenu().isNotEmpty()) shell("input keyevent KEYCODE_BACK")
        awaitCondition { powerMenu().isEmpty() && front() == standIn }
    }

    /**
     * Lock task lets the emergency dialer through only with the Lock screen setting allowed, and then the phone's own
     * dialer app too (docs/KIOSK.md). Each is opened and closed again; no number is ever typed.
     */
    @Test
    fun emergencyCallsNeedTheLockScreenAllowed() = runBlocking {
        val emergency = Intent(EMERGENCY_DIAL)
        val dialer = context.getSystemService(TelecomManager::class.java)?.systemDialerPackage
            ?.let { context.packageManager.getLaunchIntentForPackage(it) }
        assumeTrue(
            "Needs an emergency dialer and a phone dialer",
            dialer != null && context.packageManager.resolveActivity(emergency, 0) != null,
        )
        val phone = requireNotNull(dialer)
        enterKiosk()
        expect(!opens(emergency)) { "Lock screen Block: the emergency dialer opened" }
        expect(!opens(phone)) { "Lock screen Block: the phone dialer opened" }
        enterKiosk(KioskFeaturesDto(keyguard = true))
        expect(opens(emergency)) { "Lock screen Allow: the emergency dialer didn't open" }
        expect(opens(phone)) { "Lock screen Allow: the phone dialer didn't open" }
    }

    private suspend fun enterKiosk(features: KioskFeaturesDto = KioskFeaturesDto()) {
        openAgent()
        val kiosk = KioskApplyPayload(
            mode = "single", allowedPackages = listOf(standIn), pinPackage = standIn, features = features,
        )
        val revision = "bars-${features.hashCode()}"
        assertTrue(ConfigApplier.succeeded(configApplier.apply(ConfigApplyPayload(revision = revision, kiosk = kiosk))))
        awaitCondition { locked() && front() == standIn }
    }

    /**
     * From the pinned app with its bars hidden ([behavior]), a swipe from [edge] shows the bars (top and bottom; the
     * sides may show nothing), they hold only what [nav] allows, the shade won't open, and the kiosk stays on the app.
     */
    private suspend fun swipe(behavior: String, edge: Edge, nav: Nav) {
        val what = "$nav $behavior $edge"
        show(behavior)
        swipe(edge)
        if (edge == Edge.TOP || edge == Edge.BOTTOM) {
            val seen = awaitBarsShown(behavior, what)
            val held = actionable()
            notes.appendLine("$what: shown ($seen), system windows: ${systemWindows()}")
            val ours = if (nav == Nav.TABLET) held.filter { it.packageName == SYSTEM_UI } else held
            expect(ours.all(::isBack)) { "$what: the bars hold more than Back: ${ours.map(::describe)}" }
            if (nav == Nav.BUTTONS) expect(held.any(::isBack)) { "$what: no Back button in the bars" }
            if (nav == Nav.GESTURES) expect(held.isEmpty()) { "$what: the bars hold ${held.map(::describe)}" }
        }
        swipe(Edge.TOP, SHADE_PULL)
        val until = SystemClock.elapsedRealtime() + SHADE_MS
        while (SystemClock.elapsedRealtime() < until) {
            expect(shot().share(MIDDLE, MAGENTA, GREEN) >= HIDDEN) { "$what: the shade opened" }
            SystemClock.sleep(POLL_MS)
        }
        expect(locked() && front() == standIn) { "$what: left the pinned app for ${front()}" }
    }

    /** Brings the pinned app to the front with its bars hidden by [behavior], and waits until they are. */
    private suspend fun show(behavior: String) {
        val intent = Intent().setClassName(standIn, SwipeBarsStandInActivity::class.java.name)
            .putExtra(SwipeBarsStandInActivity.EXTRA_BEHAVIOR, behavior)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        awaitCondition({ " for the app to hide its bars ($behavior)" }) {
            front() == standIn && !transientBars() && shot().let { s -> BANDS.all { s.share(it, MAGENTA) >= HIDDEN } }
        }
    }

    /**
     * The swipe showed the bars, and how that was seen. With BEHAVIOR_DEFAULT Android tells the app (it turns green);
     * transient bars it doesn't, so they are seen over the magenta at the top, or in the window manager's state.
     */
    private suspend fun awaitBarsShown(behavior: String, what: String): String =
        awaitValue("$what: bars after the swipe", REVEAL_MS) {
            val s = shot()
            when {
                behavior == DEFAULT -> "the app was told".takeIf { s.share(MIDDLE, GREEN) >= HIDDEN }
                s.share(TOP, MAGENTA) < SHOWN -> "drawn at the top".also { save(s, what) }
                transientBars() -> "window manager state"
                else -> null
            }
        }

    /** Android 15's window manager says it is showing bars over an app that hides them; earlier ones don't say. */
    private fun transientBars() = "mShowingTransientTypes" in shell("dumpsys window displays")

    /**
     * Back, pressed by [press] from what a swipe shows, closes the pinned app (the kiosk counts one return) and the
     * kiosk opens it again; lock task holds throughout, and nothing else comes to the front.
     */
    private suspend fun backStaysInTheKiosk(press: suspend () -> Unit) {
        show(TRANSIENT)
        val returns = SharedPrefsFaultStore(context)
        // A return is counted from 1 again once the last one is a minute old: any change to the record is one.
        fun record() = returns.counter to returns.lastFaultTime
        val before = record()
        press()
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        var pressedAgain = false
        while (SystemClock.elapsedRealtime() < deadline) {
            val front = front()
            expect(locked()) { "Back left lock task" }
            expect(front == null || front == standIn || front == context.packageName) { "Back opened $front" }
            if (record() != before && returns.counter > 0 && front == standIn) return
            // A first side swipe may only show the bars: one more is still a single Back.
            if (!pressedAgain && record() == before && deadline - SystemClock.elapsedRealtime() < TIMEOUT_MS / 2) {
                pressedAgain = true
                press()
            }
            SystemClock.sleep(POLL_MS)
        }
        expect(false) { "Back: return record $before became ${record()}, ${front()} in front" }
    }

    /** Switches the navigation mode by its overlay, remembering the one to put back; skips where it doesn't exist. */
    private suspend fun navigation(mode: Int) {
        val overlay = NAV_OVERLAYS.getValue(mode)
        assumeTrue("No $overlay on this image", overlay in shell("cmd overlay list"))
        navigationOverlay = navigationOverlay ?: NAV_OVERLAYS[navigationMode()]
        shell("cmd overlay enable-exclusive --category $overlay")
        awaitCondition({ " for navigation_mode $mode, is ${navigationMode()}" }) { navigationMode() == mode }
    }

    private fun navigationMode(): Int? = shell("settings get secure navigation_mode").trim().toIntOrNull()

    private fun swipe(edge: Edge, reach: Float = SWIPE_REACH) {
        val size = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val (w, h) = size.width() to size.height()
        val (from, to) = when (edge) {
            Edge.TOP -> (w / 2 to 1) to (w / 2 to (h * reach).toInt())
            Edge.BOTTOM -> (w / 2 to h - 2) to (w / 2 to (h * (1 - reach)).toInt())
            Edge.LEFT -> (1 to h / 2) to ((w * reach).toInt() to h / 2)
            Edge.RIGHT -> (w - 2 to h / 2) to ((w * (1 - reach)).toInt() to h / 2)
        }
        shell("input swipe ${from.first} ${from.second} ${to.first} ${to.second} $SWIPE_MS")
    }

    private fun front(): String? = ui.rootInActiveWindow?.packageName?.toString()

    private fun systemWindows(): List<AccessibilityWindowInfo> =
        ui.windows.filter { it.type == AccessibilityWindowInfo.TYPE_SYSTEM }

    /** What a finger could act on in Android's own windows (status bar, navigation bar, taskbar). */
    private fun actionable(): List<AccessibilityNodeInfo> = systemWindows().flatMap { all(it.root) }
        .filter { it.isVisibleToUser && (it.isClickable || it.isLongClickable) }

    private fun all(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> =
        if (node == null) emptyList() else listOf(node) + (0 until node.childCount).flatMap { all(node.getChild(it)) }

    private fun isBack(node: AccessibilityNodeInfo): Boolean =
        node.viewIdResourceName?.endsWith(":id/back") == true ||
            node.contentDescription?.toString().equals("Back", ignoreCase = true)

    private fun describe(node: AccessibilityNodeInfo) =
        "${node.packageName}/${node.viewIdResourceName}/${node.contentDescription ?: node.text}"

    /** The power menu's entries on screen, by their usual labels. */
    private fun powerMenu(): List<String> = ui.windows.flatMap { all(it.root) }
        .mapNotNull { (it.text ?: it.contentDescription)?.toString() }
        .filter { POWER_MENU.containsMatchIn(it) }

    /** Whether [intent] comes to the front over the kiosk; if it does, Back closes it again. */
    private suspend fun opens(intent: Intent): Boolean {
        val target = requireNotNull(context.packageManager.resolveActivity(intent, 0)).activityInfo.packageName
        context.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val until = SystemClock.elapsedRealtime() + REVEAL_MS
        var opened = false
        while (!opened && SystemClock.elapsedRealtime() < until) {
            opened = front() == target
            SystemClock.sleep(POLL_MS)
        }
        notes.appendLine("${intent.action ?: intent.component}: ${if (opened) "opened" else "refused"} ($target)")
        if (opened) shell("input keyevent KEYCODE_BACK")
        awaitCondition { locked() && front() == standIn }
        return opened
    }

    private fun shot(): Bitmap = requireNotNull(ui.takeScreenshot()).copy(Bitmap.Config.ARGB_8888, false)

    /** The share of sampled pixels in [band] (fractions of the height, top to bottom) that are one of [colors]. */
    private fun Bitmap.share(band: ClosedFloatingPointRange<Float>, vararg colors: Int): Float {
        val rows = (band.start * height).toInt() until (band.endInclusive * height).toInt().coerceAtMost(height)
        val sampled = rows.step(2).flatMap { y -> (0 until width step 4).map { x -> getPixel(x, y) } }
        return sampled.count { p -> colors.any { near(p, it) } }.toFloat() / sampled.size
    }

    private fun near(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) <= TOLERANCE &&
        abs(Color.green(a) - Color.green(b)) <= TOLERANCE && abs(Color.blue(a) - Color.blue(b)) <= TOLERANCE

    private fun save(shot: Bitmap, what: String) {
        File(context.getExternalFilesDir(null), "kiosk-swipe-bars-${what.replace(' ', '-')}.png").outputStream()
            .use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private suspend fun <T : Any> awaitValue(what: String, within: Long = TIMEOUT_MS, read: suspend () -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + within
        while (SystemClock.elapsedRealtime() < deadline) {
            read()?.let { return it }
            SystemClock.sleep(POLL_MS)
        }
        expect(false) { "Timed out waiting for $what" }
        error("unreachable")
    }

    private fun expect(ok: Boolean, what: () -> String) {
        if (ok) return
        captureScreen("kiosk-swipe-bars-failure.png")
        notes.appendLine("FAILED: ${what()}")
        fail(what())
    }

    private companion object {
        const val TRANSIENT = "transient"
        const val DEFAULT = "default"
        val BEHAVIORS = listOf(TRANSIENT, DEFAULT)
        const val THREE_BUTTON = 0
        const val GESTURAL = 2
        val NAV_OVERLAYS = mapOf(
            THREE_BUTTON to "com.android.internal.systemui.navbar.threebutton",
            1 to "com.android.internal.systemui.navbar.twobutton",
            GESTURAL to "com.android.internal.systemui.navbar.gestural",
        )
        const val SYSTEM_UI = "com.android.systemui"
        const val EMERGENCY_DIAL = "com.android.phone.EmergencyDialer.DIAL"
        val POWER_MENU = Regex("(?i)^(power off|restart|emergency|shut ?down|reboot)")
        const val MAGENTA = Color.MAGENTA
        const val GREEN = Color.GREEN
        const val TOLERANCE = 16
        val TOP = 0f..0.012f
        val MIDDLE = 0.4f..0.6f
        val BOTTOM = 0.988f..1f
        val BANDS = listOf(TOP, MIDDLE, BOTTOM)
        const val HIDDEN = 0.98f // at least this much of a band is the app's own colour: nothing of Android's on it
        const val SHOWN = 0.5f // under this, something of Android's covers the band
        const val SWIPE_REACH = 0.4f
        const val SHADE_PULL = 0.7f
        const val SWIPE_MS = 250
        const val REVEAL_MS = 2_000L // transient bars hide again after about 3 s
        const val SHADE_MS = 1_500L
        const val TABLET_SIZE = "1600x2560"
        const val TABLET_DENSITY = 320
        const val TABLET_DP = 600
    }
}
