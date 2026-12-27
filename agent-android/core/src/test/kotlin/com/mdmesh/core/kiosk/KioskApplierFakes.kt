package com.mdmesh.core.kiosk

import android.content.ComponentName
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.core.store.KioskStateStore
import com.mdmesh.kiosk.KioskController
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.proto.KioskApplyPayload
import kotlinx.coroutines.CompletableDeferred

// The KioskApplier tests' fakes: a controller that records every call, HOME, a journal and a store that can be held.

internal class FakeController(
    private var enterResult: KioskResult,
    var exitResult: KioskResult = KioskResult.Ok,
    var volumeResult: KioskResult = KioskResult.Ok,
) : KioskController {
    var entered: List<String>? = null; var exited = false
    /** Every enter call's allowlist, in order; [failFor] makes an enter with that allowlist fail. */
    val enters = mutableListOf<List<String>>()
    var failFor: List<String>? = null
    /** Every setVolumeLocked call, in order. */
    val volume = mutableListOf<Boolean>()
    /** Every setSafeModeBlocked call, in order. */
    val safeMode = mutableListOf<Boolean>()
    var safeModeResult: KioskResult = KioskResult.Ok
    override fun setSafeModeBlocked(blocked: Boolean): KioskResult { safeMode += blocked; return safeModeResult }
    /** Every setStatusBarDisabled call, in order. */
    val statusBar = mutableListOf<Boolean>()
    var statusBarResult: KioskResult = KioskResult.Ok
    var onStatusBar: (Boolean) -> Unit = {}
    override fun setStatusBarDisabled(disabled: Boolean): KioskResult {
        onStatusBar(disabled)
        statusBar += disabled
        return statusBarResult
    }
    /** Every enter call's lock-task feature flags, in order. */
    val featureFlags = mutableListOf<Int>()
    /** Runs before an enter takes effect: a test throws [ProcessDeath] from it to cut the process off there. */
    var beforeEnter: (List<String>) -> Unit = {}
    override fun enter(homeComponent: ComponentName, allowedPackages: List<String>, features: Int): KioskResult {
        beforeEnter(allowedPackages)
        entered = allowedPackages; enters += allowedPackages; featureFlags += features
        allowlist = allowedPackages + "com.mdmesh.agent"
        return if (allowedPackages == failFor) KioskResult.Failed("dpm") else enterResult
    }
    /** Every HOME claim, in order; [onClaim] runs first (a test logs the order of calls, or cuts the process off). */
    val claims = mutableListOf<ComponentName>()
    var onClaim: () -> Unit = {}
    var claimResult: KioskResult = KioskResult.Ok
    override fun claimHome(homeComponent: ComponentName): KioskResult {
        onClaim()
        claims += homeComponent
        return claimResult
    }
    /** The lock-task allowlist now: an enter sets it, an exit empties it unless [exitKeepsAllowlist] (it failed). */
    var allowlist: List<String> = emptyList()
    var exitKeepsAllowlist = false
    /** Runs at each exit, before it takes effect: a test logs the order of calls with it. */
    var onExit: () -> Unit = {}
    override fun exit(): KioskResult {
        onExit()
        exited = true
        if (!exitKeepsAllowlist) allowlist = emptyList()
        return exitResult
    }
    override fun setVolumeLocked(locked: Boolean): KioskResult { volume += locked; return volumeResult }
    override fun isLocked(context: android.content.Context): Boolean = false
    /** The allowlist can't be read now (a DPM call that throws). */
    var allowlistUnreadable = false
    override fun allowedPackages(): List<String>? = if (allowlistUnreadable) null else allowlist
}

internal class FakeHome : KioskHomeSwitch {
    val log = mutableListOf<String>()
    override fun setClaimEnabled(enabled: Boolean) { log += "claim:$enabled" }
    /** Runs as the launcher is shown: a test makes lock task start here, as the system does for a fresh start. */
    var onLauncher: () -> Unit = {}
    override fun showLauncher() { log += "launcher"; onLauncher() }
    override fun showOemHome() { log += "oem" }
    override fun relaunchCleared(pkg: String) { log += "cleared:$pkg" }
    /** Whether HOME is ours (enabled and claimed): a test sets it, as a device would answer. */
    var owns = false
    override fun ownsHome() = owns
}

internal class MemJournal : ExitJournal {
    var saved: ExitJournal.Pending? = null
    override fun pending() = saved
    override fun begin(p: ExitJournal.Pending): Boolean { saved = p; return true }
    override fun end(): Boolean { saved = null; return true }
}

/** Delegates to [InMemoryKioskStateStore]; the first load() reads, then holds that value until [gate] completes. */
internal class GatedFirstLoadStore(
    private val inner: KioskStateStore = InMemoryKioskStateStore(),
) : KioskStateStore by inner {
    val gate = CompletableDeferred<Unit>()
    private var loads = 0
    override suspend fun load(): KioskApplyPayload? {
        val v = inner.load()
        if (loads++ == 0) gate.await()
        return v
    }
}
