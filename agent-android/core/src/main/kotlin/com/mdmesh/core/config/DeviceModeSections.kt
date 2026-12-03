package com.mdmesh.core.config

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigConnectivity
import com.mdmesh.proto.ConfigLocation
import com.mdmesh.proto.DeviceAction

/**
 * The location mode, as `device.locationMode` sets it. A mode this agent doesn't know is stored as passive and
 * reported applied (`LocationModeStore`). The server always sends it, so nothing is ever released.
 */
class LocationSection(private val setLocationMode: (String) -> Unit) : ValueSection<ConfigLocation>("location") {
    override fun desired(doc: ConfigApplyPayload): ConfigLocation? = doc.location

    override fun set(value: ConfigLocation): PolicyOutcome =
        runCatching { setLocationMode(value.mode); PolicyOutcome.Applied }
            .getOrElse { PolicyOutcome.Failed(it.message ?: "location mode") }
}

/**
 * The live-connection mode (1.5), as `device.powerMode` sets it. Absent = not managed: the device keeps its mode,
 * including one set by a `device.powerMode` command.
 */
class ConnectivitySection(private val setPowerMode: (String) -> Unit) :
    ValueSection<ConfigConnectivity>("connectivity") {
    override fun desired(doc: ConfigApplyPayload): ConfigConnectivity? = doc.connectivity

    /** A mode from a newer server is not set as Battery-saver: unsupported, like a policy key this agent lacks. */
    override fun set(value: ConfigConnectivity): PolicyOutcome = if (value.mode !in POWER_MODES) {
        PolicyOutcome.Unsupported
    } else {
        runCatching { setPowerMode(value.mode); PolicyOutcome.Applied }
            .getOrElse { PolicyOutcome.Failed(it.message ?: "connectivity mode") }
    }

    private companion object {
        val POWER_MODES = setOf(DeviceAction.POWER_ADAPTIVE, DeviceAction.POWER_ALWAYS_ON)
    }
}
