package com.mdmesh.core.kiosk

import android.content.SharedPreferences
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * System apps an enrollment QR asks the agent to hide: admin extra [EXTRA], package names separated by commas.
 *
 * Hidden in `ADMIN_POLICY_COMPLIANCE`, before the setup wizard goes on to the pages they add. An OEM's setup
 * extension (on a Lenovo tablet, `com.tblenovo.setup`: navigation mode and a "setup complete" page) or a post-setup
 * app promoter then never shows, on a device nobody should have to tap through. The wizard finishes on its own and
 * records setup as complete, so nothing comes back after a reboot ([UserSetup]).
 *
 * Hidden, not uninstalled, and only a factory reset brings them back, except a launcher when no other is left after
 * setup ([HomeRecovery]). Apps setup can't do without are never hidden ([Device.essential]), nor the agent itself.
 */
object EnrollmentHiddenApps {
    /** The admin-extras key: comma-separated package names, since a QR's extras bundle carries no arrays. */
    const val EXTRA = "com.mdmesh.HIDE_PACKAGES"

    private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    /** The package names in [extra], in order, without blanks, duplicates, malformed names or [ownPackage]. */
    fun parse(extra: String?, ownPackage: String): List<String> =
        extra.orEmpty().split(',').map(String::trim)
            .filter { it.matches(PACKAGE_NAME) && it != ownPackage }
            .distinct()

    /**
     * Hides each of [packages] with [hide], which returns whether the package is hidden afterwards.
     * @return those not hidden: not installed, refused, or [hide] threw (e.g. not yet Device Owner).
     */
    fun hideAll(packages: List<String>, hide: (String) -> Boolean): List<String> =
        packages.filterNot { runCatching { hide(it) }.getOrDefault(false) }

    /** What hiding needs from the device; a fake in tests. */
    @Suppress("TooManyFunctions") // one function per device call the hide makes: the seam its tests fake
    interface Device {
        fun installed(pkg: String): Boolean

        /** Package to the reason setup can't do without it, when hiding [requested] (`EssentialPackages`). */
        fun essential(requested: List<String>): Map<String, String>
        fun hide(pkg: String): Boolean

        /** Saves which of [targets] are launchers, before any is hidden ([HomeRecovery]); returns those it couldn't. */
        fun rememberLaunchers(targets: List<String>): List<String>
        fun isHidden(pkg: String): Boolean

        /** Setup completed, or the hold's cap passed ([SetupQuiet.due]): no more retries or restarts. */
        fun due(): Boolean
        fun restartWizard()

        /** Crash dialogs ([SetupQuiet]): held back, lifted now, or lifted if due. */
        fun holdDialogs()
        fun liftDialogs()
        fun resumeDialogs()
        fun log(message: String)

        /** Apps the QR named that stay visible, with why: logged, and sent as an `appsNotHidden` event. */
        fun report(detail: String)
    }

    /** Where the restart sequence is, kept on disk so it resumes after a process death; a fake in tests. */
    interface Progress {
        /** The apps hidden and the restarts done, or null with no sequence running. */
        fun load(): Pair<List<String>, Int>?
        fun save(targets: List<String>, restarts: Int)
        fun clear()
    }

    class PrefsProgress(private val prefs: SharedPreferences) : Progress {
        override fun load() = prefs.getString(TARGETS, null)?.let { it.split(',') to prefs.getInt(RESTARTS, 0) }
        override fun save(targets: List<String>, restarts: Int) {
            prefs.edit().putString(TARGETS, targets.joinToString(",")).putInt(RESTARTS, restarts).commit()
        }
        override fun clear() {
            prefs.edit().clear().commit()
        }

        companion object {
            const val PREFS = "enrollment_hide"
            private const val TARGETS = "targets"
            private const val RESTARTS = "restarts"
        }
    }

