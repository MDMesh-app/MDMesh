package com.mdmesh.core.testing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File

/** A shared JSON contract file under the repository's `proto/`. */
fun protoFile(relativePath: String): JsonObject {
    val path = "proto/$relativePath"
    val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, path).isFile }
    return Json.parseToJsonElement(File(root, path).readText()).jsonObject
}

/** A shared vector file from the repository's `proto/vectors/`, which the server's tests read too. */
fun protoVector(name: String): JsonObject = protoFile("vectors/$name")
