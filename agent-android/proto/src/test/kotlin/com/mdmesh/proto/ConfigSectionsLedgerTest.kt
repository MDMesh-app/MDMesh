package com.mdmesh.proto

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Keeps [ConfigApplyPayload]'s section fields aligned with `proto/config-sections.json`. */
class ConfigSectionsLedgerTest {

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun `ConfigApplyPayload sections match proto config-sections ledger in order`() {
        val path = "proto/config-sections.json"
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, path).isFile }
        val ledger = Json.parseToJsonElement(File(root, path).readText())
            .jsonObject
            .getValue("sections")
            .jsonArray
            .map { it.jsonObject.getValue("name").jsonPrimitive.content }

        val descriptor = ConfigApplyPayload.serializer().descriptor
        val nonSections = setOf("revision", "configurationId")
        val payloadSections = (0 until descriptor.elementsCount)
            .map { descriptor.getElementName(it) }
            .filterNot { it in nonSections }

        assertEquals(ledger, payloadSections)
    }
}