    /**
     * Hides [packages] before it returns, then retries and restarts the wizard in [scope]. Apps not on this device (one
     * QR may serve several brands) and essential ones are left out first; with none left, nothing else happens: no
     * crash dialogs held back, no restart.
     */
    fun start(packages: List<String>, device: Device, progress: Progress, scope: CoroutineScope) {
        val (here, absent) = packages.partition(device::installed)
        val essential = device.essential(here)
        val (kept, wanted) = here.partition { it in essential }
        // A launcher hidden with no record of it can't be shown again (HomeRecovery), so it isn't hidden.
        val unsaved = if (wanted.isEmpty()) emptyList() else device.rememberLaunchers(wanted)
        val targets = wanted - unsaved.toSet()
        if (absent.isNotEmpty()) device.log("not on this device: $absent")
        val reasons = kept.map { "$it: ${essential[it]}" } + unsaved.map { "$it: $UNSAVED" }
        if (reasons.isNotEmpty()) device.report(reasons.joinToString("; "))
        if (targets.isEmpty()) return
        device.holdDialogs() // before anything is hidden: the wizard may crash over a hidden app's pages
        val missed = hideAll(targets, device::hide)
        device.log("hid ${targets.size - missed.size} of ${targets.size} apps at enrollment")
        progress.save(targets, 0)
        launchSettle(targets, 0, device, progress, scope)
    }

    /** At process start: goes on with a sequence a process death cut short, from the restart it had reached. */
    fun resume(device: Device, progress: Progress, scope: CoroutineScope) {
        val (targets, restarts) = progress.load() ?: return
        device.log("resuming the enrollment hide after restart $restarts")
        launchSettle(targets, restarts, device, progress, scope)
    }

    /** One sequence at a time in this process: [resume] at process start may find the state [start] just saved. */
    private val settling = AtomicBoolean(false)

    private fun launchSettle(
        targets: List<String>,
        done: Int,
        device: Device,
        progress: Progress,
        scope: CoroutineScope,
    ) {
        if (!settling.compareAndSet(false, true)) return
        scope.launch { settle(targets, done, device, progress) }.invokeOnCompletion { settling.set(false) }
    }

    /**
     * Retries what wasn't hidden while Device-Owner status lags, and restarts the wizard ([SetupWizardRestart]) while
     * something is hidden and the hold isn't [Device.due], from restart [done]. Each restart is counted in [progress]
     * before it runs, so none runs twice. Crash dialogs are lifted at the end if nothing was hidden. Every step is safe
     * to run again after a process death.
     */
    private suspend fun settle(targets: List<String>, done: Int, device: Device, progress: Progress) = coroutineScope {
        val retries = launch {
            var left = targets.filterNot(device::isHidden)
            var tries = 0 // stopped by the retries running out or by the hold being due: what is left is reported
            while (left.isNotEmpty() && !device.due() && tries++ < HIDE_RETRIES) {
                delay(HIDE_RETRY_MS)
                device.holdDialogs()
                left = hideAll(left, device::hide)
            }
            if (left.isNotEmpty()) device.report(left.joinToString("; ") { "$it: Android didn't hide it" })
        }
        for ((i, wait) in RESTART_DELAYS_MS.withIndex().drop(done)) {
            if (!device.due()) delay(wait)
            val hidden = targets.any(device::isHidden)
            if (device.due() || !hidden && !retries.isActive) break
            if (hidden) {
                progress.save(targets, i + 1)
                device.restartWizard()
            }
        }
        retries.join()
        if (targets.none(device::isHidden)) device.liftDialogs() else device.resumeDialogs()
        progress.clear()
    }

    private const val UNSAVED = "a launcher, and the agent couldn't save it to show again"
    private const val HIDE_RETRIES = 10
    private const val HIDE_RETRY_MS = 1_000L

    /**
     * The first restart after the wizard's post-enrollment Google check-in (about 3.5 s after `ADMIN_POLICY_COMPLIANCE`
     * on the Lenovo), then twice more should setup still not be complete.
     */
    private const val FIRST_RESTART_MS = 5_000L
    private const val NEXT_RESTART_MS = 15_000L
    private val RESTART_DELAYS_MS = listOf(FIRST_RESTART_MS, NEXT_RESTART_MS, NEXT_RESTART_MS)
}
