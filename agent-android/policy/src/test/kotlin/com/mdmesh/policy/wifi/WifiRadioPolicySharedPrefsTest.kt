package com.mdmesh.policy.wifi

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SharedPreferences durability and atomicity tests for [SharedPrefsWifiRadioOffState] and
 * [WifiRadioPolicy] schedule safety-overdue tracking.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WifiRadioPolicySharedPrefsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val min = 60L * 1000L

    private class FakeRadio(
        var on: Boolean = true,
        var otherNetwork: Boolean = true,
    ) : WifiRadio {
        override fun isEnabled(): Boolean = on
        override fun setEnabled(enabled: Boolean): Boolean {
            on = enabled
            return true
        }
        override fun hasNonWifiInternet(): Boolean = otherNetwork
    }

    private class CountingSharedPreferences(
        private val delegate: SharedPreferences,
    ) : SharedPreferences by delegate {
        var commitCount: Int = 0
        val committedKeySets = mutableListOf<Set<String>>()

        override fun edit(): SharedPreferences.Editor {
            val inner = delegate.edit()
            val touched = mutableSetOf<String>()
            return object : SharedPreferences.Editor by inner {
                override fun putLong(key: String, value: Long): SharedPreferences.Editor {
                    touched += key
                    inner.putLong(key, value)
                    return this
                }
                override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
                    touched += key
                    inner.putBoolean(key, value)
                    return this
                }
                override fun remove(key: String): SharedPreferences.Editor {
                    touched += key
                    inner.remove(key)
                    return this
                }
                override fun commit(): Boolean {
                    commitCount++
                    committedKeySets += touched.toSet()
                    return inner.commit()
                }
            }
        }
    }

    @Test fun `incomplete overdue record without seq resets conservatively after genuine check-in and reboot`() {
        val rawPrefs = context.getSharedPreferences(SharedPrefsWifiRadioOffState.PREFS_NAME, Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()

        var now = 100 * min
        val radio = FakeRadio(on = true, otherNetwork = true)
        val policy = WifiRadioPolicy(
            radio = radio,
            restrict = { _, _ -> },
            sdkInt = 35,
            state = SharedPrefsWifiRadioOffState(context),
            clock = { now },
            isDeviceOwner = { true },
        )
        policy.setEnabled(false)
        assertFalse(radio.on)

        // Simulate an interrupted/legacy SharedPreferences record with safetyOverdueSince=200m and NO seq key.
        rawPrefs.edit()
            .putLong(SharedPrefsWifiRadioOffState.KEY_SAFETY_OVERDUE_SINCE, 200 * min)
            .remove(SharedPrefsWifiRadioOffState.KEY_SAFETY_OVERDUE_SEQ)
            .commit()

        // After a genuine check-in (contactSeq=1) and reboot before next heartbeat, minute 230 sees
        // safetyOverdue=true with acceptedContactSeq=1 and missing stored seq -> MUST reset to 230m atomically!
        now = 230 * min
        val reloadedState = SharedPrefsWifiRadioOffState(context)
        val postRebootPolicy = WifiRadioPolicy(
            radio = radio,
            restrict = { _, _ -> },
            sdkInt = 35,
            state = reloadedState,
            clock = { now },
            isDeviceOwner = { true },
        )
        val postRebootOverdue = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = true,
            acceptedContactSeq = 1L,
        )
        assertFalse(postRebootPolicy.selfHeal(lastCheckInOkMs = 220 * min, schedule = postRebootOverdue))
        assertFalse("Wi-Fi must stay OFF after genuine check-in + reboot despite missing legacy seq", radio.on)

        // Verify persisted state survived reload with BOTH sinceMs=230m and seq=1!
        val verifiedReload = SharedPrefsWifiRadioOffState(context)
        assertEquals(230 * min, verifiedReload.safetyOverdueSinceMs)
        assertEquals(1L, verifiedReload.safetyOverdueContactSeq)

        // Minute 259 (29m): still OFF; minute 260 (30m): heals cleanly and clears both keys.
        now = 259 * min
        assertFalse(postRebootPolicy.selfHeal(lastCheckInOkMs = 220 * min, schedule = postRebootOverdue))
        assertFalse(radio.on)
        now = 260 * min
        assertTrue(postRebootPolicy.selfHeal(lastCheckInOkMs = 220 * min, schedule = postRebootOverdue))
        assertTrue(radio.on)
        val clearedReload = SharedPrefsWifiRadioOffState(context)
        assertEquals(null, clearedReload.safetyOverdueSinceMs)
        assertEquals(null, clearedReload.safetyOverdueContactSeq)
    }

    @Test fun `incomplete overdue record with contactSeq zero backfills seq without losing elapsed progress`() {
        val rawPrefs = context.getSharedPreferences(SharedPrefsWifiRadioOffState.PREFS_NAME, Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()

        var now = 100 * min
        val radio = FakeRadio(on = true, otherNetwork = true)
        val state = SharedPrefsWifiRadioOffState(context)
        val policy = WifiRadioPolicy(
            radio = radio,
            restrict = { _, _ -> },
            sdkInt = 35,
            state = state,
            clock = { now },
            isDeviceOwner = { true },
        )
        policy.setEnabled(false)

        // Incomplete record with no prior accepted contact (contactSeq == 0): progress at 200m is valid.
        rawPrefs.edit()
            .putLong(SharedPrefsWifiRadioOffState.KEY_SAFETY_OVERDUE_SINCE, 200 * min)
            .remove(SharedPrefsWifiRadioOffState.KEY_SAFETY_OVERDUE_SEQ)
            .commit()

        now = 220 * min
        val zeroContactOverdue = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = true,
            acceptedContactSeq = 0L,
        )
        assertFalse(policy.selfHeal(lastCheckInOkMs = null, schedule = zeroContactOverdue))
        assertEquals("elapsed progress preserved when no contact ever succeeded", 200 * min, state.safetyOverdueSinceMs)
        assertEquals("seq 0 backfilled atomically", 0L, state.safetyOverdueContactSeq)

        now = 230 * min
        assertTrue(policy.selfHeal(lastCheckInOkMs = null, schedule = zeroContactOverdue))
        assertTrue(radio.on)
    }

    @Test fun `normal overdue save and clear commit both sinceMs and contactSeq atomically in one commit`() {
        val rawPrefs = context.getSharedPreferences("mdm_wifi_radio_atomic_test", Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()
        val counting = CountingSharedPreferences(rawPrefs)
        val state = SharedPrefsWifiRadioOffState(counting)

        var now = 100 * min
        val radio = FakeRadio(on = true, otherNetwork = true)
        val policy = WifiRadioPolicy(
            radio = radio,
            restrict = { _, _ -> },
            sdkInt = 35,
            state = state,
            clock = { now },
            isDeviceOwner = { true },
        )
        policy.setEnabled(false)
        counting.commitCount = 0
        counting.committedKeySets.clear()

        // First overdue heartbeat commits BOTH keys in ONE single commit().
        now = 200 * min
        val overdue = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = true,
            acceptedContactSeq = 3L,
        )
        assertFalse(policy.selfHeal(lastCheckInOkMs = 100 * min, schedule = overdue))
        assertEquals("overdue save must use exactly one atomic commit", 1, counting.commitCount)
        assertEquals(
            setOf(
                SharedPrefsWifiRadioOffState.KEY_SAFETY_OVERDUE_SINCE,
                SharedPrefsWifiRadioOffState.KEY_SAFETY_OVERDUE_SEQ,
            ),
            counting.committedKeySets.single(),
        )
        assertEquals(200 * min, state.safetyOverdueSinceMs)
        assertEquals(3L, state.safetyOverdueContactSeq)

        // Confirmed healthy clears BOTH keys in ONE single commit().
        counting.commitCount = 0
        counting.committedKeySets.clear()
        val healthy = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = false,
            acceptedContactSeq = 4L,
        )
        assertFalse(policy.selfHeal(lastCheckInOkMs = 205 * min, schedule = healthy))
        assertEquals("overdue clear must use exactly one atomic commit", 1, counting.commitCount)
        assertEquals(
            setOf(
                SharedPrefsWifiRadioOffState.KEY_SAFETY_OVERDUE_SINCE,
                SharedPrefsWifiRadioOffState.KEY_SAFETY_OVERDUE_SEQ,
            ),
            counting.committedKeySets.single(),
        )
        assertEquals(null, state.safetyOverdueSinceMs)
        assertEquals(null, state.safetyOverdueContactSeq)
    }
}
