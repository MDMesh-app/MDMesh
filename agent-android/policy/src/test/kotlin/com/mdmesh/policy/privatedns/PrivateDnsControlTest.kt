package com.mdmesh.policy.privatedns

import com.mdmesh.policy.PolicyOutcome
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
}
