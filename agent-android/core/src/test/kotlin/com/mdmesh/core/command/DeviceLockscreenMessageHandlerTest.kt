package com.mdmesh.core.command

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.core.command.handlers.DeviceLockscreenMessageHandler
import com.mdmesh.core.config.ConfigApplier
import com.mdmesh.core.store.InMemoryConfigStateStore
import com.mdmesh.core.testing.fixedToggles
import com.mdmesh.core.testing.noKiosk
import com.mdmesh.policy.organization.DpmOrganizationControl
import com.mdmesh.policy.wifi.DpmHandle
import com.mdmesh.proto.CommandEnvelope
import com.mdmesh.proto.CommandStatus
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOrganization
import com.mdmesh.proto.ConfigOutcome
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [DeviceLockscreenMessageHandlerTest.LockScreenDpmShadow::class])
class DeviceLockscreenMessageHandlerTest {

    @Implements(DevicePolicyManager::class)
    class LockScreenDpmShadow : ShadowDevicePolicyManager() {
        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun setDeviceOwnerLockScreenInfo(admin: ComponentName?, info: CharSequence?) {
            storedLockScreenInfo = info?.toString()
        }

        @Implementation
        @Suppress("ProtectedMemberInFinalClass")
        protected fun getDeviceOwnerLockScreenInfo(): CharSequence? = storedLockScreenInfo

        companion object {
            var storedLockScreenInfo: String? = null
        }
    }

    private lateinit var handle: DpmHandle
    private lateinit var handler: DeviceLockscreenMessageHandler

    @Before
    fun setUp() {
        LockScreenDpmShadow.storedLockScreenInfo = null
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dpm = app.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(app.packageName, "com.mdmesh.agent.admin.AdminReceiver")
        shadowOf(dpm).setDeviceOwner(admin)
        handle = DpmHandle(
            dpm = dpm,
            admin = admin,
            users = app.getSystemService(UserManager::class.java),
        )
        handler = DeviceLockscreenMessageHandler(handle)
    }

    @Test
    fun `ad-hoc lockscreenMessage writes via DpmWrites and reconcile restores configured text`() =
        runTest {
            val control = DpmOrganizationControl(handle)
            val store = InMemoryConfigStateStore()
            val applier = ConfigApplier(fixedToggles(), noKiosk(), {}, store, organization = control)

            val initial = applier.apply(
                ConfigApplyPayload(
                    revision = "r1",
                    organization = ConfigOrganization(lockScreenInfo = "Configured property notice"),
                ),
            )
            assertTrue(ConfigApplier.succeeded(initial))
            assertEquals("Configured property notice", LockScreenDpmShadow.storedLockScreenInfo)

            // Ad-hoc device.lockscreenMessage command overwrites the lock screen.
            val adHoc = handler.handle(
                CommandEnvelope(
                    commandId = "c-msg",
                    issuedAt = "2026-01-01T00:00:00Z",
                    type = "device.lockscreenMessage",
                    payload = buildJsonObject { put("message", "Temporary lost-device notice") },
                ),
            )
            assertEquals(CommandStatus.DONE, adHoc.status)
            assertEquals("Temporary lost-device notice", LockScreenDpmShadow.storedLockScreenInfo)

            // Next config.apply reconcile restores the configuration's desired lockScreenInfo.
            val restored = applier.apply(
                ConfigApplyPayload(
                    revision = "r1",
                    organization = ConfigOrganization(lockScreenInfo = "Configured property notice"),
                ),
            )
            assertTrue(ConfigApplier.succeeded(restored))
            assertEquals(ConfigOutcome.APPLIED, restored.outcomes["organization.lockScreenInfo"])
            assertEquals("Configured property notice", LockScreenDpmShadow.storedLockScreenInfo)

            // Blank ad-hoc message clears the lock screen cleanly when unmanaged.
            val cleared = handler.handle(
                CommandEnvelope(
                    commandId = "c-clear",
                    issuedAt = "2026-01-01T00:01:00Z",
                    type = "device.lockscreenMessage",
                    payload = buildJsonObject { put("message", "   ") },
                ),
            )
            assertEquals(CommandStatus.DONE, cleared.status)
            assertNull(LockScreenDpmShadow.storedLockScreenInfo)
        }
}
