package com.mdmesh.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import com.mdmesh.agent.service.CheckInService
import com.mdmesh.agent.ui.DecodeLimits
import com.mdmesh.agent.ui.DialogSlot
import com.mdmesh.agent.ui.ExitPinDialog
import com.mdmesh.agent.ui.ExitPinUiState
import com.mdmesh.agent.ui.IconSize
import com.mdmesh.agent.ui.KioskAppLoader
import com.mdmesh.agent.ui.KioskBackdrop
import com.mdmesh.agent.ui.KioskExit
import com.mdmesh.agent.ui.KioskPalette
import com.mdmesh.agent.ui.KioskRenderer
import com.mdmesh.agent.ui.Placement
import com.mdmesh.agent.ui.KioskScreen
import com.mdmesh.agent.ui.MdmDialog
import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskBackgroundImageStore
import com.mdmesh.core.store.KioskStateStore
import com.mdmesh.core.sync.CheckInWorker
import com.mdmesh.core.telemetry.EventSink
import com.mdmesh.kiosk.CrashLoopGuard
import com.mdmesh.kiosk.Boot
import com.mdmesh.kiosk.ExitPinFormat
import com.mdmesh.kiosk.ExitPinGate
import com.mdmesh.kiosk.HoldStore
import com.mdmesh.kiosk.KioskController
import com.mdmesh.kiosk.KioskResult
import com.mdmesh.kiosk.KioskReturnPolicy
import com.mdmesh.kiosk.LockTask
import com.mdmesh.kiosk.OverlayAccess
import com.mdmesh.kiosk.OverlayHide
import com.mdmesh.proto.KioskApplyPayload
import com.mdmesh.proto.sameKioskAs
import com.mdmesh.proto.webKioskUrl
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import javax.inject.Inject

/**
 * MDMesh kiosk HOME. This is the device's persistent launcher (`CATEGORY_HOME`), repointed to
 * by [KioskController.claimHome] via `addPersistentPreferredActivity`. It renders the last-applied
 * [KioskApplyPayload] persisted in [KioskStateStore]:
 *
 *  - `mode == "single"` → launch + pin the single allowed app ([KioskApplyPayload.pinPackage]).
 *  - a website ([webKioskUrl], whatever the mode) → launch + pin it in [WebKioskActivity], as a single app.
 *  - `mode == "launcher"` → a themed grid of [KioskApplyPayload.allowedPackages].
 *  - no payload → an idle "managed device" screen (the agent is not in kiosk).
 *
 * Exit affordance is driven by [KioskApplyPayload.exitMode] (`gesture` 7-tap corner / `visible`
 * button / `remote` none) and gated by [KioskApplyPayload.password] through [ExitPinGate]: no PIN
 * means no on-device exit, and wrong PINs lock the exit for longer and longer.
 *
 * A [CrashLoopGuard] protects against a crashing pinned app bouncing back to HOME in a tight
 * loop: each return to HOME counts, and once the loop trips the launcher stops reopening the app
 * and holds on its own screen ([KioskReturnPolicy]). Kiosk stays on: only [doExit] (the admin
 * PIN) or the server ends it, because a user can close the app on purpose as often as it crashes.
 */
@AndroidEntryPoint
class KioskLauncherActivity : ComponentActivity() {

    /** Every on-device exit goes through [KioskApplier.exit], which also releases the kiosk's volume lock. */
    @Inject lateinit var applier: KioskApplier
    @Inject lateinit var events: EventSink
    @Inject lateinit var crashGuard: CrashLoopGuard
    @Inject lateinit var holdStore: HoldStore
    @Inject lateinit var backgroundImages: KioskBackgroundImageStore
    @Inject lateinit var pinGate: ExitPinGate
    @Inject lateinit var pendingInstalls: PendingInstalls

    /** Last applied non-null kiosk state, so [onResume] can recover a bounced single-app pin. */
    private var active: KioskApplyPayload? = null

    /**
     * In kiosk, hides other apps' overlays over this HOME (Android 12+), unless a kiosk app needs them. Followed while
     * started: the guard may lift its restriction after this read, which it blinds.
     */
    private val overlayHide by lazy {
        val access = OverlayAccess(this)
        OverlayHide(access, { onChange -> access.watch { pkg -> runOnUiThread { onChange(pkg) } } }) { hide ->
            // Never a reason to stop the kiosk HOME: the guard's restriction still holds if this is refused.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching { window.setHideOverlayWindows(hide) }
        }
    }

