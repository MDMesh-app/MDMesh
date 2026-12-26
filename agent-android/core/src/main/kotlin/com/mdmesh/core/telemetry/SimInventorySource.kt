package com.mdmesh.core.telemetry

import com.mdmesh.proto.SimSubscriptionInfo

/** Extension boundary for collecting active SIM subscriptions. */
interface SimInventorySource {
    fun collect(): List<SimSubscriptionInfo>
}
