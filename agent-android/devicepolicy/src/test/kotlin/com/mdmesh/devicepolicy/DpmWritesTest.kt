package com.mdmesh.devicepolicy

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.app.admin.FreezePeriod
import android.app.admin.SystemUpdatePolicy
import android.content.ComponentName
import android.os.Bundle
import android.os.Process
import android.os.UserManager
import java.time.MonthDay
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

        /** With [elsewhere], another source disables the camera: the value in force, read with a null admin. */
        @Implementation
        override fun getCameraDisabled(admin: ComponentName?): Boolean =
            (admin == null && elsewhere) || super.getCameraDisabled(admin)

        @Implementation
        override fun getLockTaskFeatures(admin: ComponentName?): Int = featuresRead ?: super.getLockTaskFeatures(admin)

        // Robolectric doesn't shadow screen capture, so it is kept here.
        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setScreenCaptureDisabled(@Suppress("UNUSED_PARAMETER") admin: ComponentName?, disabled: Boolean) {
            record("screen")
            screenCapture = disabled
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun getScreenCaptureDisabled(admin: ComponentName?): Boolean =
            (admin == null && elsewhere) || screenCapture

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

        @Implementation
        override fun setPermissionGrantState(
            admin: ComponentName,
            pkg: String,
            permission: String,
            state: Int,
        ): Boolean {
            record("grant")
            return !refuseGrants && super.setPermissionGrantState(admin, pkg, permission, state)
        }

        // Robolectric doesn't shadow the configured-networks lockdown either.
        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setConfiguredNetworksLockdownState(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
            on: Boolean,
        ) {
            record("lockdown")
            lockdown = on
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun hasLockdownAdminConfiguredNetworks(@Suppress("UNUSED_PARAMETER") admin: ComponentName?) = lockdown

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setStatusBarDisabled(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
            disabled: Boolean,
        ): Boolean {
            record("statusBar:$disabled")
            if (throwOnStatusBar) throw SecurityException("not device owner")
            return !refuseStatusBar
        }

        @Implementation
        override fun setSystemUpdatePolicy(admin: ComponentName?, policy: SystemUpdatePolicy?) {
            record("systemUpdate")
            storedSystemUpdatePolicy = policy
        }

        @Implementation
        override fun getSystemUpdatePolicy(): SystemUpdatePolicy? = storedSystemUpdatePolicy

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setGlobalSetting(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
            setting: String?,
            value: String?,
        ) {
            record("global:$setting=$value")
            if (throwOnGlobalSetting) throw SecurityException("not device owner")
        }

        @Implementation
        override fun setOrganizationName(admin: ComponentName?, title: CharSequence?) {
            record("orgName:$title")
            storedOrgName = title?.toString()
        }

        @Implementation
        override fun getOrganizationName(admin: ComponentName?): CharSequence? = storedOrgName

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setDeviceOwnerLockScreenInfo(admin: ComponentName?, info: CharSequence?) {
            record("lockScreenInfo:$info")
            storedLockScreenInfo = info?.toString()
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun getDeviceOwnerLockScreenInfo(): CharSequence? = storedLockScreenInfo

        @Implementation
        override fun setShortSupportMessage(admin: ComponentName?, message: CharSequence?) {
            record("shortSupport:$message")
            storedShortSupport = message?.toString()
        }

        @Implementation
        override fun getShortSupportMessage(admin: ComponentName?): CharSequence? = storedShortSupport

        @Implementation
        override fun setLongSupportMessage(admin: ComponentName?, message: CharSequence?) {
            record("longSupport:$message")
            storedLongSupport = message?.toString()
        }

        @Implementation
        override fun getLongSupportMessage(admin: ComponentName?): CharSequence? = storedLongSupport

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setUsbDataSignalingEnabled(enabled: Boolean) {
            record("usbData:$enabled")
            check(!throwOnUsbData) { "USB HAL unsupported" }
            usbDataSignaling = enabled
        }

        @Implementation
        override fun isUsbDataSignalingEnabled(): Boolean {
            check(!failReads) { "read failed" }
            return usbDataSignaling
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setKeyguardDisabled(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
            disabled: Boolean,
        ): Boolean {
            record("keyguard:$disabled")
            if (throwOnKeyguard) throw SecurityException("not device owner")
            return !refuseKeyguard
        }
        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setRequiredPasswordComplexity(complexity: Int) {
            record("passwordComplexity:$complexity")
            passwordComplexity = complexity
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun getRequiredPasswordComplexity(): Int {
            check(!failReads) { "read failed" }
            return passwordComplexity
        }

        @Implementation
        override fun setMaximumTimeToLock(admin: ComponentName?, timeMs: Long) {
            record("maxTimeToLock:$timeMs")
            maxTimeToLockMs = timeMs
        }

        @Implementation
        override fun getMaximumTimeToLock(admin: ComponentName?): Long {
            check(!failReads) { "read failed" }
            return maxTimeToLockMs
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setGlobalPrivateDnsModeOpportunistic(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
        ): Int {
            record("privateDns:opportunistic")
            if (nextPrivateDnsStatus == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
                privateDnsMode = DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC
                privateDnsHost = null
            }
            return nextPrivateDnsStatus
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setGlobalPrivateDnsModeSpecifiedHost(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
            host: String,
        ): Int {
            record("privateDns:host:$host")
            if (nextPrivateDnsStatus == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
                privateDnsMode = DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME
                privateDnsHost = host
            }
            return nextPrivateDnsStatus
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun getGlobalPrivateDnsMode(@Suppress("UNUSED_PARAMETER") admin: ComponentName?): Int {
            check(!failReads) { "read failed" }
            return privateDnsMode
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun getGlobalPrivateDnsHost(@Suppress("UNUSED_PARAMETER") admin: ComponentName?): String? {
            check(!failReads) { "read failed" }
            return privateDnsHost
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setSystemSetting(
            @Suppress("UNUSED_PARAMETER") admin: ComponentName?,
            setting: String?,
            value: String?,
        ) {
            record("system:$setting=$value")
            if (throwOnSystemSetting) throw SecurityException("not device owner")
        }

        @Implementation
        override fun setTimeZone(admin: ComponentName?, timeZone: String?): Boolean {
            record("timeZone:$timeZone")
            if (throwOnTimeZone) throw SecurityException("not device owner")
            return !refuseTimeZone
        }

        @Implementation
        override fun setAutoTimeEnabled(admin: ComponentName?, enabled: Boolean) {
            record("autoTime:$enabled")
            autoTimeEnabled = enabled
        }

        @Implementation
        override fun getAutoTimeEnabled(admin: ComponentName?): Boolean = autoTimeEnabled

        @Implementation
        override fun setAutoTimeZoneEnabled(admin: ComponentName?, enabled: Boolean) {
            record("autoTimeZone:$enabled")
            autoTimeZoneEnabled = enabled
        }

        @Implementation
        override fun getAutoTimeZoneEnabled(admin: ComponentName?): Boolean = autoTimeZoneEnabled
        private fun record(write: String) {
            writes += write
        }

        companion object {
            val writes = mutableListOf<String>()
            val ours = mutableSetOf<String>()
            var failReads = false
            var screenCapture = false
            var elsewhere = false
            var featuresRead: Int? = null
            var lockdown = false
            var refuseGrants = false
            var refuseStatusBar = false
            var throwOnStatusBar = false
            var storedSystemUpdatePolicy: SystemUpdatePolicy? = null
            var throwOnGlobalSetting = false
            var storedOrgName: String? = null
            var storedLockScreenInfo: String? = null
            var storedShortSupport: String? = null
            var storedLongSupport: String? = null
            var usbDataSignaling = true
            var throwOnUsbData = false
            var refuseKeyguard = false
            var throwOnKeyguard = false
            var passwordComplexity = DevicePolicyManager.PASSWORD_COMPLEXITY_NONE
            var maxTimeToLockMs = 0L
            var privateDnsMode = DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN
            var privateDnsHost: String? = null
            var nextPrivateDnsStatus = DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
            var throwOnSystemSetting = false
            var refuseTimeZone = false
            var throwOnTimeZone = false
            var autoTimeEnabled = false
            var autoTimeZoneEnabled = true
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
        Recording.screenCapture = false
        Recording.elsewhere = false
        Recording.featuresRead = null
        Recording.lockdown = false
        Recording.refuseGrants = false
        Recording.refuseStatusBar = false
        Recording.throwOnStatusBar = false
        Recording.storedSystemUpdatePolicy = null
        Recording.throwOnGlobalSetting = false
        Recording.storedOrgName = null
        Recording.storedLockScreenInfo = null
        Recording.storedShortSupport = null
        Recording.storedLongSupport = null
        Recording.usbDataSignaling = true
        Recording.throwOnUsbData = false
        Recording.refuseKeyguard = false
        Recording.throwOnKeyguard = false
        Recording.passwordComplexity = DevicePolicyManager.PASSWORD_COMPLEXITY_NONE
        Recording.maxTimeToLockMs = 0L
        Recording.privateDnsMode = DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN
        Recording.privateDnsHost = null
        Recording.nextPrivateDnsStatus = DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
        Recording.throwOnSystemSetting = false
        Recording.refuseTimeZone = false
        Recording.throwOnTimeZone = false
        Recording.autoTimeEnabled = false
        Recording.autoTimeZoneEnabled = true
    }

    /** Sets every gated value twice: the writes the second pass makes are the ones a verified level skips. */
    private fun twice(gate: DpmWrites): List<String> {
        repeat(2) { round ->
            gate.restriction(key, true)
            gate.cameraDisabled(true)
            gate.screenCaptureDisabled(true)
            gate.uninstallBlocked("com.kiosk", true)
            gate.lockTaskPackages(if (round == 0) arrayOf("a", "b") else arrayOf("b", "a"))
            gate.lockTaskFeatures(DevicePolicyManager.LOCK_TASK_FEATURE_HOME)
            gate.networksLockdown(true)
            gate.grantState("com.kiosk", CAMERA, GRANTED)
        }
        return Recording.writes
    }

    @Test fun `an unverified level writes every value, set or not`() {
        assertEquals(16, twice(gate(emptySet())).size)
    }

    @Test fun `API 30 to 36 are verified`() {
        assertEquals((30..36).toSet(), DpmWrites.VERIFIED_LEVELS)
    }

    @Test fun `a verified level skips a value already set`() {
        val writes = twice(gate(setOf(SDK)))
        val verified = listOf("restriction", "camera", "screen", "uninstall", "packages", "features", "lockdown")
        assertEquals(verified + "grant", writes)
    }

    /**
     * Another source disables both, so ours and the value in force differ until we block too (Android 14 also reads our
     * own camera block as false): an allow and the first block must write.
     */
    @Test fun `camera and screen capture are written while ours and the value in force differ, either way`() {
        Recording.elsewhere = true
        val gate = gate(setOf(SDK))
        listOf(false, true, true).forEach {
            gate.cameraDisabled(it)
            gate.screenCaptureDisabled(it)
        }
        assertEquals(listOf("camera", "screen", "camera", "screen"), Recording.writes)
    }

    /** From Android 14, no lock-task policy reads GLOBAL_ACTIONS, which is what is enforced then. */
    @Test fun `features NONE are written while they read as GLOBAL_ACTIONS`() {
        Recording.featuresRead = DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS
        val gate = gate(setOf(SDK))
        gate.lockTaskFeatures(DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
        gate.lockTaskFeatures(DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS)
        assertEquals(listOf("features"), Recording.writes)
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

    @Test fun `a grant reports false when Android refuses it, and true when it is skipped`() {
        val gate = gate(setOf(SDK))
        Recording.refuseGrants = true
        assertFalse(gate.grantState("com.kiosk", CAMERA, GRANTED))
        Recording.refuseGrants = false
        assertTrue(gate.grantState("com.kiosk", CAMERA, GRANTED))
        assertTrue(gate.grantState("com.kiosk", CAMERA, GRANTED))
        assertEquals(listOf("grant", "grant"), Recording.writes)
    }

    @Test fun `leaving lock task always writes the allowlist, then the HOME claim, then the features`() {
        val gate = gate(setOf(SDK))
        repeat(2) { gate.clearLockTask(app.packageName) }
        assertEquals(listOf("packages", "home", "features", "packages", "home", "features"), Recording.writes)
    }

    @Test fun `statusBarDisabled always writes directly even on a verified level and propagates framework results`() {
        val gate = gate(setOf(SDK))
        assertTrue(gate.statusBarDisabled(true))
        assertTrue(gate.statusBarDisabled(true))
        assertTrue(gate.statusBarDisabled(false))
        Recording.refuseStatusBar = true
        assertFalse(gate.statusBarDisabled(false))
        assertEquals(
            listOf("statusBar:true", "statusBar:true", "statusBar:false", "statusBar:false"),
            Recording.writes,
        )
        Recording.throwOnStatusBar = true
        assertTrue(runCatching { gate.statusBarDisabled(false) }.exceptionOrNull() is SecurityException)
    }

    @Test fun `systemUpdatePolicy skips identical policy on a verified level and writes when changed or cleared`() {
        val gate = gate(setOf(SDK))
        val first = SystemUpdatePolicy.createWindowedInstallPolicy(120, 300).apply {
            setFreezePeriods(listOf(FreezePeriod(MonthDay.of(11, 20), MonthDay.of(12, 31))))
        }
        val identical = SystemUpdatePolicy.createWindowedInstallPolicy(120, 300).apply {
            setFreezePeriods(listOf(FreezePeriod(MonthDay.of(11, 20), MonthDay.of(12, 31))))
        }
        val differentWindow = SystemUpdatePolicy.createWindowedInstallPolicy(180, 360)

        gate.systemUpdatePolicy(first)
        gate.systemUpdatePolicy(identical)
        gate.systemUpdatePolicy(differentWindow)
        gate.systemUpdatePolicy(null)
        gate.systemUpdatePolicy(null)

        assertEquals(listOf("systemUpdate", "systemUpdate", "systemUpdate"), Recording.writes)
    }

    @Test fun `globalSetting always writes directly even on a verified level and propagates errors`() {
        val gate = gate(setOf(SDK))
        gate.globalSetting("adb_enabled", "1")
        gate.globalSetting("adb_enabled", "1")
        gate.globalSetting("adb_enabled", "0")
        assertEquals(
            listOf("global:adb_enabled=1", "global:adb_enabled=1", "global:adb_enabled=0"),
            Recording.writes,
        )
        Recording.throwOnGlobalSetting = true
        assertTrue(runCatching { gate.globalSetting("adb_enabled", "0") }.exceptionOrNull() is SecurityException)
    }

    @Test fun `organization text setters skip identical writes on verified levels and write changes and clears`() {
        val gate = gate(setOf(SDK))
        repeat(2) {
            gate.organizationName("Acme")
            gate.lockScreenInfo("Call IT")
            gate.shortSupportMessage("Blocked")
            gate.longSupportMessage("Contact IT")
        }
        gate.organizationName(null)
        gate.organizationName(null)
        gate.lockScreenInfo("Updated")
        gate.shortSupportMessage(null)
        gate.longSupportMessage(null)

        assertEquals(
            listOf(
                "orgName:Acme",
                "lockScreenInfo:Call IT",
                "shortSupport:Blocked",
                "longSupport:Contact IT",
                "orgName:null",
                "lockScreenInfo:Updated",
                "shortSupport:null",
                "longSupport:null",
            ),
            Recording.writes,
        )
    }

    @Test fun `usbDataSignalingEnabled skips redundant writes on verified levels and propagates errors`() {
        val gate = gate(setOf(SDK))
        gate.usbDataSignalingEnabled(true) // already true -> skipped
        gate.usbDataSignalingEnabled(false)
        gate.usbDataSignalingEnabled(false) // already false -> skipped
        gate.usbDataSignalingEnabled(true)
        assertEquals(listOf("usbData:false", "usbData:true"), Recording.writes)

        Recording.throwOnUsbData = true
        assertTrue(runCatching { gate.usbDataSignalingEnabled(false) }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun `keyguardDisabled always writes directly and propagates refusal and errors`() {
        val gate = gate(setOf(SDK))
        assertTrue(gate.keyguardDisabled(true))
        assertTrue(gate.keyguardDisabled(true))
        assertTrue(gate.keyguardDisabled(false))
        Recording.refuseKeyguard = true
        assertFalse(gate.keyguardDisabled(true))
        assertEquals(
            listOf("keyguard:true", "keyguard:true", "keyguard:false", "keyguard:true"),
            Recording.writes,
        )
        Recording.throwOnKeyguard = true
        assertTrue(runCatching { gate.keyguardDisabled(false) }.exceptionOrNull() is SecurityException)
    }

    @Test fun `passwordComplexity and maxTimeToLock skip redundant writes on verified levels`() {
        val gate = gate(setOf(SDK))
        gate.requiredPasswordComplexity(DevicePolicyManager.PASSWORD_COMPLEXITY_MEDIUM)
        gate.requiredPasswordComplexity(DevicePolicyManager.PASSWORD_COMPLEXITY_MEDIUM)
        gate.maximumTimeToLock(120_000L)
        gate.maximumTimeToLock(120_000L)
        assertEquals(
            listOf(
                "passwordComplexity:${DevicePolicyManager.PASSWORD_COMPLEXITY_MEDIUM}",
                "maxTimeToLock:120000",
            ),
            Recording.writes,
        )
    }

    @Test fun `globalPrivateDns skips redundant writes and propagates host_not_serving status`() {
        val gate = gate(setOf(SDK))
        assertEquals(DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR, gate.globalPrivateDnsModeOpportunistic())
        assertEquals(DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR, gate.globalPrivateDnsModeOpportunistic())
        assertEquals(
            DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR,
            gate.globalPrivateDnsModeSpecifiedHost("dns.quad9.net"),
        )
        assertEquals(
            DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR,
            gate.globalPrivateDnsModeSpecifiedHost("dns.quad9.net"),
        )
        Recording.nextPrivateDnsStatus = DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING
        assertEquals(
            DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING,
            gate.globalPrivateDnsModeSpecifiedHost("dns.unreachable.example"),
        )
        assertEquals(
            listOf(
                "privateDns:opportunistic",
                "privateDns:host:dns.quad9.net",
                "privateDns:host:dns.unreachable.example",
            ),
            Recording.writes,
        )
    }

    @Test fun `systemSetting and timeZone write directly and propagate errors`() {
        val gate = gate(setOf(SDK))
        gate.systemSetting("screen_off_timeout", "60000")
        assertTrue(gate.timeZone("UTC"))
        Recording.refuseTimeZone = true
        assertFalse(gate.timeZone("UTC"))
        assertEquals(
            listOf("system:screen_off_timeout=60000", "timeZone:UTC", "timeZone:UTC"),
            Recording.writes,
        )
        Recording.throwOnSystemSetting = true
        val systemErr = runCatching { gate.systemSetting("screen_off_timeout", "60000") }.exceptionOrNull()
        assertTrue(systemErr is SecurityException)
        Recording.throwOnTimeZone = true
        val tzErr = runCatching { gate.timeZone("UTC") }.exceptionOrNull()
        assertTrue(tzErr is SecurityException)
    }

    @Test fun `autoTime skips identical value on API 30+ verified level and writes when changed`() {
        val gate = gate(setOf(SDK))
        gate.autoTime(true)
        gate.autoTime(true)
        gate.autoTime(false)
        gate.autoTime(false)
        assertEquals(listOf("autoTime:true", "autoTime:false"), Recording.writes)
    }

    @Test fun `autoTimeZone skips identical value on API 30+ verified level and writes when changed`() {
        val gate = gate(setOf(SDK))
        gate.autoTimeZone(true) // already true -> skipped
        gate.autoTimeZone(false)
        gate.autoTimeZone(false) // already false -> skipped
        gate.autoTimeZone(true)
        assertEquals(listOf("autoTimeZone:false", "autoTimeZone:true"), Recording.writes)
    }
}

private const val SDK = 35
private const val CAMERA = android.Manifest.permission.CAMERA
private const val GRANTED = DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
