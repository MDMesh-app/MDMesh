package com.mdmesh.core.kiosk

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EnrollmentHiddenAppsTest {
    private val own = "com.mdmesh.agent"

    @Test fun `the QR's list is read in order, without blanks, duplicates or malformed names`() {
        val extra = " com.tblenovo.setup, ,com.aura.oobe.lenovo,com.tblenovo.setup,not a package,x"
        assertEquals(listOf("com.tblenovo.setup", "com.aura.oobe.lenovo"), EnrollmentHiddenApps.parse(extra, own))
    }

    @Test fun `no list, or an empty one, hides nothing`() {
        assertEquals(emptyList<String>(), EnrollmentHiddenApps.parse(null, own))
        assertEquals(emptyList<String>(), EnrollmentHiddenApps.parse("", own))
    }

    @Test fun `the agent never hides itself`() {
        assertEquals(listOf("com.a.b"), EnrollmentHiddenApps.parse("com.mdmesh.agent,com.a.b", own))
    }

    @Test fun `every app is tried, and those not hidden are returned`() {
        val tried = mutableListOf<String>()
        val missed = EnrollmentHiddenApps.hideAll(listOf("com.a.hidden", "com.b.missing", "com.c.throws")) { p ->
            tried += p
            if (p == "com.c.throws") throw SecurityException("not device owner yet")
            p == "com.a.hidden"
        }
        assertEquals(listOf("com.a.hidden", "com.b.missing", "com.c.throws"), tried)
        assertEquals(listOf("com.b.missing", "com.c.throws"), missed)
    }
}

