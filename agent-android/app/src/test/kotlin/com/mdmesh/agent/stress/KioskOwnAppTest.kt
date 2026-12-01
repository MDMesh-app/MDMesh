package com.mdmesh.agent.stress

import android.app.ActivityManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import com.mdmesh.agent.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/** A configuration that lists the agent's own app: its status screen closes in a kiosk, so the kiosk never opens it. */
class KioskOwnAppTest : KioskHarness() {

    private val own get() = app.packageName

    private fun ownStarts() =
        drainStarts().count { it.hasCategory(Intent.CATEGORY_LAUNCHER) && it.component?.packageName == own }

    @Test fun aSingleAppKioskOfTheAgentOpensNothingAndSaysSo() {
        launch(single.copy(allowedPackages = listOf(own), pinPackage = own))
        assertEquals(0, ownStarts())
        assertNotNull(findText(decor, s(R.string.kiosk_empty)))

        bounce(4) // returns to HOME neither reopen it nor trip the crash-loop hold
        assertEquals(0, ownStarts())
        assertFalse(holdShowing())
    }

    /** Pinned to the agent, with other apps: the grid says why it opens nothing, like a pinned app that is missing. */
    @Test fun aSingleAppKioskOfTheAgentWithOtherAppsSaysWhy() {
        launch(single.copy(allowedPackages = listOf(own, other), pinPackage = own))
        assertEquals(0, ownStarts())
        assertNotNull(findText(decor, s(R.string.kiosk_app_is_agent)))
        assertNotNull(findText(decor, "scanner"))
    }

    /** Adding the agent changes nothing drawn, so a change that also recolours is only a restyle. */
    @Test fun addingTheAgentWithNewColoursOnlyRestyles() {
        launch(single)
        bounce(4)
        assertTrue(holdShowing())
        tapExitKiosk()
        edit(pinDialog()!!.window!!.decorView)!!.setText("48")
        drainStarts()
        val white = single.theme.copy(backgroundColor = "#FFFFFF")
        saveKiosk(single.copy(allowedPackages = single.allowedPackages + own, theme = white))
        settle()
        assertEquals("prompt and typed PIN kept", "48", edit(pinDialog()!!.window!!.decorView)!!.text.toString())
        assertEquals("not opened again", 0, pinnedStarts())
        val title = findText(decor, s(R.string.kiosk_hold_title))!!
        assertEquals("drawn in the new palette", 0xFF1B2230.toInt(), title.currentTextColor)
    }

    @Test fun theAgentIsNoTileInAGridKiosk() {
        ownIconDraws()
        launch(grid.copy(allowedPackages = listOf(own, other)))
        assertNotNull(findText(decor, "scanner"))
        assertNull(findText(decor, ownLabel()))
    }

    @Test fun theAgentListedTwiceIsStillNoTile() {
        ownIconDraws()
        launch(grid.copy(allowedPackages = listOf(own, other, own)))
        assertNotNull(findText(decor, "scanner"))
        assertNull(findText(decor, ownLabel()))
    }

    /** The exit is bound to the kiosk as saved, which lists the agent: the PIN still ends it. */
    @Test fun thePinExitsAKioskThatListsTheAgent() {
        launch(grid.copy(allowedPackages = listOf(own, other)))
        tapExitKiosk()
        submitPin(pin)
        assertNull(storedKiosk())
        assertEquals(ActivityManager.LOCK_TASK_MODE_NONE, lockTaskState())
        assertTrue(activity.isFinishing)
    }

    private fun ownIconDraws() {
        val icon = BitmapDrawable(app.resources, Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        shadowOf(app.packageManager).setApplicationIcon(own, icon) // so its tile would draw
    }

    private fun ownLabel() = app.applicationInfo.loadLabel(app.packageManager).toString()
}
