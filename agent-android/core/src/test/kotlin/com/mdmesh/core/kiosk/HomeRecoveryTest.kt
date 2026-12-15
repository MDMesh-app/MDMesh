package com.mdmesh.core.kiosk

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.UserManager
import com.mdmesh.core.apps.LauncherFixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** [HomeRecovery] on the Lenovo, its promoter hidden at enrollment since the stock launcher was left. */
@RunWith(RobolectricTestRunner::class)
class HomeRecoveryTest : LauncherFixture() {
    private val unhidden = mutableListOf<String>()
    private val reports = mutableListOf<String>()
    private var setupComplete = true

    private fun recovery() = HomeRecovery(context, { setupComplete }, { unhidden += it }, { reports += it })

    private fun promoterHidden() {
        lenovo()
        val recovery = recovery()
        assertTrue(recovery.isLauncher(promoter))
        assertFalse(recovery.isLauncher(oemSetup))
        recovery.remember(promoter)
    }

    private fun stockTurnsItselfOff() = context.packageManager.setComponentEnabledSetting(
        ComponentName(stock, "com.android.searchlauncher.SearchLauncher"),
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        0,
    )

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
}
