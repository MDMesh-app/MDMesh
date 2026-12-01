package com.mdmesh.agent.stress

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import com.mdmesh.agent.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test fun theAgentIsNoTileInAGridKiosk() {
        val icon = BitmapDrawable(app.resources, Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        shadowOf(app.packageManager).setApplicationIcon(own, icon) // so its tile would draw
        launch(grid.copy(allowedPackages = listOf(own, other)))
        assertNotNull(findText(decor, "scanner"))
        assertNull(findText(decor, app.applicationInfo.loadLabel(app.packageManager).toString()))
    }
}
