package com.mdmesh.agent.policy

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_HOME
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_NONE
import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
import android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
import android.content.Context
import android.os.Build
import android.os.UserManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mdmesh.agent.admin.AdminReceiver
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Does each getter the DPM write gate (`DpmWrites`) reads give back exactly what its setter wrote, on this API level?
 * The gate skips a write only on the levels where it does (`DpmWrites.VERIFIED_LEVELS`). Every row is logged under
 * [TAG]; a test fails listing the rows that didn't read back as expected. Two known misreads are expected per level,
 * and neither makes the gate skip a write it needed (see `DpmWrites`):
 * - Android 14 reads our camera block as false ([cameraRead]);
 * - from Android 14, features NONE with an empty allowlist read GLOBAL_ACTIONS ([featuresRead]).
 *
 * Manual only, like the other instrumented tests: it changes device policy, so it runs only on a disposable Device
 * Owner emulator (`adb shell dpm set-device-owner <pkg>/com.mdmesh.agent.admin.AdminReceiver`) and is skipped
 * elsewhere. The reboot pair runs only with `-e rebootPhase write`, then a 60 s wait and `adb reboot`, then
 * `-e rebootPhase check`; it leaves the defaults. Without the wait, 33 and 34 can lose a grant state written just
 * before the reboot.
 */
