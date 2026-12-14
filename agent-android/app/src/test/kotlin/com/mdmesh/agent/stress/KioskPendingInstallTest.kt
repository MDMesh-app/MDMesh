package com.mdmesh.agent.stress

import android.content.Intent
import android.net.Uri
import com.mdmesh.agent.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The single-app kiosk whose app is on its way (CheckInCoordinator's batch is installing it, PendingInstalls): it
 * waits on its splash instead of saying the app isn't installed, and opens the app when it lands.
 */
class KioskPendingInstallTest : KioskHarness() {

    /** Enrollment: the kiosk is applied while the check-in that installs its app is still running. */
    private fun enterWhileInstalling() {
        launch(null)
        uninstall(pinned)
        activity.pendingInstalls.add(listOf(pinned))
        saveKiosk(single)
        settle()
    }

    private fun installEnded() {
        activity.pendingInstalls.remove(listOf(pinned))
        settle()
    }

    private fun landed() {
        install(pinned)
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.fromParts("package", pinned, null)))
        installEnded()
    }

    private fun splashShowing() = findText(decor, s(R.string.kiosk_loading)) != null
    private fun missingNotice() = findText(decor, app.getString(R.string.kiosk_app_missing, pinned))

    @Test fun anAppOnItsWayWaitsOnTheSplashAndOpensWhenItLands() {
        enterWhileInstalling()
        assertTrue("the splash waits", splashShowing())
        assertNull("not called missing while it installs", missingNotice())
        assertEquals(0, pinnedStarts())

        landed()
        assertEquals("the app opens once it is installed", 1, pinnedStarts())
    }

    @Test fun anInstallThatFailsSaysTheAppIsNotInstalled() {
        enterWhileInstalling()
        installEnded()
        assertNotNull("'not installed' notice once the install ended without it", missingNotice())
        assertFalse(splashShowing())
    }

    /** Behind a system dialog (started, not resumed): an app it can't open is said so at once, not on HOME's return. */
    @Test fun anAppInstalledWithoutALauncherEntryWhileHomeIsCoveredGetsTheNotice() {
        enterWhileInstalling()
        ctl!!.pause()
        install(pinned, launchable = false)
        installEnded()
        assertNotNull(missingNotice())
        assertEquals(0, pinnedStarts())
    }

    @Test fun aMissingAppWhoseInstallStartsWaitsOnTheSplash() {
        launch(null)
        uninstall(pinned)
        saveKiosk(single)
        settle()
        assertNotNull(missingNotice())

        activity.pendingInstalls.add(listOf(pinned))
        settle()
        assertNull(missingNotice())
        assertTrue(splashShowing())
    }

    /** The app was never open while it installed: the return that finds it installed opens it, uncounted. */
    @Test fun anAppThatLandsWhileHomeIsCoveredOpensWithoutCountingAReturn() {
        enterWhileInstalling()
        bounce(3) // the screen goes off and on while it installs
        coverAndReturn { install(pinned); activity.pendingInstalls.remove(listOf(pinned)) }
        assertEquals(1, pinnedStarts())
        bounce(3) // three real returns of the open app: one short of a hold
        assertFalse("the return that opened it isn't counted as the app closing", holdShowing())
    }

    @Test fun aKioskThatEndsWhileItsAppInstallsLeavesNoNotice() {
        enterWhileInstalling()
        saveKiosk(null)
        settle()
        installEnded()
        assertNull(missingNotice())
        assertFalse(splashShowing())
    }

    @Test fun aRecreationWhileItsAppInstallsKeepsWaiting() {
        enterWhileInstalling()
        recreate()
        assertTrue(splashShowing())
        assertNull(missingNotice())

        landed()
        assertEquals(1, pinnedStarts())
    }
}
