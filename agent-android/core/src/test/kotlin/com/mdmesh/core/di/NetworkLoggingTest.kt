package com.mdmesh.core.di

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkLoggingTest {

    @Test
    fun `debug transport does not log SIM identifiers`() {
        val iccid = "0012345678901234567"
        val body = """{"identity":{"iccid":["$iccid"],"simSubscriptions":[{"iccid":"$iccid"}]}}"""
        val logs = mutableListOf<String>()

        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(body))
            val client = OkHttpClient.Builder()
                .addInterceptor(
                    NetworkModule.apiLoggingInterceptor(true) { logs.add(it) },
                )
                .build()

            val request = Request.Builder()
                .url(server.url("/checkin"))
                .post(body.toRequestBody())
                .build()

            client.newCall(request).execute().use { response ->
                assertTrue(response.isSuccessful)
            }

            assertEquals(body, server.takeRequest().body.readUtf8())
            assertTrue(logs.any { it.contains("POST") })
            assertFalse(logs.any { it.contains(iccid) })
            assertFalse(logs.any { it.contains("simSubscriptions") })
        }
    }

    @Test
    fun `debug transport redacts Authorization header even at HEADERS level`() {
        val secret = "super-secret-device-token"
        val logs = mutableListOf<String>()
        val interceptor = NetworkModule.apiLoggingInterceptor(true) { logs.add(it) }.apply {
            level = HttpLoggingInterceptor.Level.HEADERS
        }

        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"status":"OK"}"""))
            val client = OkHttpClient.Builder()
                .addInterceptor(interceptor)
                .build()

            val request = Request.Builder()
                .url(server.url("/checkin"))
                .header("Authorization", "Bearer $secret")
                .post("{}".toRequestBody())
                .build()

            client.newCall(request).execute().use { response ->
                assertTrue(response.isSuccessful)
            }

            assertEquals("Bearer $secret", server.takeRequest().getHeader("Authorization"))
            assertTrue(logs.any { it.contains("Authorization: ██") })
            assertFalse(logs.any { it.contains(secret) })
        }
    }

    @Test
    fun `release transport disables logging`() {
        assertEquals(
            HttpLoggingInterceptor.Level.NONE,
            NetworkModule.apiLoggingInterceptor(false).level,
        )
    }
}
