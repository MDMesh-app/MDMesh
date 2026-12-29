package com.mdmesh.agent.ui

import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import com.mdmesh.agent.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-notnight-420dpi")
class KioskRendererTest {

    private var controller: ActivityController<ComponentActivity>? = null

    @After fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        controller = null
        RuntimeEnvironment.setFontScale(1f)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private class RecordingActions : KioskRenderer.Actions {
        var openAgainCalls = 0
        var exitCalls = 0
        override fun openApp(packageName: String) = Unit
        override fun openAgain() { openAgainCalls++ }
        override fun requestExit() { exitCalls++ }
    }

    private fun <T : View> find(root: View, type: Class<T>, match: (T) -> Boolean = { true }): T? = when {
        type.isInstance(root) && match(type.cast(root)!!) -> type.cast(root)
        root is ViewGroup -> (0 until root.childCount).firstNotNullOfOrNull { find(root.getChildAt(it), type, match) }
        else -> null
    }

    private fun renderHold(exit: KioskExit): Triple<ComponentActivity, ViewGroup, RecordingActions> {
        val c = Robolectric.buildActivity(ComponentActivity::class.java)
        controller = c
        c.get().setTheme(R.style.Theme_MdmAgent)
        val activity = c.setup().get()
        val actions = RecordingActions()
        KioskRenderer(activity, actions).render(KioskScreen.Hold(KioskPalette.DEFAULT, exit))
        shadowOf(Looper.getMainLooper()).idle()
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        return Triple(activity, root, actions)
    }

    private fun boundsInWindow(view: View): Rect {
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        return Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
    }

    private fun tap(decor: View, x: Float, y: Float) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(downTime, downTime + TAP_DURATION_MS, MotionEvent.ACTION_UP, x, y, 0)
        try {
            decor.dispatchTouchEvent(down)
            decor.dispatchTouchEvent(up)
        } finally {
            down.recycle()
            up.recycle()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun `hold screen renders info icon, pause wording, Open again button, and accessibility pane`() {
        val (_, root, actions) = renderHold(KioskExit.VISIBLE)

        val icon = find(root, ImageView::class.java)
        assertNotNull("hold icon", icon)
        assertEquals(R.drawable.ic_v2_info, shadowOf(icon!!.drawable).createdFromResId)
        assertNotEquals(R.drawable.ic_v2_warning, shadowOf(icon.drawable).createdFromResId)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, icon.importantForAccessibility)

        val heading = find(root, TextView::class.java) { it !is Button && it.text.toString() == HOLD_HEADING }
        assertNotNull("hold heading '$HOLD_HEADING'", heading)
        assertTrue("hold heading marked as accessibility heading", heading!!.createAccessibilityNodeInfo().isHeading)

        val body = find(root, TextView::class.java) { it !is Button && it.text.toString() == HOLD_BODY }
        assertNotNull("hold body '$HOLD_BODY'", body)

        assertEquals(HOLD_HEADING, ViewCompat.getAccessibilityPaneTitle(root))

        val openAgain = find(root, Button::class.java) { it.text.toString() == "Open again" }
        assertNotNull("Open again button", openAgain)
        openAgain!!.performClick()
        assertEquals(1, actions.openAgainCalls)

        val exitButton = find(root, Button::class.java) { it.text.toString() == "Exit kiosk" }
        assertNotNull("Exit kiosk button", exitButton)
        exitButton!!.performClick()
        assertEquals(1, actions.exitCalls)
    }

    @Test fun `hold screen omits Exit kiosk button when exit mode is NONE`() {
        val (_, root, _) = renderHold(KioskExit.NONE)
        assertNull(find(root, Button::class.java) { it.text.toString() == "Exit kiosk" })
        assertNotNull(find(root, Button::class.java) { it.text.toString() == "Open again" })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [35], qualifiers = "w640dp-h360dp-land-notnight-xhdpi")
    fun `hold screen keeps Open again clear of Exit kiosk and tappable in landscape at 2x font scale`() {
        RuntimeEnvironment.setFontScale(LARGE_FONT_SCALE)
        val (activity, root, actions) = renderHold(KioskExit.VISIBLE)

        val openAgain = find(root, Button::class.java) { it.text.toString() == "Open again" }!!
        val exitButton = find(root, Button::class.java) { it.text.toString() == "Exit kiosk" }!!

        val openRect = boundsInWindow(openAgain)
        val exitRect = boundsInWindow(exitButton)
        assertTrue("Open again laid out: $openRect", openRect.width() > 0 && openRect.height() > 0)
        assertTrue("Exit kiosk laid out: $exitRect", exitRect.width() > 0 && exitRect.height() > 0)
        assertFalse("Open again $openRect must not overlap Exit kiosk $exitRect", Rect.intersects(openRect, exitRect))
        assertTrue("Open again $openRect must sit above Exit kiosk $exitRect", openRect.bottom <= exitRect.top)

        val decor = activity.window.decorView
        tap(decor, openRect.exactCenterX(), openRect.exactCenterY())
        assertEquals("center tap on Open again invokes openAgain()", 1, actions.openAgainCalls)
        assertEquals("center tap on Open again must not invoke requestExit()", 0, actions.exitCalls)

        tap(decor, exitRect.exactCenterX(), exitRect.exactCenterY())
        assertEquals("center tap on Exit kiosk invokes requestExit()", 1, actions.exitCalls)
        assertEquals("center tap on Exit kiosk must not invoke openAgain()", 1, actions.openAgainCalls)
    }

    private companion object {
        const val HOLD_HEADING = "Automatic reopening paused"
        const val HOLD_BODY =
            "The kiosk returned to this screen several times. Pressing Back can do this. Tap Open again to continue."
        const val LARGE_FONT_SCALE = 2.0f
        const val TAP_DURATION_MS = 10L
    }
}
