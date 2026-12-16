package com.mdmesh.agent.di

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.agent.admin.AdminReceiver
import com.mdmesh.agent.provisioning.EnrollmentHideDevice
import com.mdmesh.agent.stress.AdminRestrictionsShadow
import com.mdmesh.core.config.AppAccessSection
import com.mdmesh.core.config.SectionRun
import com.mdmesh.core.install.PendingInstalls
import com.mdmesh.core.kiosk.AndroidKioskHomeSwitch
import com.mdmesh.core.kiosk.InMemoryGuardRecordStore
import com.mdmesh.core.kiosk.KioskApplier
import com.mdmesh.core.kiosk.KioskGuard
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.store.InMemoryKioskStateStore
import com.mdmesh.policy.DeviceOwnerAppAccess
import com.mdmesh.policy.PermissionGrantLock
import com.mdmesh.policy.factoryreset.FactoryResetWipeHold
import com.mdmesh.proto.ConfigAppAccess
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplicationPackageManager

/**
 * The app access section as the agent wires it: a real [DeviceOwnerAppAccess], a real kiosk (its guard from
 * [AgentModule.provideKioskGuard], its HOME alias from the manifest) and the saved enrollment progress. Each check of
 * [appAccessSection] is held by one test here, so removing it fails that test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [AdminRestrictionsShadow::class])
class AppAccessWiringTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val pm = shadowOf(app.packageManager)
    private val handle = AgentModule.provideDpmHandle(app)
    private val store = InMemoryConfigStateStore()
    private val guard: KioskGuard = AgentModule.provideKioskGuard(
        app, handle, store, FactoryResetWipeHold(), PermissionGrantLock(),
        InMemoryGuardRecordStore(), AgentModule.provideKioskController(handle),
    )
    private val alias = ComponentName(app.packageName, "com.mdmesh.agent.KioskHomeAlias")
    private val homeSwitch = AndroidKioskHomeSwitch(app, alias)
    private val kiosk = KioskApplier(
        AgentModule.provideKioskController(handle), InMemoryKioskStateStore(), homeSwitch, alias,
        guard = guard, isLockTaskActive = { false },
    )
    private val access = DeviceOwnerAppAccess(app, handle)
    private val section = appAccessSection(app, store, access, kiosk, PendingInstalls())
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)

    @Before fun deviceOwner() {
        shadowOf(dpm).setDeviceOwner(AdminReceiver.componentName(app))
    }

    private fun install(pkg: String) = pm.installPackage(
        PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply { packageName = pkg; flags = ApplicationInfo.FLAG_INSTALLED }
        },
    )

    private fun launcher(pkg: String) {
        install(pkg)
        val c = ComponentName(pkg, "$pkg.Home")
        pm.addActivityIfNotPresent(c)
        pm.addIntentFilterForActivity(
            c,
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addCategory(Intent.CATEGORY_DEFAULT)
            },
        )
    }

    @Suppress("DEPRECATION")
    private fun clearHome() = listOf(app.packageName, LAUNCHER, OTHER_LAUNCHER)
        .forEach(app.packageManager::clearPackagePreferredActivities)

    /** The launcher a HOME press opens, as the user chose it. */
    private fun chosenHome(pkg: String) {
        val filter = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        clearHome()
        val home = ComponentName(pkg, "$pkg.Home")
        (pm as ShadowApplicationPackageManager).addPreferredActivity(filter, 0, arrayOf(home), home)
    }

    /** What the kiosk does to HOME: the alias is enabled and pinned as the preferred launcher. */
    private fun kioskHome(on: Boolean) {
        homeSwitch.setClaimEnabled(on)
        if (on) {
            val filter = IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            clearHome()
            (pm as ShadowApplicationPackageManager).addPreferredActivity(filter, 0, arrayOf(alias), alias)
        }
    }

    private fun apply(vararg rules: Pair<String, String>): Map<String, String> {
        val doc = ConfigApplyPayload(revision = "r", appAccess = rules.map { (p, s) -> ConfigAppAccess(p, s) })
        val run = SectionRun(doc, emptyList(), emptySet(), mutableMapOf())
        section.apply(run)
        return run.outcomes
    }

    private fun key(pkg: String) = "appAccess.$pkg"
    private fun hidden(pkg: String) = access.isHidden(pkg)

    @Test fun `an app of the running kiosk is kept, not hidden`() {
        install(APP)
        guard.arm(setOf(APP))
        assertEquals(ConfigOutcome.deferred("kept: a kiosk app"), apply(APP to HIDDEN)[key(APP)])
        assertEquals(false, hidden(APP))
        assertEquals(emptySet<String>(), store.appAccessRecord)
    }

    @Test fun `an app enrollment is still hiding gets no entry, so it is not shown when the rule goes`() {
        install(APP)
        EnrollmentHideDevice.progress(app).save(listOf(APP), 0)
        assertEquals(ConfigOutcome.APPLIED, apply(APP to HIDDEN)[key(APP)])
        assertEquals(emptySet<String>(), store.appAccessRecord)
        apply()
        assertTrue("still hidden: enrollment owns it", hidden(APP))
    }

    @Test fun `with no enrollment progress the same rule leaves an entry, and its removal shows the app`() {
        install(APP)
        assertEquals(ConfigOutcome.APPLIED, apply(APP to HIDDEN)[key(APP)])
        assertEquals(setOf("hidden $APP"), store.appAccessRecord)
        apply()
        assertEquals(false, hidden(APP))
    }

    @Test fun `a third-party launcher is not newly hidden while a kiosk is the home app`() {
        launcher(LAUNCHER)
        kioskHome(true)
        val r = apply(LAUNCHER to HIDDEN)[key(LAUNCHER)]
        assertEquals(ConfigOutcome.deferred("kept: a launcher, while a kiosk is the home app"), r)
        assertEquals(false, hidden(LAUNCHER))
    }

    @Test fun `a launcher hidden before the kiosk started stays hidden in it, and is never shown`() {
        launcher(LAUNCHER)
        launcher(OTHER_LAUNCHER)
        chosenHome(OTHER_LAUNCHER)
        assertEquals(ConfigOutcome.APPLIED, apply(LAUNCHER to HIDDEN)[key(LAUNCHER)])
        kioskHome(true)
        assertEquals(ConfigOutcome.APPLIED, apply(LAUNCHER to HIDDEN)[key(LAUNCHER)])
        assertTrue(hidden(LAUNCHER))
        assertEquals(setOf("hidden $LAUNCHER"), store.appAccessRecord)
    }

    @Test fun `a launcher hidden before the kiosk can be suspended instead in it`() {
        launcher(LAUNCHER)
        launcher(OTHER_LAUNCHER)
        chosenHome(OTHER_LAUNCHER)
        apply(LAUNCHER to HIDDEN)
        kioskHome(true)
        assertEquals(ConfigOutcome.APPLIED, apply(LAUNCHER to SUSPENDED)[key(LAUNCHER)])
        assertEquals(false, hidden(LAUNCHER))
        assertTrue(dpm.isPackageSuspended(AdminReceiver.componentName(app), LAUNCHER))
        assertEquals(setOf("suspended $LAUNCHER"), store.appAccessRecord)
    }

    @Test fun `when HOME is back to the launcher, it is kept as the launcher in use`() {
        launcher(LAUNCHER)
        kioskHome(true)
        apply(LAUNCHER to HIDDEN)
        kioskHome(false)
        chosenHome(LAUNCHER)
        assertEquals(ConfigOutcome.deferred("kept: the launcher in use"), apply(LAUNCHER to HIDDEN)[key(LAUNCHER)])
        assertEquals(false, hidden(LAUNCHER))
    }

    @Test fun `when HOME is back to another launcher, the first can be hidden`() {
        launcher(LAUNCHER)
        launcher(OTHER_LAUNCHER)
        kioskHome(true)
        apply(LAUNCHER to HIDDEN)
        kioskHome(false)
        chosenHome(OTHER_LAUNCHER)
        assertEquals(ConfigOutcome.APPLIED, apply(LAUNCHER to HIDDEN)[key(LAUNCHER)])
        assertTrue(hidden(LAUNCHER))
    }

    private companion object {
        const val APP = "com.example.app"
        const val LAUNCHER = "com.example.launcher"
        const val OTHER_LAUNCHER = "com.example.other.launcher"
        const val HIDDEN = ConfigAppAccess.HIDDEN
        const val SUSPENDED = ConfigAppAccess.SUSPENDED
    }
}