/** The order of the hide at enrollment: [EnrollmentHiddenApps.start] on a fake device, in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class EnrollmentHideOrderTest {
    private class FakeDevice(
        val installed: Set<String>,
        val essential: Map<String, String> = emptyMap(),
        var hideable: Set<String> = installed,
    ) : EnrollmentHiddenApps.Device {
        val hidden = mutableSetOf<String>()
        val calls = mutableListOf<String>()
        val reports = mutableListOf<String>()
        var asked: List<String>? = null
        var restarts = 0
        var due = false
        var dialogs = "shown"

        /** Launchers whose record can't be saved: the save of the list fails. */
        var unsaved = emptyList<String>()

        /** The process dies during this restart: after it is done, before anything that follows. */
        var dieAtRestart = 0

        override fun installed(pkg: String) = pkg in installed
        override fun essential(requested: List<String>) = essential.also { asked = requested }
        override fun hide(pkg: String): Boolean {
            calls += "hide $pkg"
            if (pkg in hideable) hidden += pkg
            return pkg in hidden
        }
        override fun rememberLaunchers(targets: List<String>): List<String> {
            calls += "remember $targets"
            return targets.filter { it in unsaved }
        }
        override fun isHidden(pkg: String) = pkg in hidden
        override fun due() = due
        override fun restartWizard() {
            if (++restarts == dieAtRestart) throw CancellationException("process death")
        }
        override fun holdDialogs() {
            if (dialogs == "shown") calls += "hold"
            dialogs = "held"
        }
        override fun liftDialogs() { dialogs = "shown" }
        override fun resumeDialogs() { if (due) dialogs = "shown" }
        override fun log(message: String) = Unit
        override fun report(detail: String) { reports += detail }
    }

    /** On disk: it outlives a process death, unlike the coroutines. */
    private class DiskProgress : EnrollmentHiddenApps.Progress {
        var state: Pair<List<String>, Int>? = null
        override fun load() = state
        override fun save(targets: List<String>, restarts: Int) { state = targets to restarts }
        override fun clear() { state = null }
    }

    private val lenovo = listOf("com.tblenovo.setup", "com.aura.oobe.lenovo")
    private val progress = DiskProgress()

    @Test fun `apps this device doesn't have, so no crash dialogs held back, no restart`() = runTest {
        val samsung = FakeDevice(installed = setOf("com.sec.android.app.SecSetupWizard"))
        EnrollmentHiddenApps.start(lenovo, samsung, progress, this)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), samsung.calls)
        assertEquals(0, samsung.restarts)
    }

    @Test fun `apps setup needs are never hidden, and the server is told why`() = runTest {
        val device = FakeDevice(setOf("com.android.settings"), essential = mapOf("com.android.settings" to "Settings"))
        EnrollmentHiddenApps.start(listOf("com.android.settings", "com.absent.app"), device, progress, this)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), device.calls)
        assertEquals(0, device.restarts)
        assertEquals("asked about the apps on this device", listOf("com.android.settings"), device.asked)
        assertEquals(listOf("com.android.settings: Settings"), device.reports)
    }

    @Test fun `crash dialogs held back, then the hide, the wizard restarted until setup completes`() = runTest {
        val device = FakeDevice(installed = setOf("com.tblenovo.setup"))
        EnrollmentHiddenApps.start(lenovo, device, progress, this)
        assertEquals(
            "launchers saved, then hidden before it returns",
            listOf("remember [com.tblenovo.setup]", "hold", "hide com.tblenovo.setup"),
            device.calls,
        )
        advanceTimeBy(5_001)
        assertEquals(1, device.restarts)
        device.due = true
        advanceUntilIdle()
        assertEquals(1, device.restarts)
        assertEquals("shown", device.dialogs)
        assertNull("nothing left to resume", progress.state)
    }

    @Test fun `a launcher whose record can't be saved isn't hidden, and the server is told why`() = runTest {
        val device = FakeDevice(installed = lenovo.toSet())
        device.unsaved = listOf("com.aura.oobe.lenovo")
        EnrollmentHiddenApps.start(lenovo, device, progress, this)
        device.due = true
        advanceUntilIdle()
        assertEquals(setOf("com.tblenovo.setup"), device.hidden)
        assertEquals(
            listOf("com.aura.oobe.lenovo: a launcher, and the agent couldn't save it to show again"),
            device.reports,
        )
    }

    @Test fun `nothing hidden after the retries, so no restart, and crash dialogs shown again`() = runTest {
        val device = FakeDevice(installed = setOf("com.tblenovo.setup"), hideable = emptySet())
        EnrollmentHiddenApps.start(lenovo, device, progress, this)
        advanceUntilIdle()
        assertEquals(0, device.restarts)
        assertEquals(11, device.calls.count { it == "hide com.tblenovo.setup" })
        assertEquals("shown", device.dialogs)
        assertEquals(listOf("com.tblenovo.setup: Android didn't hide it"), device.reports)
    }

    @Test fun `setup completes before Android hid the app, and the server is still told`() = runTest {
        val device = FakeDevice(installed = setOf("com.tblenovo.setup"), hideable = emptySet())
        EnrollmentHiddenApps.start(lenovo, device, progress, this)
        advanceTimeBy(1_500)
        device.due = true
        advanceUntilIdle()
        assertEquals(listOf("com.tblenovo.setup: Android didn't hide it"), device.reports)
    }

    @Test fun `hidden on a retry once Device Owner, and the wizard is restarted then`() = runTest {
        val device = FakeDevice(installed = setOf("com.tblenovo.setup"), hideable = emptySet())
        EnrollmentHiddenApps.start(lenovo, device, progress, this)
        advanceTimeBy(6_500)
        assertEquals("nothing hidden yet at 5 s", 0, device.restarts)
        device.hideable = setOf("com.tblenovo.setup")
        advanceUntilIdle()
        assertEquals(2, device.restarts)
        assertEquals("held", device.dialogs)
    }

    @Test fun `a process death after the hide, before any restart, still gets all three restarts`() = runTest {
        val device = FakeDevice(installed = setOf("com.tblenovo.setup"))
        val process = CoroutineScope(coroutineContext + Job())
        EnrollmentHiddenApps.start(lenovo, device, progress, process)
        process.cancel()
        runCurrent() // the dead process's coroutines are gone
        EnrollmentHiddenApps.resume(device, progress, this)
        advanceUntilIdle()
        assertEquals(3, device.restarts)
        assertNull(progress.state)
    }

    @Test fun `a process death mid-sequence resumes with the restarts left, none twice`() = runTest {
        val device = FakeDevice(installed = setOf("com.tblenovo.setup")).apply { dieAtRestart = 1 }
        EnrollmentHiddenApps.start(lenovo, device, progress, this)
        advanceUntilIdle()
        assertEquals(1, device.restarts)
        EnrollmentHiddenApps.resume(device, progress, this)
        advanceUntilIdle()
        assertEquals(3, device.restarts)
    }

    @Test fun `a process death after the last restart only finishes up`() = runTest {
        val device = FakeDevice(installed = setOf("com.tblenovo.setup")).apply { dieAtRestart = 3 }
        EnrollmentHiddenApps.start(lenovo, device, progress, this)
        advanceUntilIdle()
        EnrollmentHiddenApps.resume(device, progress, this)
        advanceUntilIdle()
        assertEquals(3, device.restarts)
        assertNull(progress.state)
    }

    @Test fun `resumed after the cap, no restart and crash dialogs shown again`() = runTest {
        val device = FakeDevice(installed = setOf("com.tblenovo.setup"))
        val process = CoroutineScope(coroutineContext + Job())
        EnrollmentHiddenApps.start(lenovo, device, progress, process)
        process.cancel()
        runCurrent() // the dead process's coroutines are gone
        device.due = true
        EnrollmentHiddenApps.resume(device, progress, this)
        advanceUntilIdle()
        assertEquals(0, device.restarts)
        assertEquals("shown", device.dialogs)
        assertNull(progress.state)
    }

    @Test fun `a resume at process start while enrollment's own sequence runs adds no second one`() = runTest {
        val device = FakeDevice(installed = setOf("com.tblenovo.setup"))
        EnrollmentHiddenApps.start(lenovo, device, progress, this)
        EnrollmentHiddenApps.resume(device, progress, this)
        advanceUntilIdle()
        assertEquals(3, device.restarts)
    }
}
