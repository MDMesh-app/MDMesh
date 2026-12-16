package com.mdmesh.agent

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.mdmesh.agent.di.AgentModule
import com.mdmesh.core.config.ConfigApplier
import com.mdmesh.core.kiosk.AndroidKioskHomeSwitch
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.store.KioskStateStore
import com.mdmesh.core.store.SharedPrefsConfigStateStore
import com.mdmesh.core.sync.KioskGuardWorker
import com.mdmesh.kiosk.LockTaskKioskController
import com.mdmesh.policy.ResolvedToggles
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import java.io.File

/**
 * The disposable, offline Device Owner emulator (Wi-Fi and mobile data disabled) the kiosk tests run on, with the
 * agent's own kiosk path on it: the applier and configuration applier, wired as the app wires them, with no MDM
 * server. Assumptions skip anywhere else, and anywhere a kiosk or configuration is already set. Screenshots go to the
 * app's external files directory, named from [screens].
 */
abstract class OfflineKioskRig(private val screens: String) {
    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val context: Context get() = instrumentation.targetContext
    protected val ui get() = instrumentation.uiAutomation
    protected lateinit var store: KioskStateStore
    protected lateinit var applier: KioskApplier
    protected lateinit var config: SharedPrefsConfigStateStore
    protected lateinit var configApplier: ConfigApplier

    @Before
    fun setUpRig() = runBlocking {
        assumeTrue("Requires an Android emulator", Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        assumeTrue("Requires a disposable Device Owner emulator", dpm.isDeviceOwnerApp(context.packageName))
        store = AgentDataStores.stores(context).kioskStateStore()
        assumeTrue("Do not overwrite an existing kiosk", store.load() == null)
        config = SharedPrefsConfigStateStore(context)
        assumeTrue("Do not overwrite an existing configuration", config.load() == null && config.delivered == null)
        val network = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        assumeTrue("Disable emulator Wi-Fi and mobile data before this test", network.activeNetwork == null)
        awaitIdleDevice()
        val home = ComponentName(context.packageName, "com.mdmesh.agent.KioskHomeAlias")
        val controller = LockTaskKioskController(AgentModule.provideDpmHandle(context).writes)
        // Queues the net as the app's applier does: an entry replaces a net an earlier one left queued.
        applier = KioskApplier(
            controller, store, AndroidKioskHomeSwitch(context, home), home,
            queueNet = { KioskGuardWorker.queueNet(context) },
        ) { controller.isLocked(context) }
        configApplier = ConfigApplier({ ResolvedToggles(emptyMap()) }, applier, config, emptyList())
    }

    @After
    fun tearDownRig() = runBlocking {
        if (::configApplier.isInitialized) {
            applier.exit(force = true)
            config.delivered = null
            config.clear()
        }
    }

    protected fun openAgent() {
        context.startActivity(Intent(context, StatusActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    protected fun locked(): Boolean =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).lockTaskModeState ==
            ActivityManager.LOCK_TASK_MODE_LOCKED

    /** Runs [command] as the shell user and returns what it printed. */
    protected fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command))
            .use { it.readBytes().decodeToString() }

    /**
     * Waits until the CPU is mostly idle. For a minute or two after boot, apps starting up stall SystemUI enough that
     * a swipe it should act on does nothing, and the tests would read that as Android's doing.
     */
    private fun awaitIdleDevice() {
        val start = SystemClock.elapsedRealtime()
        var idle = cpuIdle()
        while (idle < IDLE_SHARE) {
            val waited = SystemClock.elapsedRealtime() - start
            check(waited < SETTLE_MS) { "Still busy after boot: ${(idle * 100).toInt()}% idle" }
            idle = cpuIdle()
        }
        Log.i(TAG, "CPU ${(idle * 100).toInt()}% idle after ${SystemClock.elapsedRealtime() - start} ms")
    }

    /** The share of CPU time spent idle over one second, from the first line of /proc/stat. */
    private fun cpuIdle(): Float {
        fun ticks() = shell("head -1 /proc/stat").trim().split(Regex("\\s+")).drop(1).map { it.toLong() }
        val before = ticks()
        SystemClock.sleep(IDLE_WINDOW_MS)
        val spent = ticks().zip(before) { now, then -> now - then }
        return (spent[IDLE] + spent[IOWAIT]).toFloat() / spent.sum()
    }

    protected fun captureScreen(name: String) {
        // Accessibility nodes can appear before the activity transition has finished drawing.
        ui.waitForIdle(SCREEN_IDLE_MS, TIMEOUT_MS)
        File(context.getExternalFilesDir(null), name).outputStream().use {
            requireNotNull(ui.takeScreenshot()).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    protected fun findNode(
        root: AccessibilityNodeInfo?,
        matches: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (root == null || matches(root)) return root
        return (0 until root.childCount).firstNotNullOfOrNull { findNode(root.getChild(it), matches) }
    }

    protected suspend fun awaitCondition(explain: () -> String = { "" }, condition: suspend () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        captureScreen("$screens-failure.png")
        error("Timed out waiting for kiosk UI/state${explain()}")
    }

    protected companion object {
        const val TIMEOUT_MS = 15_000L
        const val POLL_MS = 100L
        const val SCREEN_IDLE_MS = 500L
        const val TAG = "OfflineKioskRig"
        const val SETTLE_MS = 300_000L
        const val IDLE_WINDOW_MS = 1_000L
        const val IDLE_SHARE = 0.8f
        const val IDLE = 3 // /proc/stat cpu columns: user nice system idle iowait ...
        const val IOWAIT = 4
    }
}