    /** The crash-loop hold is saved ([holdStore]), so it outlives this activity; it belongs to this boot. */
    private val returns by lazy {
        KioskReturnPolicy(crashGuard, holdStore, ::bootCount) { SystemClock.elapsedRealtime() }
    }

    /** The hold screen is showing (so its event is recorded once per hold). */
    private var holding = false

    /** Draws [KioskScreen]s; the activity decides which. */
    private lateinit var renderer: KioskRenderer
    private lateinit var apps: KioskAppLoader

    /** The kiosk's background image: fetched and decoded off Main, painted by the renderer behind every screen. */
    private lateinit var backdrop: KioskBackdrop

    /** [KioskBackdrop.busy], for tests that wait until the launcher is quiet. */
    @get:VisibleForTesting
    internal val backdropBusy: Boolean get() = ::backdrop.isInitialized && backdrop.busy

    /** The screen showing now. */
    private var screen: KioskScreen = KioskScreen.Idle

    /**
     * [KioskExitDialogs.identityOf] the kiosk the open (or restored, not yet reopened) "Exit isn't available" was
     * shown for; saved with it, so a recreation reopens it only on that kiosk.
     */
    private var unavailableFor: String? = null

    /** Loads the grid's apps or the splash's app name for the screen showing; replaced with it. */
    private var loading: Job? = null

    /** Exit PIN, Exit locked or Exit unavailable; reopened after a recreation, once the kiosk state is back. */
    private val dialogs = DialogSlot("exitDialog")

    /** Acts once per return to the front, whichever of onResume and the kiosk delivery comes first. */
    private val resumeGate = HomeResumeGate()

    /** This task started the lock task, so it is the lock's root. */
    private var lockedHere = false

    /** The display density the grid's icons were loaded for. */
    private var densityDpi = 0

