package com.mdmesh.core.config

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiConfiguration.KeyMgmt
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.mdmesh.core.device.WifiNetworkWriter
import com.mdmesh.core.store.ConfigStateStore
import com.mdmesh.policy.wifi.AndroidWifiRadio
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome
import com.mdmesh.proto.WifiNetworkSpec

/** What the configuration's `wifiNetworks` section needs of the device's saved networks. */
interface SavedNetworks {
    /** False on a device without Wi-Fi, or while MDMesh isn't Device Owner: the section is unsupported there. */
    fun canSave(): Boolean

    /**
     * Saves [spec]; a saved network with the same name and security is updated. Before Android 8 it lasts a restart
     * only once [persist] succeeds. Returns null, or why the saved network isn't ready yet (it is saved all the same).
     * Throws with a reason when it isn't saved.
     */
    fun save(spec: WifiNetworkSpec): String?

    /** The ids of the saved networks named [ssid] with [security], or null while Android won't list them. */
    fun find(ssid: String, security: String): List<Int>?

    /** Removes the saved network [networkId]. Throws with a reason. */
    fun remove(networkId: Int)

    /** Makes the saved networks as Android lists them now last a restart. Throws with a reason. */
    fun persist() = Unit

    /** True while the device is connected to [ssid] and has no other connection to the internet. */
    fun isOnlyConnection(ssid: String): Boolean
}

/**
 * config.apply's `wifiNetworks` section (1.13). Each listed network is saved on every apply (Android leaves an
 * unchanged one as it is), and recorded in [ConfigStateStore.configWifiNetworks]. A recorded network the document no
 * longer lists is removed: only those, so the user's own networks are left alone, unless the configuration saved one
 * with the same name and security over it. Absent = not managed: the saved networks stay until a document lists others
 * (or none).
 *
 * A removal waits (deferred, kept in the record and tried again at the next apply) while Android won't list the saved
 * networks (Location off) or while it is the device's only connection, so the device stays reachable.
 *
 * Outcomes are keyed `wifiNetworks.<ssid>`. Not a [KeyedSection]: a saved network is its name and its security, so a
 * changed security removes the old one under the same key once the new one saves, and a deferred removal stays in the
 * record.
 */
