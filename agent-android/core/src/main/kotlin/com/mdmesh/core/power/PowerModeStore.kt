package com.mdmesh.core.power

import android.content.Context
import com.mdmesh.proto.DeviceAction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists the connectivity power mode. Default [DeviceAction.POWER_ADAPTIVE] (battery-saving):
 * hold the wake socket only when the screen is on or charging, and rely on the cheap doze-proof
 * heartbeat while idle on battery. [DeviceAction.POWER_ALWAYS_ON] keeps the socket hot 24/7 for
 * constant instant connectivity (at a battery cost). Set by the `device.powerMode` command and by a configuration's
 * Connectivity, inside a check-in or at boot (the configuration applied again); [mode] tells the socket at once.
 */
@Singleton
class PowerModeStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("mdm_power", Context.MODE_PRIVATE)

    private val current = MutableStateFlow(read())

    /** The mode now, and each change: every writer goes through [set], so the socket follows whichever one ran. */
    val mode: StateFlow<String> = current.asStateFlow()

    fun get(): String = current.value

    fun set(mode: String) {
        val normalized = if (mode == DeviceAction.POWER_ALWAYS_ON) DeviceAction.POWER_ALWAYS_ON
                         else DeviceAction.POWER_ADAPTIVE
        prefs.edit().putString(KEY, normalized).apply()
        current.value = normalized
    }

    fun isAlwaysOn(): Boolean = get() == DeviceAction.POWER_ALWAYS_ON

    private fun read(): String = prefs.getString(KEY, DeviceAction.POWER_ADAPTIVE) ?: DeviceAction.POWER_ADAPTIVE

    private companion object { const val KEY = "mode" }
}
