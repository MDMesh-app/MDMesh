package com.mdmesh.devicepolicy

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.Bundle
import android.os.Process
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDevicePolicyManager

/** The gate writes a value already set unless the level is verified, and there skips it only when every read agrees. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [SDK], shadows = [DpmWritesTest.Recording::class])
class DpmWritesTest {
    /** Records each write, and keeps our admin's restrictions apart from the user's, which other sources can set. */
    @Implements(DevicePolicyManager::class)
    class Recording : ShadowDevicePolicyManager() {
        @Implementation
        override fun addUserRestriction(admin: ComponentName?, key: String?) {
            record("restriction")
            ours += key!!
            super.addUserRestriction(admin, key)
        }

        @Implementation
        override fun clearUserRestriction(admin: ComponentName?, key: String?) {
            record("restriction")
            ours -= key!!
            super.clearUserRestriction(admin, key)
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass") // Robolectric matches the framework method's visibility
        protected fun getUserRestrictions(@Suppress("UNUSED_PARAMETER") admin: ComponentName?): Bundle {
            check(!failReads) { "read failed" }
            return Bundle().apply { ours.forEach { putBoolean(it, true) } }
        }

        @Implementation
        override fun setCameraDisabled(admin: ComponentName?, disabled: Boolean) {
            record("camera")
            super.setCameraDisabled(admin, disabled)
        }

        @Implementation
        override fun setUninstallBlocked(admin: ComponentName?, pkg: String?, blocked: Boolean) {
            record("uninstall")
            super.setUninstallBlocked(admin, pkg, blocked)
        }

        @Implementation
        override fun setLockTaskPackages(admin: ComponentName, packages: Array<String>) {
            record("packages")
            super.setLockTaskPackages(admin, packages)
        }

        @Implementation
        override fun setLockTaskFeatures(admin: ComponentName?, flags: Int) {
            record("features")
            super.setLockTaskFeatures(admin, flags)
        }

        @Implementation
        override fun clearPackagePersistentPreferredActivities(admin: ComponentName, pkg: String) {
            record("home")
            super.clearPackagePersistentPreferredActivities(admin, pkg)
        }

        private fun record(write: String) {
            writes += write
        }

        companion object {
            val writes = mutableListOf<String>()
            val ours = mutableSetOf<String>()
            var failReads = false
        }
    }

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)
    private val users = app.getSystemService(UserManager::class.java)
    private val admin = ComponentName(app, "com.mdmesh.agent.admin.AdminReceiver")
    private val key = UserManager.DISALLOW_ADJUST_VOLUME

    private fun gate(verified: Set<Int>) = DpmWrites(dpm, admin, users, verified)

    @Before fun reset() {
        shadowOf(dpm).setDeviceOwner(admin)
        Recording.writes.clear()
        Recording.ours.clear()
        Recording.failReads = false
    }

    /** Sets every gated value twice: the writes the second pass makes are the ones a verified level skips. */
    private fun twice(gate: DpmWrites): List<String> {
        repeat(2) { round ->
            gate.restriction(key, true)
            gate.cameraDisabled(true)
            gate.uninstallBlocked("com.kiosk", true)
            gate.lockTaskPackages(if (round == 0) arrayOf("a", "b") else arrayOf("b", "a"))
            gate.lockTaskFeatures(DevicePolicyManager.LOCK_TASK_FEATURE_HOME)
        }
        return Recording.writes
    }

    @Test fun `an unverified level writes every value, set or not`() {
        assertEquals(10, twice(gate(emptySet())).size)
        assertEquals(emptySet<Int>(), DpmWrites.VERIFIED_LEVELS)
    }

    @Test fun `a verified level skips a value already set`() {
        assertEquals(listOf("restriction", "camera", "uninstall", "packages", "features"), twice(gate(setOf(SDK))))
    }

    @Test fun `an allow is written while another source still blocks`() {
        shadowOf(users).setUserRestriction(Process.myUserHandle(), key, true)
        gate(setOf(SDK)).restriction(key, false)
        assertEquals(listOf("restriction"), Recording.writes)
    }

    @Test fun `a read that fails counts as different, so the value is written`() {
        val gate = gate(setOf(SDK))
        gate.restriction(key, true)
        Recording.failReads = true
        gate.restriction(key, true)
        assertEquals(listOf("restriction", "restriction"), Recording.writes)
    }

    @Test fun `leaving lock task always writes the allowlist, then the HOME claim, then the features`() {
        val gate = gate(setOf(SDK))
        repeat(2) { gate.clearLockTask(app.packageName) }
        assertEquals(listOf("packages", "home", "features", "packages", "home", "features"), Recording.writes)
        assertEquals(0, dpm.getLockTaskPackages(admin).size)
    }
}

private const val SDK = 35
