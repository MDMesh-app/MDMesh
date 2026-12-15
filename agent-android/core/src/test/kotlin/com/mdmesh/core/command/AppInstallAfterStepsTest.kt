package com.mdmesh.core.command

import com.mdmesh.core.command.handlers.AppInstallHandler
import com.mdmesh.core.install.InstallOutcome
import com.mdmesh.proto.CommandEnvelope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** The after-install steps (the app's permission rules, the kiosk guard) each run whatever the other does. */
class AppInstallAfterStepsTest {
    @Test fun `a step that throws never skips the next`() = runTest {
        val ran = mutableListOf<String>()
        AppInstallHandler.each(
            { ran += "rules:$it"; error("rules failed") },
            { ran += "guard:$it" },
        )("com.kiosk")
        assertEquals(listOf("rules:com.kiosk", "guard:com.kiosk"), ran)
    }

    private fun install(run: Boolean) = CommandEnvelope(
        commandId = "1", issuedAt = "2026-01-01T00:00:00Z", type = "app.install",
        payload = buildJsonObject {
            put("packageName", JsonPrimitive("com.new"))
            put("url", JsonPrimitive("https://example.invalid/a.apk"))
            put("runAfterInstall", JsonPrimitive(run))
        },
    )

    @Test fun `the app is started only after its after-install steps, even when they fail`() = runTest {
        for (fails in listOf(false, true)) {
            val ran = mutableListOf<String>()
            val handler = AppInstallHandler({ InstallOutcome.Success }, { ran += "launch:$it" }) {
                ran += "after:$it"
                if (fails) error("rules failed")
            }
            handler.handle(install(run = true))
            assertEquals("$fails", listOf("after:com.new", "launch:com.new"), ran)
        }
    }

    @Test fun `an install skipped, or not asked to run, starts nothing`() = runTest {
        val launched = mutableListOf<String>()
        AppInstallHandler({ InstallOutcome.Skipped("same version") }, { launched += it }).handle(install(run = true))
        AppInstallHandler({ InstallOutcome.Success }, { launched += it }).handle(install(run = false))
        assertEquals(emptyList<String>(), launched)
    }
}
