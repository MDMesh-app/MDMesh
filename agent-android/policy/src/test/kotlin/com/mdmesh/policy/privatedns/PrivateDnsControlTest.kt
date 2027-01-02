package com.mdmesh.policy.privatedns

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.ScheduleSelfHealContext
import com.mdmesh.proto.ConfigPrivateDns
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class PrivateDnsControlTest {

    private val strictJson: Json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = false
    }

    private fun loadVectors(): JsonObject {
        val path = "proto/vectors/private-dns.json"
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, path).isFile }
        return Json.parseToJsonElement(File(root, path).readText()).jsonObject
    }

    private class FakePlatform(
        override var sdkInt: Int = 34,
        var deviceOwner: Boolean = true,
    ) : PrivateDnsPlatform {
        var mode: Int = PrivateDnsControl.MODE_OPPORTUNISTIC
        var host: String? = null
        var locked: Boolean = false
        val calls = mutableListOf<String>()
        var nextHostStatus: Int = PrivateDnsControl.SET_NO_ERROR
        var nextOpportunisticStatus: Int = PrivateDnsControl.SET_NO_ERROR
        var hostReadOverride: Result<String?>? = null
        var modeReadOverride: Result<Int>? = null
        var lockReadOverride: Result<Boolean>? = null

        override fun isDeviceOwner(): Boolean = deviceOwner

        override fun setOpportunistic(): Result<Int> {
            calls += "opportunistic"
            if (nextOpportunisticStatus == PrivateDnsControl.SET_NO_ERROR) {
                mode = PrivateDnsControl.MODE_OPPORTUNISTIC
                host = null
            }
            return Result.success(nextOpportunisticStatus)
        }

        override fun setSpecifiedHost(host: String): Result<Int> {
            calls += "host:$host"
            if (nextHostStatus == PrivateDnsControl.SET_NO_ERROR) {
                mode = PrivateDnsControl.MODE_PROVIDER_HOSTNAME
                this.host = host
            }
            return Result.success(nextHostStatus)
        }

        override fun getMode(): Result<Int> = modeReadOverride ?: Result.success(mode)
        override fun getHost(): Result<String?> = hostReadOverride ?: Result.success(host)

        override fun setConfigLock(locked: Boolean): Result<Unit> {
            calls += "lock:$locked"
            this.locked = locked
            return Result.success(Unit)
        }

        override fun hasConfigLock(): Result<Boolean> = lockReadOverride ?: Result.success(locked)
    }

    @Test fun `shared vectors valid cases decode and canonicalize identically`() {
        val valid = loadVectors().getValue("valid").jsonArray
        assertTrue(valid.isNotEmpty())
        for (entry in valid) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val input = obj.getValue("input").toString()
            val expected = obj.getValue("expected").jsonObject
            val decoded = strictJson.decodeFromString(ConfigPrivateDns.serializer(), input)
            val result = PrivateDnsValidator.validate(decoded)
            assertTrue("$name should be valid, got $result", result is PrivateDnsValidator.Result.Valid)
            val validResult = result as PrivateDnsValidator.Result.Valid
            assertEquals("$name: mode", expected.getValue("mode").jsonPrimitive.content, validResult.mode)
            assertEquals("$name: host", expected["host"]?.jsonPrimitive?.content, validResult.host)
            assertEquals("$name: lock", expected["lock"]?.jsonPrimitive?.booleanOrNull ?: false, validResult.lock)
        }
    }

    @Test fun `shared vectors invalid cases are rejected`() {
        val invalid = loadVectors().getValue("invalid").jsonArray
        assertTrue(invalid.isNotEmpty())
        for (entry in invalid) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val inputEl: JsonElement = obj.getValue("input")
            val accepted = try {
                val decoded = strictJson.decodeFromString(ConfigPrivateDns.serializer(), inputEl.toString())
                PrivateDnsValidator.validate(decoded) is PrivateDnsValidator.Result.Valid
            } catch (_: SerializationException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            }
            assertFalse("$name must be rejected", accepted)
        }
    }

    @Test fun `normalizes hostname with Locale ROOT under Turkish locale`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("dns.info.io", PrivateDnsValidator.normalizeHostname("DNS.INFO.IO"))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test fun `supported only on API 29+ and Device Owner`() {
        assertFalse(DpmPrivateDnsControl(FakePlatform(sdkInt = 28, deviceOwner = true)).isSupported())
        assertFalse(DpmPrivateDnsControl(FakePlatform(sdkInt = 29, deviceOwner = false)).isSupported())
        assertTrue(DpmPrivateDnsControl(FakePlatform(sdkInt = 29, deviceOwner = true)).isSupported())
    }

    @Test fun `host_not_serving returns Deferred with host_not_serving reason and never Failed`() {
        val platform = FakePlatform(sdkInt = 31)
        platform.nextHostStatus = PrivateDnsControl.SET_ERROR_HOST_NOT_SERVING
        val control = DpmPrivateDnsControl(platform)

        val outcome = control.apply(ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net", lock = true))
        assertEquals(PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING), outcome)
        assertEquals(listOf("host:dns.quad9.net"), platform.calls)
        assertFalse("must not lock settings while host failed to resolve", platform.locked)
    }

    @Test fun `applies hostname with lock and releases lock plus resets to opportunistic`() {
        val platform = FakePlatform(sdkInt = 31)
        val control = DpmPrivateDnsControl(platform)

        assertEquals(
            PolicyOutcome.Applied,
            control.apply(ConfigPrivateDns(mode = "hostname", host = "DNS.Quad9.Net", lock = true)),
        )
        assertEquals(listOf("host:dns.quad9.net", "lock:true"), platform.calls)
        assertEquals("dns.quad9.net", platform.host)
        assertTrue(platform.locked)

        platform.calls.clear()
        assertEquals(PolicyOutcome.Applied, control.release())
        assertEquals(listOf("lock:false", "opportunistic"), platform.calls)
        assertEquals(PrivateDnsControl.MODE_OPPORTUNISTIC, platform.mode)
        assertFalse(platform.locked)
    }

    @Test fun `failure setting and readback mismatch return Failed`() {
        val platform = FakePlatform(sdkInt = 31)
        val control = DpmPrivateDnsControl(platform)

        platform.nextHostStatus = PrivateDnsControl.SET_ERROR_FAILURE_SETTING
        assertTrue(control.apply(ConfigPrivateDns(mode = "hostname", host = "dns.google")) is PolicyOutcome.Failed)

        platform.nextHostStatus = PrivateDnsControl.SET_NO_ERROR
        platform.hostReadOverride = Result.success("other.dns.example")
        assertTrue(control.apply(ConfigPrivateDns(mode = "hostname", host = "dns.google")) is PolicyOutcome.Failed)
    }

    @Test fun `transitioning lock from true to false clears lock before returning Deferred on host_not_serving`() {
        val platform = FakePlatform(sdkInt = 31)
        val control = DpmPrivateDnsControl(platform)

        assertEquals(
            PolicyOutcome.Applied,
            control.apply(ConfigPrivateDns(mode = "hostname", host = "dns.quad9.net", lock = true)),
        )
        assertTrue(platform.locked)

        platform.calls.clear()
        platform.nextHostStatus = PrivateDnsControl.SET_ERROR_HOST_NOT_SERVING
        val outcome = control.apply(ConfigPrivateDns(mode = "hostname", host = "unreachable.example.com", lock = false))
        assertEquals(PolicyOutcome.Deferred(PrivateDnsControl.DEFERRED_HOST_NOT_SERVING), outcome)
        assertEquals(listOf("lock:false", "host:unreachable.example.com"), platform.calls)
        assertFalse("lock: true -> false must not leave a stale lockout when host is unreachable", platform.locked)
    }

    @Test fun `unlock readback mismatch returns Failed in both apply and release`() {
        val platform = FakePlatform(sdkInt = 31)
        platform.locked = true
        platform.lockReadOverride = Result.success(true)
        val control = DpmPrivateDnsControl(platform)

        val applyOutcome = control.apply(ConfigPrivateDns(mode = "opportunistic", lock = false))
        assertTrue(
            "unlock readback mismatch in apply must fail, got $applyOutcome",
            applyOutcome is PolicyOutcome.Failed,
        )

        val releaseOutcome = control.release()
        assertTrue(
            "unlock readback mismatch in release must fail, got $releaseOutcome",
            releaseOutcome is PolicyOutcome.Failed,
        )
    }

    private val min = 60_000L

    private fun hostname(host: String, lock: Boolean? = null) =
        ConfigPrivateDns(mode = "hostname", host = host, lock = lock)

    private val quad9 = hostname("dns.quad9.net", lock = true)

    /** A strict host applied and seen by the heartbeat at minute 100, its last check-in then too. */
    private fun strict(platform: FakePlatform, state: PrivateDnsHealState, now: () -> Long): DpmPrivateDnsControl {
        val control = DpmPrivateDnsControl(platform, state, now)
        assertEquals(PolicyOutcome.Applied, control.apply(quad9))
        assertFalse(control.selfHeal(quad9, now()))
        platform.calls.clear()
        return control
    }

    @Test fun `30 minutes offline with a strict host falls back to opportunistic, the lock kept`() {
        var now = 100 * min
        val platform = FakePlatform()
        val state = InMemoryPrivateDnsHealState()
        val control = strict(platform, state) { now }

        now = 130 * min - 1
        assertFalse(control.selfHeal(quad9, 100 * min))
        assertEquals(PrivateDnsControl.MODE_PROVIDER_HOSTNAME, platform.mode)
        // A restart in between (a new instance, the same store) keeps the time already counted.
        now = 130 * min
        assertTrue(DpmPrivateDnsControl(platform, state, { now }).selfHeal(quad9, 100 * min))
        assertEquals(PrivateDnsControl.MODE_OPPORTUNISTIC, platform.mode)
        assertEquals(listOf("opportunistic"), platform.calls)
        assertTrue("the user still can't change it", platform.locked)
        now = 300 * min
        assertFalse("nothing left to heal", control.selfHeal(quad9, 100 * min))
    }

    @Test fun `a strict host is never undone while check-ins succeed`() {
        var now = 100 * min
        val platform = FakePlatform()
        val control = strict(platform, InMemoryPrivateDnsHealState()) { now }
        repeat(20) {
            now += 10 * min
            assertFalse(control.selfHeal(quad9, now - 10 * min))
        }
        assertEquals(emptyList<String>(), platform.calls)
    }

    @Test fun `a mode that is not strict is left alone, however long the device is offline`() {
        for (mode in listOf(PrivateDnsControl.MODE_OFF, PrivateDnsControl.MODE_OPPORTUNISTIC)) {
            var now = 100 * min
            val platform = FakePlatform().apply { this.mode = mode }
            val control = DpmPrivateDnsControl(platform, InMemoryPrivateDnsHealState(), { now })
            assertFalse(control.selfHeal(quad9, null))
            now = 1000 * min
            assertFalse(control.selfHeal(quad9, null))
            assertEquals(emptyList<String>(), platform.calls)
        }
    }

    @Test fun `a strict host set while offline gets its own 30 minutes`() {
        var now = 100 * min
        val platform = FakePlatform()
        val control = DpmPrivateDnsControl(platform, InMemoryPrivateDnsHealState(), { now })
        platform.setSpecifiedHost("dns.quad9.net")
        assertFalse("last contact long ago, but the host is new", control.selfHeal(quad9, 1 * min))
        now = 130 * min
        assertTrue(control.selfHeal(quad9, 1 * min))
    }

    @Test fun `an unreadable mode or a refused write heals nothing, and the next heartbeat retries`() {
        var now = 100 * min
        val platform = FakePlatform()
        val control = strict(platform, InMemoryPrivateDnsHealState()) { now }
        now = 130 * min
        platform.modeReadOverride = Result.failure(SecurityException("no"))
        assertFalse(control.selfHeal(quad9, 100 * min))
        platform.modeReadOverride = null
        platform.nextOpportunisticStatus = PrivateDnsControl.SET_ERROR_FAILURE_SETTING
        assertFalse(control.selfHeal(quad9, 100 * min))
        platform.nextOpportunisticStatus = PrivateDnsControl.SET_NO_ERROR
        assertTrue(control.selfHeal(quad9, 100 * min))
    }

    @Test fun `closed hours of a connectivity schedule don't count as offline`() {
        var now = 100 * min
        val platform = FakePlatform()
        val control = strict(platform, InMemoryPrivateDnsHealState()) { now }
        now = 900 * min
        assertFalse(control.selfHeal(quad9, 100 * min, ScheduleSelfHealContext(effectiveOpen = false)))
        val open = ScheduleSelfHealContext(effectiveOpen = true, currentEffectiveOpenAtMs = 890 * min)
        assertFalse(control.selfHeal(quad9, 100 * min, open))
        now = 920 * min
        assertTrue(control.selfHeal(quad9, 100 * min, open))
    }

    @Test fun `a host the user chose is never replaced, whatever the configuration asks for`() {
        val automatic = ConfigPrivateDns(mode = "opportunistic")
        for (managed in listOf(automatic, hostname("managed.example"), ConfigPrivateDns(mode = "hostname"))) {
            var now = 100 * min
            val platform = FakePlatform()
            val control = DpmPrivateDnsControl(platform, InMemoryPrivateDnsHealState(), { now })
            control.apply(managed)
            assertFalse(control.selfHeal(managed, 100 * min))
            platform.setSpecifiedHost("user.example")
            platform.calls.clear()
            repeat(5) {
                now += 30 * min
                assertFalse("$managed", control.selfHeal(managed, 100 * min))
            }
            assertEquals("user.example", platform.host)
            assertEquals(emptyList<String>(), platform.calls)
        }
    }

    @Test fun `the managed host set again after the user's own gets its own 30 minutes`() {
        var now = 100 * min
        val platform = FakePlatform()
        val control = strict(platform, InMemoryPrivateDnsHealState()) { now }
        platform.host = "user.example"
        now = 120 * min
        assertFalse(control.selfHeal(quad9, 100 * min))
        platform.host = "DNS.Quad9.net" // the same host, as Android may hand it back
        now = 130 * min
        assertFalse(control.selfHeal(quad9, 100 * min))
        now = 160 * min
        assertTrue(control.selfHeal(quad9, 100 * min))
    }

    @Test fun `a new strict host never inherits the time of the one before it`() {
        val next = hostname("next.example")
        val changes = mapOf<String, (DpmPrivateDnsControl, FakePlatform) -> Unit>(
            "released, then replaced" to { control, _ -> control.release(); control.apply(next) },
            "replaced" to { control, _ -> control.apply(next) },
            "replaced without this control seeing it" to { _, platform -> platform.setSpecifiedHost("next.example") },
        )
        for ((what, change) in changes) {
            var now = 100 * min
            val platform = FakePlatform()
            val control = strict(platform, InMemoryPrivateDnsHealState()) { now }
            now = 130 * min
            change(control, platform)
            assertFalse(what, control.selfHeal(next, 100 * min))
            assertEquals(what, "next.example", platform.host)
            now = 160 * min - 1
            assertFalse(what, control.selfHeal(next, 100 * min))
            now = 160 * min
            assertTrue(what, control.selfHeal(next, 100 * min))
        }
    }

    @Test fun `a strict host released or replaced, then set again, starts over`() {
        val changes = mapOf<String, (DpmPrivateDnsControl) -> Unit>(
            "released" to { it.release() },
            "replaced" to { it.apply(hostname("next.example")) },
        )
        for ((what, change) in changes) {
            var now = 100 * min
            val control = strict(FakePlatform(), InMemoryPrivateDnsHealState()) { now }
            now = 130 * min
            change(control)
            control.apply(quad9)
            assertFalse(what, control.selfHeal(quad9, 100 * min))
        }
    }

    @Test fun `the same host applied again, or unreadable for a while, keeps the time already counted`() {
        var now = 100 * min
        val platform = FakePlatform()
        val control = strict(platform, InMemoryPrivateDnsHealState()) { now }
        now = 130 * min
        control.apply(quad9)
        platform.hostReadOverride = Result.failure(SecurityException("no"))
        assertFalse(control.selfHeal(quad9, 100 * min))
        platform.hostReadOverride = null
        assertTrue(control.selfHeal(quad9, 100 * min))
    }
}
