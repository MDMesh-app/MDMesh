package com.mdmesh.core.config

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.privatedns.PrivateDnsControl
import com.mdmesh.policy.wifi.ScheduleSelfHealContext
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigPrivateDns

/**
 * Global Private DNS (DNS-over-TLS) policy (`config.apply.privateDns`, protocol 1.14).
 *
 * Absent = not managed: leaves any unmanaged device untouched, and releases `DISALLOW_CONFIG_PRIVATE_DNS` plus
 * resets mode to opportunistic when a configuration stops managing it.
 */
class PrivateDnsSection(
    private val control: PrivateDnsControl,
) : ValueSection<ConfigPrivateDns>(NAME) {

    override fun desired(doc: ConfigApplyPayload): ConfigPrivateDns? = doc.privateDns

    override fun set(value: ConfigPrivateDns): PolicyOutcome = control.apply(value)

    override fun release(): PolicyOutcome = control.release()

    /** [PrivateDnsControl.selfHeal] when [doc] manages Private DNS; a host the user chose is theirs to change. */
    fun selfHeal(doc: ConfigApplyPayload, lastCheckInOkMs: Long?, schedule: ScheduleSelfHealContext?): Boolean =
        doc.privateDns != null && control.selfHeal(lastCheckInOkMs, schedule)

    companion object {
        const val NAME = "privateDns"
    }
}
