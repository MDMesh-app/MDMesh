package com.mdmesh.policy.camera

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.ReleasablePolicy
import com.mdmesh.policy.wifi.DpmHandle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
@Config(sdk = [24, 35], shadows = [CameraDisablePolicyTest.CameraDpmShadow::class])
class CameraDisablePolicyTest {

    @Implements(DevicePolicyManager::class)
    class CameraDpmShadow : ShadowDevicePolicyManager() {
        @Implementation
        override fun setCameraDisabled(admin: ComponentName?, disabled: Boolean) {
            throwOnWrite?.let { throw it }
            writes += disabled
            super.setCameraDisabled(admin, disabled)
        }

        companion object {
            val writes = mutableListOf<Boolean>()
            var throwOnWrite: RuntimeException? = null
        }
    }

    private lateinit var dpm: DevicePolicyManager
    private lateinit var admin: ComponentName
    private lateinit var handle: DpmHandle

    @Before
    fun setUp() {
        CameraDpmShadow.writes.clear()
        CameraDpmShadow.throwOnWrite = null

        val app = ApplicationProvider.getApplicationContext<Application>()
        dpm = app.getSystemService(DevicePolicyManager::class.java)
        admin = ComponentName(app.packageName, "com.mdmesh.agent.admin.AdminReceiver")
        shadowOf(dpm).setDeviceOwner(admin)
        handle = DpmHandle(
            dpm = dpm,
            admin = admin,
            users = app.getSystemService(UserManager::class.java),
        )
    }

    @After
    fun tearDown() {
        CameraDpmShadow.writes.clear()
        CameraDpmShadow.throwOnWrite = null
    }

    @Test
    fun `factory returns null when not Device Owner and camera policy when Device Owner`() {
        val policy = CameraPolicyFactory.create(handle)
        assertNotNull(policy)
        assertEquals(CameraPolicy.CAPABILITY_KEY, policy!!.capabilityKey)
        assertTrue(policy.isSupported())
        assertTrue(policy is ReleasablePolicy)

        shadowOf(dpm).setDeviceOwner(null)
        assertFalse(policy.isSupported())
        assertNull(CameraPolicyFactory.create(handle))
    }

    @Test
    fun `setEnabled false disables camera and setEnabled true re-enables it at the DPM boundary`() {
        val policy = requireNotNull(CameraPolicyFactory.create(handle))
        assertFalse(dpm.getCameraDisabled(admin))

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
        assertTrue(dpm.getCameraDisabled(admin))
        assertTrue(dpm.getCameraDisabled(null))

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(true))
        assertFalse(dpm.getCameraDisabled(admin))
        assertFalse(dpm.getCameraDisabled(null))
        assertEquals(listOf(true, false), CameraDpmShadow.writes)
    }

    /** ConfigApplier only releases keys whose policy is releasable; Not managed after Block must restore the camera. */
    @Test
    fun `release clears camera disable restriction when a configuration stops managing it`() {
        val policy = requireNotNull(CameraPolicyFactory.create(handle))
        assertTrue(policy is ReleasablePolicy)

        assertEquals(PolicyOutcome.Applied, policy.setEnabled(false))
        assertTrue(dpm.getCameraDisabled(admin))

        assertEquals(PolicyOutcome.Applied, (policy as ReleasablePolicy).release())
        assertFalse(dpm.getCameraDisabled(admin))
        assertFalse(dpm.getCameraDisabled(null))
        assertEquals(listOf(true, false), CameraDpmShadow.writes)
    }

    @Test
    fun `platform write exceptions return Failed with the exception message or fallback`() {
        val policy = requireNotNull(CameraPolicyFactory.create(handle)) as ReleasablePolicy
        val cameraPolicy = policy as CameraPolicy

        CameraDpmShadow.throwOnWrite = SecurityException("not device owner")
        assertEquals(PolicyOutcome.Failed("not device owner"), cameraPolicy.setEnabled(false))
        assertFalse(dpm.getCameraDisabled(admin))

        CameraDpmShadow.throwOnWrite = null
        assertEquals(PolicyOutcome.Applied, cameraPolicy.setEnabled(false))
        assertTrue(dpm.getCameraDisabled(admin))

        CameraDpmShadow.throwOnWrite = IllegalStateException("binder failed")
        assertEquals(PolicyOutcome.Failed("binder failed"), cameraPolicy.setEnabled(true))
        assertTrue(dpm.getCameraDisabled(admin))

        CameraDpmShadow.throwOnWrite = SecurityException()
        assertEquals(PolicyOutcome.Failed("camera setEnabled failed"), policy.release())
        assertTrue(dpm.getCameraDisabled(admin))
    }
}
