package com.mdmesh.core.kiosk

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.UserManager
import com.mdmesh.core.apps.LauncherFixture
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** [HomeRecovery] on the Lenovo, its promoter hidden at enrollment since the stock launcher was left. */
@RunWith(RobolectricTestRunner::class)
class HomeRecoveryTest : LauncherFixture() {
    private val hidden = mutableSetOf<String>()
    private val unhidden = mutableListOf<String>()
    private val reports = mutableListOf<String>()
    private var setupComplete = true
    private var refuse = false

    private fun recovery() = HomeRecovery(
        context,
        setupComplete = { setupComplete },
        isHidden = { it in hidden },
        unhide = { unhidden += it; if (!refuse) hidden -= it },
        report = { reports += it },
    )

    /** Saved before the hide, as [EnrollmentHiddenApps] does: once hidden, an app has no HOME activity to find. */
    private fun promoterHidden() {
        lenovo()
        recovery().rememberLaunchers(listOf(promoter, oemSetup))
        hidden += listOf(promoter, oemSetup)
    }

    private fun turnsItselfOff(pkg: String, activity: String) = context.packageManager.setComponentEnabledSetting(
        ComponentName(pkg, activity),
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        0,
    )

    private fun stockTurnsItselfOff() = turnsItselfOff(stock, "com.android.searchlauncher.SearchLauncher")

    @Test fun `with no launcher left after setup, the hidden one is shown again, once, and the server told`() {
        promoterHidden()
        stockTurnsItselfOff()
        recovery().check()
        recovery().check()
        assertEquals(listOf(promoter), unhidden)
        assertEquals(listOf("$promoter: no other launcher was left"), reports)
    }

    @Test fun `nothing is shown again before the user unlocks, or before setup completes`() {
        promoterHidden()
        stockTurnsItselfOff()
        val users = shadowOf(context.getSystemService(UserManager::class.java))
        users.setUserUnlocked(false)
        recovery().check()
        users.setUserUnlocked(true)
        setupComplete = false
        recovery().check()
        assertEquals(emptyList<String>(), unhidden)
    }

    @Test fun `while another launcher is left, the hidden one stays hidden`() {
        promoterHidden()
        recovery().check()
        assertEquals(emptyList<String>(), unhidden)
    }

    @Test fun `the hidden launchers outlive the end of the hide's restart sequence`() {
        promoterHidden()
        val prefs = context.getSharedPreferences(EnrollmentHiddenApps.PrefsProgress.PREFS, Context.MODE_PRIVATE)
        EnrollmentHiddenApps.PrefsProgress(prefs).apply { save(listOf(promoter, oemSetup), 0) }.clear()
        stockTurnsItselfOff()
        recovery().check()
        assertEquals(listOf(promoter), unhidden)
    }

    @Test fun `a launcher Android won't show again stays saved, unreported, and is tried again at the next check`() {
        promoterHidden()
        stockTurnsItselfOff()
        refuse = true
        recovery().check()
        assertEquals(emptyList<String>(), reports)
        refuse = false
        recovery().check()
        assertEquals(listOf(promoter, promoter), unhidden)
        assertEquals(listOf("$promoter: no other launcher was left"), reports)
    }

    @Test fun `our own kiosk HOME doesn't count as left, so leaving the kiosk lands on the launcher shown again`() {
        promoterHidden()
        app(context.packageName) // a system app, as if preloaded: still not a launcher left
        activity(context.packageName, home(), name = "${context.packageName}.KioskHomeAlias")
        stockTurnsItselfOff()
        recovery().check()
        assertEquals(listOf(promoter), unhidden)
    }

    @Test fun `a saved launcher whose hide failed is still on, so it counts as left`() {
        lenovo()
        recovery().rememberLaunchers(listOf(promoter, stock))
        hidden += promoter // stock: Android didn't hide it
        recovery().check()
        assertEquals(emptyList<String>(), unhidden)
    }

    @Test fun `a saved launcher hidden after a check is still shown again later`() {
        lenovo()
        recovery().rememberLaunchers(listOf(promoter, stock))
        hidden += promoter
        stockTurnsItselfOff()
        recovery().check()
        hidden += stock // an enrollment retry hid it after all
        turnsItselfOff(promoter, "$IRONSOURCE.ui.activities.LauncherPostOOBEActivity")
        recovery().check()
        assertEquals(listOf(promoter, stock), unhidden)
    }

    @Test fun `when the list can't be written, the launchers come back to be left as they are`() {
        lenovo()
        val prefs = File(context.dataDir, "shared_prefs").apply { mkdirs() }
        check(prefs.setWritable(false, false)) { "could not make $prefs read-only" }
        try {
            assertEquals(listOf(promoter), recovery().rememberLaunchers(listOf(promoter, oemSetup)))
        } finally {
            prefs.setWritable(true, false)
        }
    }
}
