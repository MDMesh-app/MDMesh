package com.mdmesh.agent.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import com.mdmesh.agent.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-notnight-420dpi")
class KioskRendererTest {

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

    private fun renderHold(exit: KioskExit): Pair<ViewGroup, RecordingActions> {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java)
        controller.get().setTheme(R.style.Theme_MdmAgent)
        val activity = controller.setup().get()
        val actions = RecordingActions()
        KioskRenderer(activity, actions).render(KioskScreen.Hold(KioskPalette.DEFAULT, exit))
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        return root to actions
    }

    @Test fun `hold screen renders info icon, pause wording, Open again button, and accessibility pane`() {
        val (root, actions) = renderHold(KioskExit.VISIBLE)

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
        val (root, _) = renderHold(KioskExit.NONE)
        assertNull(find(root, Button::class.java) { it.text.toString() == "Exit kiosk" })
        assertNotNull(find(root, Button::class.java) { it.text.toString() == "Open again" })
    }

    private companion object {
        const val HOLD_HEADING = "Automatic reopening paused"
        const val HOLD_BODY =
            "The kiosk returned to this screen several times. Pressing Back can do this. Tap Open again to continue."
    }
}
