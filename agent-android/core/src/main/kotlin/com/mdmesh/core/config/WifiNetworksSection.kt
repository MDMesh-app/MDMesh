package com.mdmesh.core.config

import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.wifi.WifiNetworks
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.ConfigWifiNetwork
import java.security.MessageDigest

/**
 * The Wi-Fi networks of the configuration, one outcome key per network (`wifiNetworks.<ssid>`). An omitted section
 * leaves the networks alone; an explicit empty one removes the ones the agent added. A network a person added is
 * never touched, because only names in the record, [ConfigStateStore.activeWifiNetworks], are ever removed. That
 * record holds a digest of what was set, not the password: a network is set again only when it changed or is gone.
 *
 * The network the device is connected to is not removed: its entry reports deferred ([isInUse]) and stays in the
 * record, and the revision is reported stale (ConfigApplier) so the server sends the document again until the device
 * is on another network and the removal works.
 */
class WifiNetworksSection(
    private val store: ConfigStateStore,
    private val wifi: WifiNetworks,
) : KeyedSection<WifiNetworksSection.Entry>(NAME) {
    /** [network] is null for an entry known only from the record. */
    class Entry(val ssid: String, val digest: String, val network: ConfigWifiNetwork? = null)

    override fun entries(doc: ConfigApplyPayload): Map<String, Entry>? =
        doc.wifiNetworks?.associate { "$NAME.${it.ssid}" to Entry(it.ssid, digestOf(it), it) }

    override fun set(key: String, entry: Entry): String {
        val network = entry.network ?: return ConfigOutcome.UNSUPPORTED
        val recorded = store.activeWifiNetworks
        val unchanged = recorded[entry.ssid] == entry.digest && wifi.isConfigured(entry.ssid)
        val outcome = if (unchanged) PolicyOutcome.Applied else
            wifi.set(network.ssid, network.security, network.password, network.hidden)
        // Recorded only once set: a network Android refused to change (one a person added) was never ours to remove.
        // A failed update of one that is ours loses its digest, so it is tried again.
        val digest = if (outcome == PolicyOutcome.Applied) entry.digest else "".takeIf { entry.ssid in recorded }
        store.activeWifiNetworks = if (digest == null) recorded - entry.ssid else recorded + (entry.ssid to digest)
        return toOutcome(outcome)
    }

    /** Only a name in the record is ours: a failed one (unreleased, never recorded) has nothing to remove. */
    override fun release(key: String, entry: Entry?): String? =
        entry?.takeIf { it.ssid in store.activeWifiNetworks }?.let { toOutcome(wifi.remove(it.ssid)) }

    override fun entryOf(key: String): Entry = key.removePrefix("$NAME.").let { Entry(it, "") }

    override fun record(): Map<String, Entry> =
        store.activeWifiNetworks.map { (ssid, digest) -> "$NAME.$ssid" to Entry(ssid, digest) }.toMap()

    override fun saveRecord(record: Map<String, Entry>) {
        val digests = store.activeWifiNetworks
        store.activeWifiNetworks = digests.filterKeys { ssid -> record.values.any { it.ssid == ssid } }
    }

    /** 64 hex characters, so the store can keep it in front of the name. Not a secret store: a fast hash is enough. */
    private fun digestOf(n: ConfigWifiNetwork): String = MessageDigest.getInstance("SHA-256")
        .digest("${n.ssid}\u0000${n.security}\u0000${n.hidden}\u0000${n.password.orEmpty()}".toByteArray())
        .joinToString("") { "%02x".format(it) }

    companion object {
        const val NAME = "wifiNetworks"

        /** The device is connected to a network the document no longer lists. */
        fun isInUse(outcome: String) = outcome == ConfigOutcome.deferred(WifiNetworks.IN_USE)
    }
}
