package com.mdmesh.core.power

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mdmesh.proto.DeviceAction
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The power mode on disk and as [PowerModeStore.mode], which the wake socket follows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PowerModeStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `a fresh install is Battery-saver`() {
        assertEquals(DeviceAction.POWER_ADAPTIVE, PowerModeStore(context).mode.value)
    }

    @Test
    fun `a set mode is the flow's value at once and survives a new store`() {
        val store = PowerModeStore(context)
        store.set(DeviceAction.POWER_ALWAYS_ON)
        assertEquals(DeviceAction.POWER_ALWAYS_ON, store.mode.value)
        assertEquals(DeviceAction.POWER_ALWAYS_ON, PowerModeStore(context).get())

        store.set("anything else")
        assertEquals(DeviceAction.POWER_ADAPTIVE, store.mode.value)
    }
}