@RunWith(AndroidJUnit4::class)
class DpmReadBackTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val users = context.getSystemService(UserManager::class.java)
    private val admin = AdminReceiver.componentName(context)
    private val testPackage = InstrumentationRegistry.getInstrumentation().context.packageName
    private val rebootPhase = InstrumentationRegistry.getArguments().getString("rebootPhase")
    private val misses = mutableListOf<String>()

    /**
     * One gated setting: [held] is a value other than a fresh device's, [default] is a fresh device's. [ours] reads our
     * admin's value, expected to be [reads] of what was written; [any], where the framework has one, reads the value
     * in force from every source, expected to be what was written. [acrossReboot] puts it in the reboot pair.
     * [reads] is the identity unless set.
     */
    private inner class Probe<T>(
        val name: String,
        val held: T,
        val default: T,
        val ours: () -> T,
        val any: (() -> T)? = null,
        val write: (T) -> Unit,
    ) {
        var acrossReboot = true
        var reads: (T) -> T = { it }

        /** Writes each value, then the same value again (the write the gate skips), then puts the original back. */
        fun readBackEach() {
            val original = runCatching(ours).getOrElse { return threw("read original", "-", it) }
            try {
                listOf(held, held, default, default).forEachIndexed { i, v ->
                    step(if (i % 2 == 0) "set" else "set again (no-op)", v)
                }
            } finally {
                runCatching { write(original) }.onFailure { threw("restore", original, it) }
            }
        }

        fun holdWrite() = step("hold before reboot", held)

        fun readHeld() = read("after reboot", held)

        fun writeDefault() = step("default after reboot", default)

        fun step(step: String, value: T) {
            runCatching { write(value) }.onFailure { return threw(step, value, it) }
            read(step, value)
        }

        fun read(step: String, written: T) {
            val expected = reads(written)
            val o = runCatching(ours)
            val a = any?.let { runCatching(it) }
            val ok = o.getOrNull() == expected && (a == null || a.getOrNull() == written)
            val found = "ours ${o.show()} | any ${a?.show() ?: "n/a"}"
            log("$name | $step | expect $expected, any $written | $found | ${if (ok) "match" else "MISMATCH"}", ok)
        }

        fun threw(step: String, value: Any?, e: Throwable) =
            log("$name | $step | wrote $value | THREW ${e.javaClass.simpleName}: ${e.message}", false)
    }

    @Before fun disposableDeviceOwnerEmulator() {
        assumeTrue("Requires an Android emulator", Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        assumeTrue("Requires a disposable Device Owner emulator", dpm.isDeviceOwnerApp(admin.packageName))
    }

    /** Skipped in a reboot phase: it would undo the held values, whatever order JUnit picks. */
    @Test fun everyGatedGetterReadsBackWhatItsSetterWrote() {
        assumeTrue("runs without -e rebootPhase", rebootPhase == null)
        probes().forEach { it.readBackEach() }
        exitOrder()
        assertNoMisses()
    }

    /** Phase one of two: holds every value, for [rebootHoldCheck] to read after a reboot. */
    @Test fun rebootHoldWrite() {
        assumeTrue("needs -e rebootPhase write", rebootPhase == "write")
        probes().filter { it.acrossReboot }.forEach { it.holdWrite() }
        assertNoMisses()
    }

    /**
     * Phase two: reads every held value after the reboot, then writes the defaults back. All reads come first: from
     * Android 14 an empty allowlist removes the lock-task policy, features included.
     */
    @Test fun rebootHoldCheck() {
        assumeTrue("needs -e rebootPhase check", rebootPhase == "check")
        val held = probes().filter { it.acrossReboot }
        held.forEach { it.readHeld() }
        held.forEach { it.writeDefault() }
        assertNoMisses()
    }

    private fun probes(): List<Probe<*>> = buildList {
        restrictionKeys().forEach { key ->
            add(
                Probe(
                    "restriction $key", true, false,
                    ours = { dpm.getUserRestrictions(admin).getBoolean(key) },
                    any = { users.hasUserRestriction(key) },
                ) { on -> if (on) dpm.addUserRestriction(admin, key) else dpm.clearUserRestriction(admin, key) }.apply {
                    // The agent lifts a volume lock no kiosk wants when it starts (releaseStaleVolumeLock).
                    acrossReboot = key != UserManager.DISALLOW_ADJUST_VOLUME
                },
            )
        }
        add(
            Probe(
                "cameraDisabled", true, false,
                ours = { dpm.getCameraDisabled(admin) }, any = { dpm.getCameraDisabled(null) },
            ) { dpm.setCameraDisabled(admin, it) }.apply { reads = ::cameraRead },
        )
        add(
            Probe(
                "screenCaptureDisabled", true, false,
                ours = { dpm.getScreenCaptureDisabled(admin) }, any = { dpm.getScreenCaptureDisabled(null) },
            ) { dpm.setScreenCaptureDisabled(admin, it) },
        )
        add(
            Probe("uninstallBlocked", true, false, { dpm.isUninstallBlocked(admin, testPackage) }) {
                dpm.setUninstallBlocked(admin, testPackage, it)
            },
        )
        // The defaults are what clearLockTask writes: the empty allowlist and no features.
        val kiosk = listOf(testPackage, "com.example.a", "com.example.b")
        add(lockTaskPackages("lockTaskPackages", kiosk, emptyList()))
        add(lockTaskPackages("lockTaskPackages reordered", kiosk, kiosk.reversed()).apply { acrossReboot = false })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) add(lockTaskFeatures("lockTaskFeatures"))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            add(
                Probe("networksLockdown", true, false, { dpm.hasLockdownAdminConfiguredNetworks(admin) }) {
                    dpm.setConfiguredNetworksLockdownState(admin, it)
                },
            )
        }
        // Grant states, on the test package (its manifest asks for these), as the guard sets them on a kiosk app's:
        // each from DEFAULT, then GRANTED to DENIED and back.
        val granted = PERMISSION_GRANT_STATE_GRANTED
        val denied = PERMISSION_GRANT_STATE_DENIED
        add(grantState(Manifest.permission.READ_PHONE_STATE, granted))
        add(grantState(Manifest.permission.CAMERA, denied))
        add(grantState(Manifest.permission.READ_CONTACTS, granted, default = denied))
        add(grantState(Manifest.permission.READ_CALENDAR, denied, default = granted))
    }

    /** Compared in any order, as the gate does. */
    private fun lockTaskPackages(name: String, held: List<String>, default: List<String>) =
        Probe(name, held, default, { dpm.getLockTaskPackages(admin).sorted() }) {
            dpm.setLockTaskPackages(admin, it.toTypedArray())
        }.apply { reads = { it.sorted() } }

    private fun lockTaskFeatures(name: String) = Probe(
        name, LOCK_TASK_FEATURE_HOME or LOCK_TASK_FEATURE_GLOBAL_ACTIONS, LOCK_TASK_FEATURE_NONE,
        { dpm.getLockTaskFeatures(admin) },
    ) { dpm.setLockTaskFeatures(admin, it) }.apply { reads = ::featuresRead }

    private fun grantState(permission: String, held: Int, default: Int = PERMISSION_GRANT_STATE_DEFAULT) = Probe(
        "grantState ${permission.substringAfterLast('.')}", held, default,
        { dpm.getPermissionGrantState(admin, testPackage, permission) },
    ) { dpm.setPermissionGrantState(admin, testPackage, permission, it) }

    /** Android 14 reads our admin's local camera policy, but a Device Owner's is global: a block reads false. */
    private fun cameraRead(written: Boolean) =
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.UPSIDE_DOWN_CAKE) false else written

    /**
     * From Android 14, features NONE with an empty allowlist leave no lock-task policy, and with none the features read
     * GLOBAL_ACTIONS ("consistent with pre-P behaviour" in AOSP's DevicePolicyManagerService).
     */
    private fun featuresRead(written: Int) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && written == LOCK_TASK_FEATURE_NONE &&
            dpm.getLockTaskPackages(admin).isEmpty()
        ) {
            LOCK_TASK_FEATURE_GLOBAL_ACTIONS
        } else {
            written
        }

    private fun restrictionKeys(): List<String> = buildList {
        addAll(
            listOf(
                UserManager.DISALLOW_ADJUST_VOLUME, UserManager.DISALLOW_SAFE_BOOT, UserManager.DISALLOW_FACTORY_RESET,
                UserManager.DISALLOW_APPS_CONTROL, UserManager.DISALLOW_CREATE_WINDOWS,
                UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, UserManager.DISALLOW_BLUETOOTH,
                UserManager.DISALLOW_USB_FILE_TRANSFER, UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA,
                UserManager.DISALLOW_CONFIG_LOCATION, UserManager.DISALLOW_CONFIG_WIFI,
            ),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(UserManager.DISALLOW_CHANGE_WIFI_STATE)
    }

    /**
     * Both exit orders from a kiosk's allowlist and features: neither may throw, and both must end with the allowlist
     * empty and the features at what [featuresRead] expects. The features read between the two writes is logged as
     * found.
     */
    private fun exitOrder() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val packages = lockTaskPackages("exit", listOf(testPackage), emptyList())
        val features = lockTaskFeatures("exit")
        val first = "packages then features"
        packages.step("$first: enter packages", packages.held)
        features.step("$first: enter features", features.held)
        packages.step("$first: empty allowlist", packages.default)
        val between = runCatching(features.ours).show()
        log("exit | $first: features after empty allowlist | ours $between | as found", true)
        features.step("$first: features NONE", features.default)
        val second = "features then packages"
        packages.step("$second: enter packages", packages.held)
        features.step("$second: enter features", features.held)
        features.step("$second: features NONE", features.default)
        packages.step("$second: empty allowlist", packages.default)
    }

    private fun log(row: String, ok: Boolean) {
        val line = "API ${Build.VERSION.SDK_INT} | $row"
        if (!ok) misses += line
        Log.i(TAG, line)
    }

    private fun assertNoMisses() = assertTrue(
        "API ${Build.VERSION.SDK_INT}: ${misses.size} read-backs differ:\n${misses.joinToString("\n")}",
        misses.isEmpty(),
    )

    private fun <T> Result<T>.show(): String = fold({ "$it" }, { "threw ${it.javaClass.simpleName}" })

    private companion object {
        const val TAG = "DpmReadBack"
    }
}