class WifiNetworksSection(
    private val networks: SavedNetworks,
    private val store: ConfigStateStore,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : ConfigSection {
    override val name = "wifiNetworks"

    override fun manages(doc: ConfigApplyPayload, key: String): Boolean =
        doc.wifiNetworks.orEmpty().any { key(it.ssid) == key }

    override fun apply(run: SectionRun) {
        val desired = run.doc.wifiNetworks ?: return
        val outcomes = run.outcomes
        if (!networks.canSave()) {
            desired.forEach { outcomes[key(it.ssid)] = ConfigOutcome.UNSUPPORTED }
            return
        }
        val ours = store.configWifiNetworks.toMutableSet()
        for (spec in desired) outcomes[key(spec.ssid)] = save(spec, ours)
        val listed = desired.map { recordOf(it.ssid, it.security) }.toSet()
        // A network whose replacement (a changed security) didn't save stays, so the device keeps a working one.
        val unsaved = desired.filter { outcomes[key(it.ssid)] != ConfigOutcome.APPLIED }.map { it.ssid }.toSet()
        for (record in ours.toList() - listed) {
            val (security, ssid) = record.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            if (ssid in unsaved) continue
            val outcome = remove(ssid, security)
            if (outcome == null) {
                ours -= record
            } else if (outcomes[key(ssid)].let { it == null || it == ConfigOutcome.APPLIED } ||
                ConfigOutcome.isFailed(outcome)
            ) {
                // A replacement saved but the old network still there isn't done yet; a failure is never hidden.
                outcomes[key(ssid)] = outcome
            }
        }
        store.configWifiNetworks = ours
    }

    /**
     * Saves [spec], recorded in [ours] once Android has it: even one it didn't enable or save to last a restart is
     * ours. Either of those fails, so the document is sent again.
     */
    private fun save(spec: WifiNetworkSpec, ours: MutableSet<String>): String {
        if (spec.security == WifiNetworkWriter.WPA3 && sdkInt < Build.VERSION_CODES.R) return ConfigOutcome.UNSUPPORTED
        return runCatching {
            val notReady = networks.save(spec)
            ours += recordOf(spec.ssid, spec.security)
            networks.persist()
            notReady?.let(ConfigOutcome::failed) ?: ConfigOutcome.APPLIED
        }.getOrElse { ConfigOutcome.failed(it.message ?: "saving ${spec.ssid}") }
    }

    /** Null once the network is gone, else why it is still there. */
    private fun remove(ssid: String, security: String): String? = runCatching {
        val ids = networks.find(ssid, security)
        when {
            ids == null -> ConfigOutcome.deferred(LOCATION_OFF)
            ids.isEmpty() -> networks.persist().let { null } // gone from the list may not yet be gone for good
            networks.isOnlyConnection(ssid) -> ConfigOutcome.deferred(ONLY_CONNECTION)
            else -> ids.forEach(networks::remove).let { null }
        }
    }.getOrElse { ConfigOutcome.failed(it.message ?: "removing $ssid") }

    companion object {
        const val PREFIX = "wifiNetworks."
        const val LOCATION_OFF = "Android lists saved networks only while Location is on: removed once it is"
        const val ONLY_CONNECTION =
            "the device is connected to this network and has no other connection: removed once it has another"

        fun key(ssid: String) = "$PREFIX$ssid"

        private fun recordOf(ssid: String, security: String) = "$security:$ssid"
    }
}

/**
 * [SavedNetworks] on Android, through [WifiNetworkWriter]. Listing needs a location permission and Location on;
 * Android returns an empty list otherwise, so that case is null, never "none saved".
 */
class AndroidSavedNetworks(
    private val context: Context,
    private val writer: WifiNetworkWriter,
    private val isDeviceOwner: () -> Boolean,
) : SavedNetworks {
    private val wifi get() = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    override fun canSave(): Boolean =
        wifi != null && context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI) && isDeviceOwner()

    override fun save(spec: WifiNetworkSpec): String? {
        val id = writer.add(spec)
        return runCatching { writer.enable(id) }.exceptionOrNull()?.let { it.message ?: WifiNetworkWriter.NOT_ENABLED }
    }

    @Suppress("DEPRECATION") // getConfiguredNetworks: the Device Owner is exempt
    @SuppressLint("MissingPermission") // checked just before
    override fun find(ssid: String, security: String): List<Int>? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val canList = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED && lm != null && LocationManagerCompat.isLocationEnabled(lm)
        val all = if (canList) wifi?.configuredNetworks else null // no list is never "none saved"
        return all?.filter { unquote(it.SSID.orEmpty()) == ssid && securityOf(it) == security }?.map { it.networkId }
    }

    override fun remove(networkId: Int) = writer.remove(networkId)

    override fun persist() = writer.persist()

    @Suppress("DEPRECATION") // connectionInfo: still how an app reads the current network's name
    override fun isOnlyConnection(ssid: String): Boolean =
        wifi?.connectionInfo?.ssid?.let(::unquote) == ssid &&
            AndroidWifiRadio.from(context)?.hasNonWifiInternet() != true

    private companion object {
        fun unquote(ssid: String): String =
            if (ssid.length >= 2 && ssid.startsWith('"') && ssid.endsWith('"')) ssid.drop(1).dropLast(1) else ssid

        /**
         * As WifiNetworkWriter saves them: PSK is `wpa` (also a WPA2/WPA3 transition network), SAE alone `wpa3`. WEP
         * has the open key management too, so a network with a WEP key is `wep` (Android lists its keys masked, not
         * missing). Not by its WEP ciphers: Android allows those on every network by default, open ones too.
         */
        @Suppress("DEPRECATION") // KeyMgmt bits and WEP keys: still how Android reports a saved network's security
        @SuppressLint("InlinedApi") // int constants: on older Android the bit is simply never set
        fun securityOf(network: WifiConfiguration): String {
            val keyMgmt = network.allowedKeyManagement
            val wep = network.wepKeys.orEmpty().any { it != null }
            return when {
                keyMgmt.get(KeyMgmt.WPA_PSK) -> WifiNetworkWriter.WPA
                keyMgmt.get(KeyMgmt.SAE) -> WifiNetworkWriter.WPA3
                (keyMgmt.isEmpty || keyMgmt.get(KeyMgmt.NONE)) && wep -> WifiNetworkWriter.WEP
                keyMgmt.isEmpty || keyMgmt.get(KeyMgmt.NONE) -> WifiNetworkWriter.OPEN
                else -> "other"
            }
        }
    }
}
