package com.mdmesh.core.kiosk

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.testing.FakeRestrictionAccess
import com.mdmesh.policy.RestrictionAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SetupQuietTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences(SetupQuiet.PREFS, Context.MODE_PRIVATE)
    private val restrictions = FakeRestrictionAccess()
    private var complete = false
    private var boot = 1L
    private var now = 0L
    private val key = UserManager.DISALLOW_SYSTEM_ERROR_DIALOGS

    /** A new instance each time, as after a process restart: all it knows is in prefs. */
    private fun quiet() = SetupQuiet(prefs, restrictions, { complete }, { boot }, { now })

    private fun held() = key in restrictions.held

    @Test fun `held back until setup completes`() {
        quiet().hold()
        assertTrue(held())
        quiet().resume()
        assertTrue("setup not finished", held())
        complete = true
        quiet().resume()
        assertFalse(held())
    }

    @Test fun `lifted at the cap when setup never completes, kiosk or not`() {
        quiet().hold()
        now = SetupWait.CAP_MS - 1
        quiet().resume()
        assertTrue(held())
        now = SetupWait.CAP_MS
        quiet().resume()
        assertFalse(held())
    }

    @Test fun `lifted at the third reboot when setup never completes`() {
        quiet().hold()
        repeat(SetupWait.MAX_REBOOTS - 1) { boot++; now = 0; quiet().resume() }
        assertTrue(held())
        boot++
        quiet().resume()
        assertFalse(held())
    }

    @Test fun `a hold already in force is not ours to lift`() {
        restrictions.held += key
        quiet().hold()
        quiet().lift()
        complete = true
        quiet().resume()
        assertTrue(held())
    }

    @Test fun `a failed hold is tried again, and a failed lift too`() {
        restrictions.writeError = SecurityException("not device owner yet")
        quiet().hold()
        assertFalse(held())
        restrictions.writeError = null
        quiet().hold()
        assertTrue(held())
        restrictions.writeError = IllegalStateException("refused")
        quiet().lift()
        assertTrue(held())
        restrictions.writeError = null
        complete = true
        quiet().resume()
        assertEquals(emptySet<String>(), restrictions.held)
    }

    @Test fun `nothing is held back once setup is complete`() {
        complete = true
        quiet().hold()
        assertFalse(held())
    }

    @Test fun `a process death right after the restriction is set still leaves its record and deadline`() {
        var onDisk: Map<String, *> = emptyMap<String, Any>()
        val dying = object : RestrictionAccess by restrictions {
            override fun addRestriction(key: String) {
                restrictions.addRestriction(key)
                onDisk = prefs.all.toMap() // what a death now would leave
            }
        }
        SetupQuiet(prefs, dying, { complete }, { boot }, { now }).hold()
        prefs.edit().clear().apply {
            onDisk.forEach { (k, v) ->
                when (v) {
                    is Boolean -> putBoolean(k, v)
                    is Long -> putLong(k, v)
                    is Int -> putInt(k, v)
                    else -> error("unexpected $k")
                }
            }
        }.commit()
        now = SetupWait.CAP_MS
        quiet().resume()
        assertFalse(held())
    }

    @Test fun `nothing is held back when the hold can't be saved`() {
        val full = object : SharedPreferences by prefs {
            override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by prefs.edit() {
                override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = this
                override fun commit() = false
            }
        }
        SetupQuiet(full, restrictions, { complete }, { boot }, { now }).hold()
        assertFalse(held())
    }
}
