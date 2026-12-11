package com.mdmesh.core.kiosk

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AndroidKioskHomeSwitchTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val pm = context.packageManager
    private val alias = ComponentName(context.packageName, "com.mdmesh.agent.KioskHomeAlias")
    private val home = AndroidKioskHomeSwitch(context, alias)

    // #344: each write of the alias's state announces a HOME change. The spike: the run the lock queues and the net
    // can both run, and the second must make no call.
    @Test fun `setting the alias to the state it has writes nothing`() {
        home.setClaimEnabled(true)
        assertEquals(PackageManager.DONT_KILL_APP, shadowOf(pm).getComponentEnabledSettingFlags(alias))
        // Marks the last write: a write by the switch would set DONT_KILL_APP again.
        pm.setComponentEnabledSetting(alias, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, 0)
        home.setClaimEnabled(true)
        assertEquals("no second write", 0, shadowOf(pm).getComponentEnabledSettingFlags(alias))
        home.setClaimEnabled(false)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(alias))
    }

    @Test fun `HOME is owned only while the alias is enabled and resolves`() {
        assertFalse("not a HOME activity", home.ownsHome())
        shadowOf(pm).addActivityIfNotPresent(alias)
        val filter = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        shadowOf(pm).addIntentFilterForActivity(alias, filter)
        home.setClaimEnabled(true)
        assertTrue(home.ownsHome())
        home.setClaimEnabled(false)
        assertFalse("a disabled alias doesn't resolve", home.ownsHome())
    }
}
