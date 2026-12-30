package com.mdmesh.policy.wifi

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.UserRestrictions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The `wifiRadio` decision logic over a fake radio and restriction sink (no Android types): the radio is only
 * switched off when another network keeps the device reachable, and Android 13+ also locks the user's toggle.
 */
class WifiRadioPolicyTest {

    private class FakeRadio(
        var on: Boolean,
        var otherNetwork: Boolean = false,
        var platformAccepts: Boolean = true,
    ) : WifiRadio {
        val calls = mutableListOf<Boolean>()
        override fun isEnabled() = on
        override fun setEnabled(enabled: Boolean): Boolean {
            calls += enabled
            if (platformAccepts) on = enabled
            return platformAccepts
        }
        override fun hasNonWifiInternet() = otherNetwork
    }

    private class FakeRestrictions : (String, Boolean) -> Unit {
        val active = mutableSetOf<String>()
        override fun invoke(key: String, add: Boolean) { if (add) active += key else active -= key }
    }

    private fun policy(radio: WifiRadio, r: FakeRestrictions, sdk: Int) =
        WifiRadioPolicy(radio, r, sdk) { true }

    @Test fun `off with another network turns the radio off and locks the toggle on Android 13+`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val r = FakeRestrictions()
        assertEquals(PolicyOutcome.Applied, policy(radio, r, 33).setEnabled(false))
        assertEquals(false, radio.on)
        assertEquals(setOf(UserRestrictions.DISALLOW_CHANGE_WIFI_STATE), r.active)
    }

    @Test fun `off is refused while Wi-Fi is the only network, so the device stays reachable`() {
        val radio = FakeRadio(on = true, otherNetwork = false); val r = FakeRestrictions()
        val o = policy(radio, r, 34).setEnabled(false)
        assertTrue("deferred, not failed: the rest of the configuration must still apply", o is PolicyOutcome.Deferred)
        assertEquals(true, radio.on)
        assertTrue("radio untouched", radio.calls.isEmpty())
        assertTrue("nothing locked either", r.active.isEmpty())
    }

    @Test fun `off when the radio is already off only locks (no connectivity check needed)`() {
        val radio = FakeRadio(on = false, otherNetwork = false); val r = FakeRestrictions()
        assertEquals(PolicyOutcome.Applied, policy(radio, r, 33).setEnabled(false))
        assertTrue(radio.calls.isEmpty())
        assertEquals(setOf(UserRestrictions.DISALLOW_CHANGE_WIFI_STATE), r.active)
    }

    @Test fun `below Android 13 there is no toggle lock, only the radio switch`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val r = FakeRestrictions()
        assertEquals(PolicyOutcome.Applied, policy(radio, r, 30).setEnabled(false))
        assertEquals(false, radio.on)
        assertTrue(r.active.isEmpty())
    }

    @Test fun `on releases the lock and turns the radio on`() {
        val radio = FakeRadio(on = false)
        val r = FakeRestrictions().apply { active += UserRestrictions.DISALLOW_CHANGE_WIFI_STATE }
        assertEquals(PolicyOutcome.Applied, policy(radio, r, 33).setEnabled(true))
        assertEquals(true, radio.on)
        assertTrue(r.active.isEmpty())
    }

    @Test fun `a platform refusal is reported, not swallowed`() {
        val radio = FakeRadio(on = false, platformAccepts = false); val r = FakeRestrictions()
        assertTrue(policy(radio, r, 33).setEnabled(true) is PolicyOutcome.Failed)
    }

    @Test fun `capability key is wifiRadio, distinct from the wifi settings lock`() {
        assertEquals("wifiRadio", policy(FakeRadio(on = true), FakeRestrictions(), 33).capabilityKey)
        assertEquals("no_change_wifi_state", UserRestrictions.DISALLOW_CHANGE_WIFI_STATE)
    }

    @Test fun `release lifts the toggle lock without touching the radio`() {
        val radio = FakeRadio(on = false)
        val r = FakeRestrictions().apply { active += UserRestrictions.DISALLOW_CHANGE_WIFI_STATE }
        assertEquals(PolicyOutcome.Applied, policy(radio, r, 33).release())
        assertTrue(r.active.isEmpty())
        assertTrue(radio.calls.isEmpty())
    }

    private var now = 0L
    private val min = 60_000L

    private fun healing(radio: WifiRadio, r: FakeRestrictions, state: WifiRadioOffState, sdk: Int = 33) =
        WifiRadioPolicy(radio, r, sdk, state, { now }) { true }

    @Test fun `deferred Off says no other network`() {
        val o = policy(FakeRadio(on = true, otherNetwork = false), FakeRestrictions(), 33).setEnabled(false)
        assertTrue((o as PolicyOutcome.Deferred).reason.startsWith("no other network"))
    }

    private val heal = WifiRadioPolicy.HEAL_AFTER_MS

    @Test fun `Wi-Fi comes back on when the server is unreachable, even with validated cellular`() {
        // The server is only reachable over the Wi-Fi LAN: cellular is up, but no check-in gets through.
        val radio = FakeRadio(on = true, otherNetwork = true); val r = FakeRestrictions()
        val state = InMemoryWifiRadioOffState(); val p = healing(radio, r, state)
        now = 100 * min
        assertEquals(PolicyOutcome.Applied, p.setEnabled(false))
        now += heal - min
        assertFalse(p.selfHeal(lastCheckInOkMs = 100 * min))
        assertEquals(false, radio.on)
        now += min
        assertTrue("long enough without reaching the server: Wi-Fi back on", p.selfHeal(100 * min))
        assertEquals(true, radio.on)
        assertTrue("toggle lock lifted", r.active.isEmpty())
        assertTrue(state.heldOn)
        assertEquals("still armed until Wi-Fi is seen on", now, state.offSinceMs)
        assertFalse("nothing more to heal", p.selfHeal(100 * min))
        assertEquals(null, state.offSinceMs)
    }

    @Test fun `an accepted enable that never brings Wi-Fi up is retried after another wait`() {
        val radio = FakeRadio(on = true, otherNetwork = true)
        val p = healing(radio, FakeRestrictions(), InMemoryWifiRadioOffState())
        p.setEnabled(false)
        now = heal
        assertTrue(p.selfHeal(null))
        radio.on = false // the platform accepted, but the radio never came up
        now = 2 * heal - min
        assertFalse(p.selfHeal(null))
        now = 2 * heal
        assertTrue(p.selfHeal(null))
        assertEquals(listOf(false, true, true), radio.calls)
    }

    @Test fun `a device that checks in on every heartbeat never heals, even when heartbeats run late`() {
        // The heartbeat is a 10-minute alarm that fires late on an idle device (setAndAllowWhileIdle): the heal
        // must wait for several missed heartbeats, not one late one.
        val heartbeatMs = 10 * min
        assertTrue(heal >= 3 * heartbeatMs)
        val radio = FakeRadio(on = true, otherNetwork = true)
        val p = healing(radio, FakeRestrictions(), InMemoryWifiRadioOffState())
        p.setEnabled(false)
        var lastOk = now
        for (gap in listOf(10L, 17L, 12L, 17L, 16L, 10L, 17L, 17L)) {
            now += gap * min
            assertFalse("heartbeat ${gap}m after a good check-in", p.selfHeal(lastOk))
            lastOk = now // this heartbeat's check-in reaches the server
        }
        assertEquals(false, radio.on)
    }

    @Test fun `no heal soon after turning off, even when the last check-in is older`() {
        val radio = FakeRadio(on = true, otherNetwork = true)
        val p = healing(radio, FakeRestrictions(), InMemoryWifiRadioOffState())
        now = 600 * min
        p.setEnabled(false)
        now += heal - min
        assertFalse(p.selfHeal(lastCheckInOkMs = 0))
        assertFalse(p.selfHeal(lastCheckInOkMs = null))
        assertEquals(false, radio.on)
    }

    @Test fun `a check-in after turning off restarts the wait`() {
        val radio = FakeRadio(on = true, otherNetwork = true)
        val p = healing(radio, FakeRestrictions(), InMemoryWifiRadioOffState())
        p.setEnabled(false)
        val ok = heal + 5 * min
        now = ok + heal - min
        assertFalse(p.selfHeal(lastCheckInOkMs = ok))
        now = ok + heal
        assertTrue(p.selfHeal(lastCheckInOkMs = ok))
    }

    @Test fun `a refused enable keeps the state and the next heartbeat retries`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val r = FakeRestrictions()
        val state = InMemoryWifiRadioOffState(); val p = healing(radio, r, state)
        p.setEnabled(false)
        radio.platformAccepts = false
        now = heal
        assertFalse(p.selfHeal(null))
        assertTrue("lock lifted anyway, so the user can turn it on", r.active.isEmpty())
        assertEquals(0L, state.offSinceMs); assertFalse(state.heldOn)
        radio.platformAccepts = true
        now = heal + 10 * min
        assertTrue(p.selfHeal(null))
        assertEquals(true, radio.on)
    }

    @Test fun `held on after a heal, Off is deferred until the configuration changes`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val r = FakeRestrictions()
        val state = InMemoryWifiRadioOffState(); val p = healing(radio, r, state)
        p.setEnabled(false); now = heal; assertTrue(p.selfHeal(null))
        // A re-send or a boot re-apply (a new instance over the persisted state) must not strand it again.
        val again = healing(radio, r, state).setEnabled(false)
        assertTrue(again is PolicyOutcome.Deferred && again.reason.startsWith("no connection to the server"))
        assertEquals(true, radio.on); assertTrue(r.active.isEmpty())
        p.endHold()
        assertEquals(PolicyOutcome.Applied, p.setEnabled(false))
        assertEquals(false, radio.on)
    }

    @Test fun `On and Not managed end the hold`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        state.heldOn = true; p.setEnabled(true); assertFalse(state.heldOn)
        state.heldOn = true; p.release(); assertFalse(state.heldOn)
    }

    @Test fun `the off time survives a reboot and a boot re-apply does not restart it`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        healing(radio, FakeRestrictions(), state).setEnabled(false)
        now = heal - 2 * min
        val afterBoot = healing(radio, FakeRestrictions(), state)
        assertEquals(PolicyOutcome.Applied, afterBoot.setEnabled(false))
        now = heal
        assertTrue(afterBoot.selfHeal(null))
    }

    @Test fun `the off time is recorded before the radio is switched, and cleared when the platform refuses`() {
        val state = InMemoryWifiRadioOffState()
        val radio = object : WifiRadio {
            var accept = true
            override fun isEnabled() = true
            override fun setEnabled(enabled: Boolean): Boolean {
                assertEquals("persisted before the switch", 7L, state.offSinceMs)
                return accept
            }
            override fun hasNonWifiInternet() = true
        }
        now = 7
        assertEquals(PolicyOutcome.Applied, healing(radio, FakeRestrictions(), state).setEnabled(false))
        state.offSinceMs = null; radio.accept = false
        assertTrue(healing(radio, FakeRestrictions(), state).setEnabled(false) is PolicyOutcome.Failed)
        assertEquals(null, state.offSinceMs)
    }

    @Test fun `no self-heal when the policy did not turn Wi-Fi off`() {
        val radio = FakeRadio(on = false, otherNetwork = false); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        now = 10 * heal
        assertFalse(p.selfHeal(null))
        assertEquals(false, radio.on)
        p.setEnabled(true); radio.on = false
        now = 20 * heal
        assertFalse("On clears it", p.selfHeal(null))
    }

    @Test fun `a clock going back restarts the wait instead of blocking the heal`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        now = 1_000 * min
        p.setEnabled(false)
        now = 5 * min // e.g. the clock reset after the battery ran flat
        assertFalse(p.selfHeal(lastCheckInOkMs = 999 * min))
        assertEquals(5 * min, state.offSinceMs)
        now = 5 * min + heal
        assertTrue("a check-in from before the jump is ignored", p.selfHeal(lastCheckInOkMs = 999 * min))
    }

    @Test fun `Not managed while Wi-Fi is off keeps the heal armed`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val r = FakeRestrictions()
        val state = InMemoryWifiRadioOffState(); val p = healing(radio, r, state)
        p.setEnabled(false)
        assertEquals(PolicyOutcome.Applied, p.release())
        assertTrue(r.active.isEmpty()); assertEquals(false, radio.on)
        now = heal
        assertTrue(p.selfHeal(null)); assertEquals(true, radio.on)
    }

    @Test fun `Wi-Fi seen on disarms the heal, so a later user-driven off is left alone`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        p.setEnabled(false); p.release()
        radio.on = true // the user turns Wi-Fi on (the key is not managed any more)
        now = 10 * min
        assertFalse(p.selfHeal(null))
        assertEquals(null, state.offSinceMs)
        radio.on = false // ... and off again, and the device then stops checking in
        now = 10 * heal
        assertFalse(p.selfHeal(null))
        assertEquals(false, radio.on)
    }

    @Test fun `Not managed with Wi-Fi on clears the off state`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        p.setEnabled(false); radio.on = true // the user turned it back on (below Android 13)
        p.release()
        assertEquals(null, state.offSinceMs)
    }

    @Test fun `a VPN is not another network (it usually runs over the Wi-Fi being turned off)`() {
        assertTrue(WifiRadioPolicy.isOtherInternet(internet = true, validated = true, wifi = false, vpn = false))
        assertFalse(WifiRadioPolicy.isOtherInternet(internet = true, validated = true, wifi = false, vpn = true))
        assertFalse(WifiRadioPolicy.isOtherInternet(internet = true, validated = true, wifi = true, vpn = false))
        assertFalse(WifiRadioPolicy.isOtherInternet(internet = true, validated = false, wifi = false, vpn = false))
    }

    @Test fun `schedule closed without overdue safety does not heal overnight`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        now = 100 * min
        p.setEnabled(false)
        now += 10 * 60 * min // 10 hours overnight while closed and safety contact is not overdue
        val closed = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = false,
        )
        assertFalse(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = closed))
        assertFalse(radio.on)
        assertEquals(null, state.safetyOverdueSinceMs)
    }

    @Test fun `schedule closed heals after 30 min overdue and never resets safetyOverdueSinceMs on heartbeats`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        now = 100 * min
        p.setEnabled(false)

        val overdueClosed = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = true,
        )
        now = 200 * min
        assertFalse("starts overdue clock", p.selfHeal(lastCheckInOkMs = 100 * min, schedule = overdueClosed))
        assertEquals(200 * min, state.safetyOverdueSinceMs)

        // Repeated heartbeats at +10m and +29m must never reset safetyOverdueSinceMs.
        now = 210 * min
        assertFalse(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = overdueClosed))
        assertEquals(200 * min, state.safetyOverdueSinceMs)

        now = 229 * min
        assertFalse("29 min overdue: still waiting", p.selfHeal(lastCheckInOkMs = 100 * min, schedule = overdueClosed))
        assertEquals(200 * min, state.safetyOverdueSinceMs)

        now = 230 * min
        assertTrue("30 min overdue: Wi-Fi heals", p.selfHeal(lastCheckInOkMs = 100 * min, schedule = overdueClosed))
        assertTrue(radio.on)
    }

    @Test fun `safetyOverdueSinceMs survives reopening until a check-in actually succeeds`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        now = 100 * min
        p.setEnabled(false)

        val overdueClosed = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = true,
        )
        // Becomes overdue while closed at t=200m.
        now = 200 * min
        assertFalse(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = overdueClosed))
        assertEquals(200 * min, state.safetyOverdueSinceMs)

        // Window reopens at t=220m with no check-in success yet: overdue marker MUST survive!
        now = 225 * min
        val reopened = ScheduleSelfHealContext(
            effectiveOpen = true,
            currentEffectiveOpenAtMs = 220 * min,
            safetyOverdue = true,
        )
        assertFalse("only 25m overdue, 5m open", p.selfHeal(lastCheckInOkMs = 100 * min, schedule = reopened))
        assertEquals("overdue marker survived reopen", 200 * min, state.safetyOverdueSinceMs)

        // At t=230m (30m overdue even though only 10m since reopen), Wi-Fi heals!
        now = 230 * min
        assertTrue("heals at 30m overdue across reopen", p.selfHeal(lastCheckInOkMs = 100 * min, schedule = reopened))
        assertTrue(radio.on)

        // If a check-in DOES succeed after overdue started, safetyOverdueSinceMs clears cleanly.
        val radio2 = FakeRadio(on = true, otherNetwork = true); val state2 = InMemoryWifiRadioOffState()
        val p2 = healing(radio2, FakeRestrictions(), state2)
        now = 100 * min
        p2.setEnabled(false)
        now = 200 * min
        p2.selfHeal(100 * min, overdueClosed)
        assertEquals(200 * min, state2.safetyOverdueSinceMs)
        now = 225 * min
        val openOk = ScheduleSelfHealContext(
            effectiveOpen = true,
            currentEffectiveOpenAtMs = 220 * min,
            safetyOverdue = false,
        )
        assertFalse(p2.selfHeal(lastCheckInOkMs = 221 * min, schedule = openOk))
        assertEquals("cleared once check-in succeeded", null, state2.safetyOverdueSinceMs)
    }

    @Test fun `future lastSuccess timestamp is filtered before taking max with currentEffectiveOpenAt`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        now = 100 * min
        p.setEnabled(false)

        // Device clock jumped backward so lastCheckInOkMs is in the future (999 * min > now).
        // Open window started at 100 * min; at 130 * min, future lastSuccess must be ignored so Wi-Fi heals!
        now = 130 * min
        val openCtx = ScheduleSelfHealContext(
            effectiveOpen = true,
            currentEffectiveOpenAtMs = 100 * min,
            safetyOverdue = false,
        )
        assertTrue(
            "future lastSuccess must not suppress self-heal indefinitely",
            p.selfHeal(lastCheckInOkMs = 999 * min, schedule = openCtx),
        )
        assertTrue(radio.on)
    }

    @Test fun `open window measures 30 min from currentEffectiveOpenAt when offSince predates opening`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        now = 100 * min
        p.setEnabled(false)

        // Reopened at t=500m; at t=529m only 29m elapsed since opening -> do not heal yet.
        now = 529 * min
        val openCtx = ScheduleSelfHealContext(
            effectiveOpen = true,
            currentEffectiveOpenAtMs = 500 * min,
            safetyOverdue = false,
        )
        assertFalse(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = openCtx))
        assertFalse(radio.on)

        now = 530 * min
        assertTrue(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = openCtx))
        assertTrue(radio.on)
    }

    @Test fun `safetyOverdue false clears stale safetyOverdueSinceMs so Wi-Fi never heals spuriously overnight`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        now = 100 * min
        p.setEnabled(false)

        // Simulate a stale safetyOverdueSinceMs persisted earlier (e.g. from an older process or glitch).
        state.safetyOverdueSinceMs = 105 * min

        // At t=115m, schedule reports closed & safetyOverdue = false (check-in succeeded at t=100m, BEFORE 105m):
        // selfHeal MUST clear stale safetyOverdueSinceMs!
        now = 115 * min
        val healthyClosed = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = false,
        )
        assertFalse(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = healthyClosed))
        assertEquals(
            "stale safetyOverdueSinceMs must be cleared when safetyOverdue=false",
            null,
            state.safetyOverdueSinceMs,
        )

        // 30+ minutes later overnight (t=150m): Wi-Fi stays OFF!
        now = 150 * min
        assertFalse(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = healthyClosed))
        assertFalse("Wi-Fi must remain off overnight", radio.on)
    }

    @Test fun `unknown Loading safetyOverdue preserves progress and offSince null clears stale marker`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        now = 100 * min
        p.setEnabled(false)

        // Device becomes overdue while closed at t=200m and accumulates 30 minutes of recovery progress.
        now = 200 * min
        val overdueClosed = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = true,
        )
        assertFalse(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = overdueClosed))
        assertEquals(200 * min, state.safetyOverdueSinceMs)

        // Heartbeat during Loading (safetyOverdue = null) at t=230m MUST preserve the 200m marker (not erase it!).
        now = 230 * min
        val loadingCtx = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = null,
        )
        assertFalse(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = loadingCtx))
        assertEquals("Loading must preserve accumulated safetyOverdueSinceMs", 200 * min, state.safetyOverdueSinceMs)
        assertFalse(radio.on)

        // Next confirmed overdue heartbeat heals immediately without restarting the 30m timer!
        assertTrue(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = overdueClosed))
        assertTrue("Wi-Fi healed immediately once confirmed overdue", radio.on)

        // When offSinceMs == null and safetyOverdue == false, any stale safetyOverdueSinceMs is still cleared!
        val state2 = InMemoryWifiRadioOffState().apply { safetyOverdueSinceMs = 150 * min }
        val p2 = healing(FakeRadio(on = true, otherNetwork = true), FakeRestrictions(), state2)
        val healthyClosed = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = false,
        )
        assertFalse(p2.selfHeal(lastCheckInOkMs = 100 * min, schedule = healthyClosed))
        assertEquals("stale marker cleared even when offSinceMs is null", null, state2.safetyOverdueSinceMs)
    }

    @Test fun `pre-rollback future lastSuccessMs never erases safetyOverdueSinceMs across Loading or overdue heals`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        now = 100 * min
        p.setEnabled(false)

        // Clock rolled back: lastSuccessMs is 220m (future relative to 200m) when overdue recovery starts at 200m.
        now = 200 * min
        val overdueClosed = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = true,
        )
        assertFalse(p.selfHeal(lastCheckInOkMs = 220 * min, schedule = overdueClosed))
        assertEquals(200 * min, state.safetyOverdueSinceMs)

        // At minute 230 (wall clock caught up past 220m, with NO new contact), Loading (safetyOverdue = null)
        // must preserve safetyOverdueSinceMs = 200m untouched!
        now = 230 * min
        val loadingCtx = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = null,
        )
        assertFalse(p.selfHeal(lastCheckInOkMs = 220 * min, schedule = loadingCtx))
        assertEquals(
            "Loading must preserve safetyOverdueSinceMs even after wall clock passes pre-rollback lastSuccessMs",
            200 * min,
            state.safetyOverdueSinceMs,
        )
        assertFalse(radio.on)

        // Confirmed safetyOverdue = true at minute 230 must still heal immediately (not treat 220m as new contact)!
        assertTrue(p.selfHeal(lastCheckInOkMs = 220 * min, schedule = overdueClosed))
        assertTrue("Wi-Fi must heal cleanly once 30m overdue", radio.on)

        // Once a genuine new contact occurs (safetyOverdue = false), overdue marker clears immediately.
        val state2 = InMemoryWifiRadioOffState().apply { safetyOverdueSinceMs = 200 * min }
        val p2 = healing(FakeRadio(on = true, otherNetwork = true), FakeRestrictions(), state2)
        val healthyClosed = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = false,
        )
        assertFalse(p2.selfHeal(lastCheckInOkMs = 231 * min, schedule = healthyClosed))
        assertEquals(null, state2.safetyOverdueSinceMs)
    }

    @Test fun `advancing acceptedContactSeq after check-in and reboot resets safetyOverdueSinceMs`() {
        val radio = FakeRadio(on = true, otherNetwork = true); val state = InMemoryWifiRadioOffState()
        val p = healing(radio, FakeRestrictions(), state)
        now = 100 * min
        p.setEnabled(false)

        // Start overdue episode at minute 200 with contactSeq = 1.
        now = 200 * min
        val overdueSeq1 = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = true,
            acceptedContactSeq = 1L,
        )
        assertFalse(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = overdueSeq1))
        assertEquals(200 * min, state.safetyOverdueSinceMs)
        assertEquals(1L, state.safetyOverdueContactSeq)

        // Minute 220: still <30m, Wi-Fi stays OFF.
        now = 220 * min
        assertFalse(p.selfHeal(lastCheckInOkMs = 100 * min, schedule = overdueSeq1))
        assertEquals(200 * min, state.safetyOverdueSinceMs)

        // Genuine check-in succeeded (contactSeq -> 2), then device rebooted before next heartbeat.
        // At minute 230 (new boot, closed), safetyOverdue is true again, but contactSeq advanced to 2:
        // MUST reset safetyOverdueSinceMs to 230m and keep Wi-Fi OFF!
        now = 230 * min
        val overdueSeq2 = ScheduleSelfHealContext(
            effectiveOpen = false,
            currentEffectiveOpenAtMs = null,
            safetyOverdue = true,
            acceptedContactSeq = 2L,
        )
        assertFalse(p.selfHeal(lastCheckInOkMs = 220 * min, schedule = overdueSeq2))
        assertFalse("Wi-Fi must stay OFF after genuine contact + reboot", radio.on)
        assertEquals("overdue timer must reset to 230m", 230 * min, state.safetyOverdueSinceMs)
        assertEquals(2L, state.safetyOverdueContactSeq)

        // Minute 259 (29m after reset): still OFF; minute 260 (30m): heals cleanly!
        now = 259 * min
        assertFalse(p.selfHeal(lastCheckInOkMs = 220 * min, schedule = overdueSeq2))
        assertFalse(radio.on)
        now = 260 * min
        assertTrue(p.selfHeal(lastCheckInOkMs = 220 * min, schedule = overdueSeq2))
        assertTrue(radio.on)
        assertEquals(null, state.safetyOverdueSinceMs)
        assertEquals(null, state.safetyOverdueContactSeq)
    }
}
