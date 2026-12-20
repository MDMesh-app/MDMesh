package com.mdmesh.core.transport

import com.mdmesh.core.testing.protoVector
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared wake-channel vectors (`proto/vectors/wake-signal.json`), which the server's AgentWakeHubTest reads too. */
class WakeSignalTest {
    private val vectors = protoVector("wake-signal.json")

    @Test fun readsEveryFrameTheServerSends() = assertReads("messages")

    @Test fun readsOrDropsOtherFrames() = assertReads("agentReads")

    private fun assertReads(group: String) {
        val cases = vectors.getValue(group).jsonArray
        assertTrue("the vector has $group", cases.isNotEmpty())
        for (case in cases) {
            val text = case.jsonObject.getValue("text").jsonPrimitive.content
            val reads = case.jsonObject.getValue("reads")
            val expected = if (reads is JsonNull) null else reads.jsonObject.let {
                WakeSignal(it.getValue("kind").jsonPrimitive.content, it.getValue("ttlSec").jsonPrimitive.intOrNull)
            }
            assertEquals(text, expected, WakeSignal.parse(text))
        }
    }
}