    /** An allowed app installed, updated or removed while the grid shows: reload it (registered while started). */
    private val packageChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pkg = intent.data?.schemeSpecificPart ?: return
            val p = active ?: return
            val missing = (screen as? KioskScreen.Grid)?.missingApp
            val pinnedOnSplash =
                p.webKioskUrl() == null && p.mode == "single" && pkg == p.pinPackage && screen is KioskScreen.Splash
            val removed = intent.action == Intent.ACTION_PACKAGE_REMOVED
            when {
                // The single-app kiosk's missing app is back: the kiosk resumes with it.
                missing != null && pkg == missing && pinnedLaunchable(p) -> show(p)
                // The pinned app was updated (or reinstalled) while HOME showed its splash, its start may have failed
                // mid-update: open it again, uncounted. Removed for good: the grid says it isn't installed.
                pinnedOnSplash && !removed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ->
                    launchPinned(p)
                pinnedOnSplash && removed && !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false) -> showGrid(p)
                KioskAppLoader.affects(screen, pkg) -> showGrid(p)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dialogs.restore(savedInstanceState)
        unavailableFor = savedInstanceState?.getString(UNAVAILABLE_FOR_KEY)
        // A kiosk device boots straight into HOME (this); keep the command channel alive even if
        // the user never opens the status screen.
        ContextCompat.startForegroundService(this, Intent(this, CheckInService::class.java))
        apps = KioskAppLoader(this)
        densityDpi = resources.configuration.densityDpi
        renderer = KioskRenderer(this, Actions())
        backdrop = KioskBackdrop(lifecycleScope, backgroundImages, DecodeLimits.of(this)) { bitmap, info ->
            renderer.setBackdrop(bitmap, info)
        }
        render(KioskScreen.Idle)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                pendingInstalls.packages.collect { onPendingInstallsChanged() }
            }
        }
        // React to kiosk.enter/kiosk.exit live: those run in the check-in service, not here, so we
        // observe the persisted state and re-render (enter → grid/pin, exit → unpin + idle) without
        // waiting for the user to touch the screen.
        lifecycleScope.launch {
            // First settle an exit that a process death cut off, so a half-exited kiosk isn't applied as it is.
            // Guarded: a failing step must not crash HOME on every start (the entry then settles in kiosk).
            val finished = withContext(NonCancellable) {
                runCatching { applier.resumeInterruptedExit() }
                    .onFailure { Log.w(TAG, "settling an interrupted kiosk exit failed", it) }
                    .getOrDefault(false)
                    // Then the kiosk guard, before this HOME locks anything: armed for the kiosk saved now.
                    .also { runCatching { applier.reconcileGuard() }.onFailure { Log.w(TAG, "kiosk guard", it) } }
            }
            if (finished) CheckInWorker.scheduleAfterCurrent(applicationContext)
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // An image's equality leaves out its URL (it's the same image); a new URL must still get here, or
                // an image not yet downloaded is fetched from where the server no longer is.
                // The kiosk last written, or being entered (it locks here before it is saved): see KioskApplier.shown.
                applier.shown()
                    .distinctUntilChanged { a, b -> a == b && imageUrl(a) == imageUrl(b) }
                    .collect { p -> if (p == null || !leftForSetup()) applyState(p) }
            }
        }
    }

    /**
     * The kiosk waits for the setup wizard ([KioskApplier.armSetupWait]): unlocked, HOME released, and closed. Guarded
     * like the steps before it: on a storage error the kiosk locks as before, rather than HOME crash at every start.
     */
    private suspend fun leftForSetup(): Boolean = runCatching {
        applier.armSetupWait(unlock = { withContext(Dispatchers.Main) { stopLockTaskSafely() } })
            .also { if (it) finish() }
    }.getOrElse {
        if (it is CancellationException) throw it
        Log.w(TAG, "the setup wizard check failed: the kiosk locks", it)
        false
    }

    /**
     * The manifest's configChanges bring rotation, window size, font size, display size and dark mode here instead
     * of recreating the kiosk HOME (which drew the idle screen first, a visible flash, and replayed the saved kiosk,
     * reopening the pinned app). The screen is redrawn from its state in the new configuration; lock task, the
     * crash-loop count and an open Exit kiosk dialog carry on.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The open exit dialog is rebuilt too, so it takes the new colours and sizes.
        dialogs.onConfigurationChanged(newConfig) { tag, typed -> active?.let { reopenExitDialog(tag, it, typed) } }
        renderer.rebuild()
        // A new window size (rotation, split screen): the image is decoded again to cover it; the old one stays
        // until then.
        showBackdrop(active)
        // A display-size change: the grid's icons were decoded for the old density.
        if (newConfig.densityDpi != densityDpi) {
            densityDpi = newConfig.densityDpi
            active?.let { p -> if (screen is KioskScreen.Grid) showGrid(p) }
        }
    }

    override fun onStart() {
        // Before super: the collector restarts in super.onStart() and may deliver at once.
        resumeGate.onStart()
        super.onStart()
        overlayHide.start { overlayApps(active) }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        // Package broadcasts are protected (only the system sends them). Not exported on 33+, where a flag is
        // required; before 33 a plain registration, rather than ContextCompat's permission-guarded one.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageChanges, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(packageChanges, filter)
        }
    }

    /**
     * The launcher left the screen: screen off, the pinned or a grid app in front. A PIN prompt closes, typed PIN
     * and Show PIN with it, so nobody finds it half typed; not for a config change, which rebuilds it.
     */
    override fun onStop() {
        if (!isChangingConfigurations) dialogs.dismiss(KioskExitDialogs.PIN)
        unregisterReceiver(packageChanges)
        overlayHide.stop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        dialogs.save(outState)
        if (dialogs.savedTag() == KioskExitDialogs.UNAVAILABLE) {
            unavailableFor?.let { outState.putString(UNAVAILABLE_FOR_KEY, it) }
        }
    }

    override fun onDestroy() {
        dialogs.dismiss()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (resumeGate.onResume() == HomeResumeGate.Step.RETURN) onReturnedToFront()
    }

    /**
     * A single-app pin that returned us to HOME means the pinned app exited or crashed — re-pin
     * it (counting the bounce so a crash loop trips the guard). Enter/exit transitions are
     * handled by the flow collector, not here.
     */
    private fun onReturnedToFront() {
        val p = active ?: return
        if (p.mode != "single" && p.webKioskUrl() == null) return
        when {
            returns.held -> hold(p)
            // Not launchable: nothing was opened, so nothing closed or crashed. Not installed yet, it waits on the
            // splash; disabled or without a launcher entry, the grid says why (launchPinned).
            !pinnedLaunchable(p) -> launchPinned(p)
            // The app wasn't open (it was missing or on its way, and is here now): open it, without counting a return.
            (screen as? KioskScreen.Splash)?.installing != false -> launchPinned(p)
            else -> when (returns.onReturned()) {
                KioskReturnPolicy.Action.HOLD -> hold(p)
                KioskReturnPolicy.Action.REOPEN -> launchPinned(p)
            }
        }
    }

    /** [pkg] is installed, launchable or not. */
    private fun isInstalled(pkg: String): Boolean = runCatching { packageManager.getPackageInfo(pkg, 0) }.isSuccess

    /**
     * The single-app kiosk's app is installed and enabled (PackageManager has a launch intent for it); a website kiosk
     * always opens.
     */
    private fun pinnedLaunchable(p: KioskApplyPayload): Boolean =
        p.webKioskUrl() != null || drawn(p).pinPackage?.let(::launchIntentFor) != null

    /**
     * [p] as drawn and opened: the agent's own app is never shown or opened in its kiosk, as its status screen closes
     * there ([withoutApp]). Every same-kiosk check compares these; [active] keeps the kiosk as saved for the exit.
     */
    private fun drawn(p: KioskApplyPayload): KioskApplyPayload = p.withoutApp(packageName)

    /**
     * How [pkg] is opened: its launcher entry, else its Leanback (TV) entry. The kiosk configuration names no
     * explicit activity, so these are all there is to try.
     */
    private fun launchIntentFor(pkg: String): Intent? =
        packageManager.getLaunchIntentForPackage(pkg) ?: packageManager.getLeanbackLaunchIntentForPackage(pkg)

    private fun applyState(p: KioskApplyPayload?) {
        // Taken first, whatever is shown next: a dialog from before a recreation comes back on this state or never.
        val restored = dialogs.takeRestored()
        val previous = active
        active = p
        overlayHide.update(overlayApps(p))
        // Compared as drawn: a change that only adds or drops the agent's own app changes nothing on screen.
        val was = previous?.let(::drawn)
        val now = p?.let(::drawn)
        // On every kiosk state (each HomeResumeGate step, so a failed image is retried when HOME comes back): the
        // image only repaints the backdrop, it never reopens the pinned app or clears a hold.
        showBackdrop(p)
        // The kiosk an exit dialog was opened for is gone or replaced (a remote exit or re-entry, also one that
        // arrived while the launcher was stopped): close it rather than leave it on a kiosk it wasn't for.
        if (was != null && now?.sameKioskAs(was) != true) dialogs.dismiss()
        // Only the look changed (colours, icon size, image, fit, focal point): redrawn in place, below; the kiosk
        // itself is unchanged, so nothing is entered, pinned or opened again for it.
        val restyled = restyledOnly(was, now)
        when (resumeGate.onDelivery(KioskDelivery.of(was, now))) {
            HomeResumeGate.Step.IDLE -> {
                dialogs.dismiss()
                // The kiosk ended: a crash-loop hold ends with it, so a kiosk entered later starts afresh.
                returns.retry()
                holding = false
                stopLockTaskSafely()
                render(KioskScreen.Idle)
            }
            // The same kiosk again, because HOME came back to the front: keep the pin; the return is handled once,
            // here or in onResume, whichever came second.
            HomeResumeGate.Step.RETURN -> {
                startLockTaskSafely()
                onReturnedToFront()
            }
            HomeResumeGate.Step.NONE, HomeResumeGate.Step.WAIT -> if (p != null) startLockTaskSafely()
            HomeResumeGate.Step.APPLY -> {
                val kiosk = p ?: return
                // Pin first: a held device (a loop that tripped just before a reboot) is still in kiosk.
                startLockTaskSafely()
                val changed = was != null && now?.sameKioskAs(was) != true
                val held = returns.onApplied(changed) == KioskReturnPolicy.Action.HOLD
                val shown = if (held) hold(kiosk) else show(kiosk)
                KioskExitDialogs.reopenOn(shown, restored)?.let { reopenExitDialog(it, kiosk) }
            }
        }
        if (restyled && p != null) restyle(p)
    }

    private fun imageUrl(p: KioskApplyPayload?): String? = p?.theme?.backgroundImage?.url

    private fun restyledOnly(previous: KioskApplyPayload?, p: KioskApplyPayload?): Boolean =
        previous != null && p != null && p != previous && p.sameKioskAs(previous)

    /** The current screen again in [p]'s look; no app is opened and no hold is cleared. */
    private fun restyle(p: KioskApplyPayload) {
        when (val now = screen) {
            is KioskScreen.Hold -> render(KioskScreen.Hold(palette(p), exitFor(p)))
            is KioskScreen.Splash -> render(now.copy(palette = palette(p)))
            is KioskScreen.Grid -> showGrid(p)
            KioskScreen.Idle -> Unit
        }
    }

    /**
     * Reopen the exit dialog [tag] after a recreation (rotation no longer causes one, but a locale change or process
     * death still can) or a handled config change. Rebuilt from the current kiosk and [pinGate], never from saved
     * state: the PIN check and the lockout stay where they are ([ExitPinGate] persists them), an expired lockout isn't
     * shown, and a kiosk whose exit PIN was removed meanwhile gets no PIN prompt. [typed] is the PIN being typed when
     * an in-place rebuild (a config change) replaced the dialog; it only ever passes through memory.
     */
    private fun reopenExitDialog(tag: String, p: KioskApplyPayload, typed: CharSequence? = null) {
        when (tag) {
            KioskExitDialogs.PIN -> promptExit(p, typed)
            KioskExitDialogs.LOCKED -> pinGate.remainingLockMs(KioskExitDialogs.onDevicePin(p))?.let(::showExitLocked)
            // Only on the kiosk it was shown for: another kiosk entered before a recreation doesn't get it.
            KioskExitDialogs.UNAVAILABLE -> if (unavailableFor == KioskExitDialogs.identityOf(p)) showExitUnavailable(p)
        }
    }

    private fun show(p: KioskApplyPayload): LauncherScreen {
        holding = false
        val pinned = p.webKioskUrl() != null || p.mode == "single" && drawn(p).pinPackage != null
        return if (pinned) launchPinned(p) else showGrid(p)
    }

    /** Launch + show what the kiosk pins: its website, or its app (single mode). */
    private fun launchPinned(p: KioskApplyPayload): LauncherScreen =
        p.webKioskUrl()?.let { launchWebsite(p, it) } ?: launchPinnedApp(p)

    /** Launch + show the pinned app (single mode), with a themed splash behind it. */
    private fun launchPinnedApp(p: KioskApplyPayload): LauncherScreen {
        val pkg = drawn(p).pinPackage
        // Resolved here, not in the background: the app opens in the same step that decided to open it.
        val intent = pkg?.let(::launchIntentFor)
        if (pkg == null || intent == null) {
            // On its way: at enrollment the server sends the configuration before its apps, so the kiosk starts
            // first and waits on the splash while its app's install is pending; packageChanges opens it when it
            // lands. Missing, or installed but not launchable: the grid says so.
            val onItsWay = pkg != null && pkg in pendingInstalls && !isInstalled(pkg)
            return if (onItsWay) awaitPinned(p, checkNotNull(pkg)) else showGrid(p)
        }
        val splash = KioskScreen.Splash(palette(p), exitFor(p), pkg, apps.cachedLabel(pkg))
        render(splash)
        runCatching { startActivity(intent) }
        if (splash.appName == null) {
            load { apps.label(pkg)?.let { name -> if (screen == splash) render(splash.copy(appName = name)) } }
        }
        return LauncherScreen.PINNED_APP
    }

    /**
     * The pinned app's install started or ended: the splash waits for it, the grid says it's missing or can't be
     * opened ([launchPinned]). Installed and launchable, packageChanges or [onReturnedToFront] opens it.
     */
    private fun onPendingInstallsChanged() {
        val p = active ?: return
        val pkg = drawn(p).pinPackage?.takeIf { p.mode == "single" && p.webKioskUrl() == null } ?: return
        val pending = pkg in pendingInstalls
        val ended = (screen as? KioskScreen.Splash)?.installing == true && !pending && launchIntentFor(pkg) == null
        val missingButComing = pending && !isInstalled(pkg) && (screen as? KioskScreen.Grid)?.missingApp == pkg
        if (ended || missingButComing) launchPinned(p)
    }

    /** A website kiosk: the agent's own [WebKioskActivity] is its pinned app, with the splash behind it. */
    private fun launchWebsite(p: KioskApplyPayload, url: String): LauncherScreen {
        render(KioskScreen.Splash(palette(p), exitFor(p), packageName, Uri.parse(url).host))
        runCatching { startActivity(WebKioskActivity.intent(this, url)) }
        return LauncherScreen.PINNED_APP
    }

    /** The splash, while the pinned app [pkg] is not installed yet ([launchPinned]). */
    private fun awaitPinned(p: KioskApplyPayload, pkg: String): LauncherScreen {
        render(KioskScreen.Splash(palette(p), exitFor(p), pkg, apps.cachedLabel(pkg), installing = true))
        return LauncherScreen.PINNED_APP
    }

    /** The app grid: drawn at once (with the apps already loaded for this allowlist), then refreshed off Main. */
    private fun showGrid(p: KioskApplyPayload): LauncherScreen {
        val packages = drawn(p).allowedPackages.distinct()
        val known = (screen as? KioskScreen.Grid)?.takeIf { it.packages == packages }?.apps
        // Single-app kiosk whose app can't be opened: the grid says so (and its other apps stay usable).
        val missing = p.pinPackage?.takeIf { p.mode == "single" && !pinnedLaunchable(p) }
        val grid = KioskScreen.Grid(palette(p), exitFor(p), IconSize.of(p.theme.iconSize), packages, known, missing)
        render(grid)
        load {
            val loaded = apps.load(packages)
            val now = screen
            if (now is KioskScreen.Grid && now.packages == packages) render(now.copy(apps = loaded))
        }
        return LauncherScreen.GRID
    }

    /** The app closed too often: stay in kiosk on the hold screen, without reopening it. */
    private fun hold(p: KioskApplyPayload): LauncherScreen {
        if (!holding) events.record("kioskCrashLoop", "kiosk app closed repeatedly; kiosk stays on, app not reopened")
        holding = true
        render(KioskScreen.Hold(palette(p), exitFor(p)))
        return LauncherScreen.HOLD
    }

    private fun showBackdrop(p: KioskApplyPayload?) {
        val image = p?.theme?.backgroundImage ?: return backdrop.clear()
        val metrics = resources.displayMetrics
        renderer.placement = Placement.of(image)
        backdrop.want(image, maxOf(metrics.widthPixels, metrics.heightPixels), palette(p).background)
    }

    private fun render(next: KioskScreen) {
        if (next::class != screen::class) loading?.cancel()
        screen = next
        renderer.render(next)
    }

    private fun load(block: suspend () -> Unit) {
        loading?.cancel()
        loading = lifecycleScope.launch { block() }
    }

    private fun palette(p: KioskApplyPayload): KioskPalette =
        KioskPalette.of(KioskPalette.parse(p.theme.backgroundColor), KioskPalette.parse(p.theme.textColor))

    private fun exitFor(p: KioskApplyPayload): KioskExit =
        KioskExit.of(p.exitMode, KioskExitDialogs.onDevicePin(p) != null)

    /** What the launcher's views can do. The exit goes through [promptExit] and the PIN check, as always. */
    private inner class Actions : KioskRenderer.Actions {
        override fun openApp(packageName: String) {
            runCatching { launchIntentFor(packageName)?.let { startActivity(it) } }
        }

        override fun openAgain() {
            val p = active ?: return
            returns.retry()
            show(p)
        }

        override fun requestExit() {
            active?.let(::promptExit)
        }
    }

    /** Which boot this is: a saved crash-loop hold belongs to the boot it started in. */
    private fun bootCount(): Long = Boot.count(this)

    /** Locks this task as the kiosk, and closes the status screen's tasks, which must not stay behind a kiosk. */
    private fun startLockTaskSafely() {
        runCatching {
            if (!LockTask.on(this)) {
                startLockTask()
                lockedHere = true
            }
        }
        // Only once the kiosk has the screen (a refused start, or screen pinning, is no kiosk; Android 9+ sets it a
        // moment later, when AdminReceiver closes them), and under a lock this task started, so it is the lock's root:
        // removing the root task ends the lock, and an older agent's status screen could be one.
        if (lockedHere && StatusActivity.inKiosk(this)) StatusActivity.removeTasks(this)
    }

    /** The apps of [p] that may need overlays: all a kiosk lets run. */
    private fun overlayApps(p: KioskApplyPayload?) = p?.let { it.allowedPackages + listOfNotNull(it.pinPackage) }

    private fun stopLockTaskSafely() {
        lockedHere = false
        runCatching { if (LockTask.on(this)) stopLockTask() }
    }

    // --- Exit flow ---------------------------------------------------------------------------

    private fun promptExit(p: KioskApplyPayload, typed: CharSequence? = null) {
        // No on-device exit (no PIN, or exit mode "remote"; the affordance isn't shown either): kiosk then ends only
        // from the console. A prompt restored or rebuilt onto such a kiosk doesn't open either.
        val pin = KioskExitDialogs.onDevicePin(p) ?: return
        pinGate.remainingLockMs(pin)?.let { showExitLocked(it); return }
        // A number pad for a PIN of digits; a PIN saved before the digits-only rule keeps the full keyboard.
        val prompt = ExitPinDialog.create(this, typed, ExitPinFormat.numeric(pin), ::onPinEntered)
        // "N more wrong PINs lock the exit" comes from the gate's saved count, so a rebuilt or reopened prompt says
        // it too, not only the one the last wrong PIN was typed into.
        pinGate.attemptsLeft(pin)?.let { prompt.render(ExitPinUiState.triesLeft(it)) }
        dialogs.show(KioskExitDialogs.PIN, prompt.dialog)
    }

    /**
     * The one place a PIN is checked, and the only caller of [doExit]. It checks against the kiosk applied now, not
     * the one the prompt was opened for: a PIN changed or removed meanwhile, or an exit switched to "remote" (console
     * only), must not still open the exit. No on-device PIN: the gate answers Unavailable and counts no try.
     * [dialog] only shows the result: it closes on Open and Locked, and shows Wrong and Unavailable under the field.
     */
    private fun onPinEntered(entered: String, dialog: ExitPinDialog) {
        val kiosk = active
        val pin = KioskExitDialogs.onDevicePin(kiosk)
        val outcome = pinGate.attempt(entered, pin)
        dialog.render(ExitPinUiState.of(outcome))
        when (outcome) {
            // Open implies a PIN, so a kiosk: the exit is bound to it.
            ExitPinGate.Outcome.Open -> doExit(kiosk ?: return)
            is ExitPinGate.Outcome.Locked -> {
                if (outcome.started) reportLockout(outcome)
                showExitLocked(outcome.remainingMs)
            }
            // Shown in the dialog. Unavailable: the attempt couldn't be saved, so it wasn't checked (or the PIN was
            // removed meanwhile).
            is ExitPinGate.Outcome.Wrong, ExitPinGate.Outcome.Unavailable -> Unit
        }
    }

    /** Tell the server now, so administrators hear about it while it's happening (it emails them). */
    private fun reportLockout(lockout: ExitPinGate.Outcome.Locked) {
        events.record(
            "kioskPinLockout",
            "${lockout.failures} wrong exit PINs; exit locked for ${ExitPinGate.describe(lockout.remainingMs)}",
        )
        CheckInWorker.scheduleNow(applicationContext)
    }

    /**
     * "Exit locked, try again in N": N counts down while it is shown, and the dialog closes when the lockout ends (the
     * exit can be tried again) or, for a long lockout, after the PIN prompt's idle time, so it never stays over the
     * kiosk for good. Both from the gate's own clock, so a rebuilt or restored dialog says the same. It also closes
     * as soon as the lockout is gone for another reason: cleared from the console, or the kiosk's PIN changed.
     */
    private fun showExitLocked(remainingMs: Long) {
        fun message(ms: Long) = getString(R.string.kiosk_exit_locked_message, ExitPinGate.describe(ms))
        val spec = MdmDialog.Spec(
            title = getString(R.string.kiosk_exit_locked_title),
            message = message(remainingMs),
            confirm = getString(R.string.action_ok),
            icon = R.drawable.ic_v2_lock,
        )
        val dialog = MdmDialog.create(this, spec) { it.dismiss() }
        val closeAt = SystemClock.elapsedRealtime() + ExitPinDialog.idleTimeoutMs(this)
        dialog.everyWhileShown(LOCKED_TICK_MS) {
            val left = pinGate.remainingLockMs(KioskExitDialogs.onDevicePin(active))
            if (left == null || SystemClock.elapsedRealtime() >= closeAt) {
                dialog.dismiss()
            } else {
                dialog.updateMessage(message(left))
            }
        }
        dialogs.show(KioskExitDialogs.LOCKED, dialog)
    }

    /**
     * The right PIN, but the exit couldn't start (its journal entry couldn't be written: a full disk). The PIN prompt
     * has already closed, so this says why nothing happened. Like Exit locked, it closes after the PIN prompt's idle
     * time, so it never stays over the kiosk for good.
     */
    private fun showExitUnavailable(kiosk: KioskApplyPayload) {
        unavailableFor = KioskExitDialogs.identityOf(kiosk)
        val spec = MdmDialog.Spec(
            title = getString(R.string.kiosk_exit_title),
            message = getString(R.string.kiosk_exit_unavailable),
            confirm = getString(R.string.action_ok),
            icon = R.drawable.ic_v2_warning,
        )
        val dialog = MdmDialog.create(this, spec) { it.dismiss() }
        dialog.everyWhileShown(ExitPinDialog.idleTimeoutMs(this)) { dialog.dismiss() }
        dialogs.show(KioskExitDialogs.UNAVAILABLE, dialog)
    }

    /**
     * Exits [kiosk], the kiosk the PIN was checked against, and only it: the applier refuses inside its lock when
     * another kiosk was entered first (a `kiosk.enter` landing as the PIN was submitted), or when the exit's journal
     * entry can't be written (a full disk), and then nothing here changes either: lock task is left and the exit
     * recorded inside the applier's lock, only once the exit is going ahead, and only then does the launcher finish.
     * Refused for a full disk, the launcher says so ([showExitUnavailable]); refused for another kiosk, it says
     * nothing: that kiosk's delivery redraws the launcher.
     */
    private fun doExit(kiosk: KioskApplyPayload) {
        // Same exit as the remote kiosk.exit: releases the lock-task policy, the volume lock and the HOME claim,
        // then hands off to the OEM launcher. Forced: the admin PIN was entered, the user must get out.
        // NonCancellable: the launcher may be destroyed meanwhile (a recreate, the system); the exit still finishes,
        // or it would stop between its steps. A process death mid-exit is finished at the next start (ExitJournal).
        lifecycleScope.launch {
            // Null once the exit ran; otherwise why it was refused.
            val refused = withContext(NonCancellable) {
                var started = false
                // A storage error (the kiosk state unreadable, #220) is the exit's failure, never a crash of HOME.
                // Before its steps it is a refusal like any other; after them the exit is as far as it got, and the
                // next start settles the rest from the journal.
                val result = runCatching {
                    applier.exit(handBackHome = true, force = true, expected = kiosk) {
                        started = true
                        runCatching { if (isFinishing.not()) stopLockTask() }
                        // Lock task is already left: a failed log write must not throw out between the exit's steps
                        // (the next start would settle the half-exited kiosk back in kiosk). The exit goes on.
                        runCatching { events.record("kioskExit", "exited on-device") }
                            .onFailure { Log.w(TAG, "recording the on-device kiosk exit failed", it) }
                    }
                }.getOrElse {
                    if (it is CancellationException) throw it
                    Log.w(TAG, "on-device kiosk exit failed", it)
                    KioskResult.Failed(it.message ?: "kiosk exit failed")
                }
                // Refused before it started: still in this kiosk (or the one that replaced it), still pinned.
                if (!started) return@withContext result
                // The launcher has already left lock task; publish that state without waiting for the periodic
                // check-in.
                CheckInWorker.scheduleAfterCurrent(applicationContext)
                null
            }
            when {
                refused == null -> finish()
                // Superseded: the new kiosk's delivery redraws the launcher (and closes the prompt) as usual.
                refused == KioskResult.Failed(KioskApplier.EXIT_SUPERSEDED) -> Unit
                // Journal not writable (logged by the applier): the device stays in this kiosk, on this launcher. Said
                // only while that kiosk is still the one applied: a remote exit or another kiosk delivered before the
                // refusal got here means the message is about a kiosk that's gone (one delivered later closes it).
                else -> if (active?.sameKioskAs(kiosk) == true) showExitUnavailable(kiosk)
            }
        }
    }

    private companion object {
        const val TAG = "KioskLauncher"

        /** How often the "Exit locked" countdown is redrawn (its finest unit is a second). */
        const val LOCKED_TICK_MS = 1_000L

        /** Saved-state key of [unavailableFor]. */
        const val UNAVAILABLE_FOR_KEY = "exitUnavailableFor"
    }
}

/**
 * This kiosk without [pkg] (the agent's own app, which a configuration can list): not in the grid, not the app a
 * single-app kiosk opens. Opening it would only close it again, a tile that does nothing or a reopen loop.
 */
internal fun KioskApplyPayload.withoutApp(pkg: String): KioskApplyPayload =
    if (pkg !in allowedPackages && pinPackage != pkg) this
    else copy(allowedPackages = allowedPackages.filter { it != pkg }, pinPackage = pinPackage?.takeIf { it != pkg })
