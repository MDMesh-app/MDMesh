package com.mdmesh.core.kiosk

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
 * Hidden, not uninstalled: `DevicePolicyManager.setApplicationHidden(admin, pkg, false)` brings one back. Apps setup
 * can't do without are never hidden ([Device.essential]), nor the agent itself.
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
    interface Device {
        fun installed(pkg: String): Boolean

        /** Package to the reason setup can't do without it ([com.mdmesh.core.apps.EssentialPackages]). */
        fun essential(): Map<String, String>
        fun hide(pkg: String): Boolean
        fun isHidden(pkg: String): Boolean
        fun setupComplete(): Boolean
        fun restartWizard()

        /** Crash dialogs ([SetupQuiet]): held back, lifted now, or lifted if due. */
        fun holdDialogs()
        fun liftDialogs()
        fun resumeDialogs()
        fun log(message: String)
    }

    /**
     * Hides [packages] before it returns, then retries and restarts the wizard in [scope]. Apps not on this device (one
     * QR may serve several brands) and essential ones are left out first; with none left, nothing else happens: no
     * crash dialogs held back, no restart.
     */
    fun start(packages: List<String>, device: Device, scope: CoroutineScope) {
        val essential = device.essential()
        val (here, absent) = packages.partition(device::installed)
        val (kept, targets) = here.partition { it in essential }
        if (absent.isNotEmpty()) device.log("not on this device: $absent")
        if (kept.isNotEmpty()) device.log("not hidden, setup needs them: ${kept.map { "$it (${essential[it]})" }}")
        if (targets.isEmpty()) return
        device.holdDialogs() // before anything is hidden: the wizard may crash over a hidden app's pages
        val missed = hideAll(targets, device::hide)
        device.log("hid ${targets.size - missed.size} of ${targets.size} apps at enrollment")
        scope.launch { settle(targets, missed, device) }
    }

    /**
     * Retries what wasn't hidden while Device-Owner status lags, and restarts the wizard ([SetupWizardRestart]) while
     * something is hidden and setup hasn't completed. Crash dialogs are lifted at the end if nothing was hidden.
     */
    private suspend fun settle(targets: List<String>, missed: List<String>, device: Device) = coroutineScope {
        val retries = launch {
            var left = missed
            repeat(HIDE_RETRIES) {
                if (left.isEmpty()) return@launch
                delay(HIDE_RETRY_MS)
                device.holdDialogs()
                left = hideAll(left, device::hide)
            }
            if (left.isNotEmpty()) device.log("not hidden at enrollment (refused): $left")
        }
        for (wait in RESTART_DELAYS_MS) {
            delay(wait)
            val hidden = targets.any(device::isHidden)
            if (device.setupComplete() || !hidden && !retries.isActive) break
            if (hidden) device.restartWizard()
        }
        retries.join()
        if (targets.none(device::isHidden)) device.liftDialogs() else device.resumeDialogs()
    }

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
