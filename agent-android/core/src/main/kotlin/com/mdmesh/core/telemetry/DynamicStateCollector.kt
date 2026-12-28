package com.mdmesh.core.telemetry

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.telephony.TelephonyManager
import com.mdmesh.core.kiosk.AndroidUserSetup
import com.mdmesh.core.location.LocationCollector
import com.mdmesh.kiosk.LockTask
import com.mdmesh.proto.DynamicState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DynamicStateCollector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val locationCollector: LocationCollector,
    private val userSetup: AndroidUserSetup,
) {
    @Suppress("DEPRECATION")
    fun collect(): DynamicState {
        val batt = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batt?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batt?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val plugged = batt?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val healthInt = batt?.getIntExtra(BatteryManager.EXTRA_HEALTH, 0) ?: 0
        val tempTenthsC = batt?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val voltage = batt?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0

        val stat = StatFs(Environment.getDataDirectory().path)
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val net = networkInfo()
        val lockTask = LockTask.on(context)

        return DynamicState(
            batteryPct = batteryPercent(level, scale),
            batteryHealth = healthName(healthInt),
            batteryTempC = tempTenthsC / 10.0,
            batteryVoltageMv = voltage,
            chargingSource = chargingSource(plugged),
            freeStorageBytes = stat.availableBlocksLong * stat.blockSizeLong,
            freeRamBytes = mem.availMem,
            networkType = net.type,
            wifiSsid = net.ssid,
            wifiBssid = net.bssid,
            ipAddress = net.ip,
            wifiRssi = net.rssi,
            wifiLinkSpeedMbps = net.linkSpeed,
            cellularOperator = net.operator,
            cellularSignalLevel = if (net.type == "cellular") cellularSignalLevel() else null,
            roaming = net.roaming,
            screenOn = pm.isInteractive,
            locked = lockTask,
            kioskActive = lockTask,
            foregroundApp = foregroundApp(),
            uptimeMs = SystemClock.elapsedRealtime(),
            lastBootAt = System.currentTimeMillis() - SystemClock.elapsedRealtime(),
            location = runCatching { locationCollector.collect() }.getOrNull(),
            kioskWaitsFor = kioskWaitsFor(lockTask, userSetup::waitsNow),
            wifiRandomizedMac = net.wifiRandomizedMac,
            wifiMacRandomization = net.wifiMacRandomization,
            wifiFrequencyMhz = net.wifiFrequencyMhz,
            wifiStandard = net.wifiStandard,
            wifiSecurityType = net.wifiSecurityType,
            ipv6Address = net.ipv6,
            gateway = net.gateway,
            dnsServers = net.dnsServers,
            vpnActive = net.vpnActive,
            cellularNetworkType = net.cellularNetworkType,
        )
    }

    private data class Net(
        val type: String,
        val ssid: String? = null,
        val bssid: String? = null,
        val ip: String? = null,
        val ipv6: String? = null,
        val gateway: String? = null,
        val dnsServers: List<String>? = null,
        val rssi: Int? = null,
        val linkSpeed: Int? = null,
        val wifiRandomizedMac: String? = null,
        val wifiMacRandomization: String? = null,
        val wifiFrequencyMhz: Int? = null,
        val wifiStandard: String? = null,
        val wifiSecurityType: String? = null,
        val vpnActive: Boolean? = null,
        val operator: String? = null,
        val cellularNetworkType: String? = null,
        val roaming: Boolean = false,
    )

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission") // ACCESS_NETWORK_STATE is declared in the app manifest
    private fun networkInfo(): Net {
        val cm = runCatching {
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull() ?: return Net(type = "none")
        val active = runCatching { cm.activeNetwork }.getOrNull()
        val caps = active?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
        val vpnActive = if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) true else null
        val underlying = resolveUnderlyingNetwork(cm, active, caps)
        val transportCaps = underlying?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() } ?: caps
        val activeLink = active?.let { runCatching { cm.getLinkProperties(it) }.getOrNull() }
        val fallbackLink = if (underlying != null && underlying != active) {
            runCatching { cm.getLinkProperties(underlying) }.getOrNull()
        } else {
            null
        }
        val link = NetworkTelemetry.extractLinkDetails(activeLink)
            .mergeWith(NetworkTelemetry.extractLinkDetails(fallbackLink))
        return when {
            transportCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ->
                wifiNet(transportCaps, link, vpnActive)
            transportCaps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true ->
                Net(
                    type = "ethernet",
                    ip = link.ipv4,
                    ipv6 = link.ipv6,
                    gateway = link.gateway,
                    dnsServers = link.dnsServers,
                    vpnActive = vpnActive,
                )
            transportCaps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true ->
                cellularNet(link, vpnActive)
            else -> Net(type = "none", vpnActive = vpnActive)
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun resolveUnderlyingNetwork(
        cm: ConnectivityManager,
        active: Network?,
        caps: NetworkCapabilities?,
    ): Network? = if (
        caps == null || hasPhysicalTransport(caps) || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    ) {
        active
    } else {
        runCatching {
            cm.allNetworks.firstOrNull { net ->
                val c = cm.getNetworkCapabilities(net)
                c != null && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && hasPhysicalTransport(c) &&
                    c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }.getOrNull() ?: active
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun wifiNet(
        caps: NetworkCapabilities,
        link: NetworkTelemetry.LinkDetails,
        vpnActive: Boolean?,
    ): Net {
        val wm = runCatching {
            (context.applicationContext ?: context).getSystemService(Context.WIFI_SERVICE) as? WifiManager
        }.getOrNull()
        val info = wm?.let { runCatching { it.connectionInfo }.getOrNull() }
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) caps.transportInfo as? WifiInfo else null
        val ssid = NetworkTelemetry.cleanSsid(info?.ssid)
        val (randMac, randMode) = if (wm != null && info != null) {
            wifiMacRandomization(wm, info, ssid)
        } else {
            null to null
        }
        val ip = link.ipv4 ?: info?.let { NetworkTelemetry.formatIpv4Int(it.ipAddress) }
        val rssi = info?.rssi?.takeIf { it > INVALID_RSSI }
        val linkSpeed = info?.linkSpeed?.takeIf { it > 0 }
        val freq = info?.frequency?.takeIf { it > 0 }
        val standard = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && info != null) {
            runCatching { NetworkTelemetry.wifiStandardName(info.wifiStandard) }.getOrNull()
        } else {
            null
        }
        val security = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info != null) {
            runCatching { NetworkTelemetry.wifiSecurityTypeName(info.currentSecurityType) }.getOrNull()
        } else {
            null
        }
        return Net(
            type = "wifi",
            ssid = ssid,
            bssid = NetworkTelemetry.normalizeMac(info?.bssid),
            ip = ip,
            ipv6 = link.ipv6,
            gateway = link.gateway,
            dnsServers = link.dnsServers,
            rssi = rssi,
            linkSpeed = linkSpeed,
            wifiRandomizedMac = randMac,
            wifiMacRandomization = randMode,
            wifiFrequencyMhz = freq,
            wifiStandard = standard,
            wifiSecurityType = security,
            vpnActive = vpnActive,
        )
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun wifiMacRandomization(wm: WifiManager, info: WifiInfo, ssid: String?): Pair<String?, String?> {
        val cfg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val configs = runCatching { wm.configuredNetworks }.getOrNull().orEmpty().ifEmpty {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { wm.callerConfiguredNetworks }.getOrNull().orEmpty()
                } else {
                    emptyList()
                }
            }
            NetworkTelemetry.selectActiveWifiConfig(configs, info.networkId, ssid)
        } else {
            null
        }
        val mode = if (cfg != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { NetworkTelemetry.wifiMacRandomizationName(cfg.macRandomizationSetting) }.getOrNull()
        } else {
            null
        }
        val randMac = if (cfg == null || mode == "none" || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            null
        } else {
            runCatching { NetworkTelemetry.normalizeMac(cfg.randomizedMacAddress?.toString()) }.getOrNull()
        }
        return randMac to mode
    }

    @SuppressLint("MissingPermission")
    private fun cellularNet(link: NetworkTelemetry.LinkDetails, vpnActive: Boolean?): Net {
        val tm = runCatching {
            context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        }.getOrNull()
        val gen = runCatching {
            tm?.dataNetworkType?.let(NetworkTelemetry::cellularNetworkTypeName)
        }.getOrNull()
        val operator = runCatching { tm?.networkOperatorName?.takeIf { it.isNotBlank() } }.getOrNull()
        val roaming = runCatching { tm?.isNetworkRoaming ?: false }.getOrDefault(false)
        return Net(
            type = "cellular",
            ip = link.ipv4,
            ipv6 = link.ipv6,
            gateway = link.gateway,
            dnsServers = link.dnsServers,
            vpnActive = vpnActive,
            operator = operator,
            cellularNetworkType = gen,
            roaming = roaming,
        )
    }

    /** Cellular signal level 0–4 (API 28+); null if unavailable. */
    private fun cellularSignalLevel(): Int? = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        tm?.signalStrength?.level
    }.getOrNull()

    /** Foreground app package via UsageStats (last 60s). Null unless Usage-Access is enabled
     *  (can't be silently DO-granted — special access; enable manually to populate). */
    private fun foregroundApp(): String? = runCatching {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE)
            as? android.app.usage.UsageStatsManager ?: return null
        val now = System.currentTimeMillis()
        val stats = usm.queryUsageStats(
            android.app.usage.UsageStatsManager.INTERVAL_BEST, now - 60_000, now,
        )
        stats?.maxByOrNull { it.lastTimeUsed }?.packageName
    }.getOrNull()

    private fun healthName(h: Int): String = when (h) {
        BatteryManager.BATTERY_HEALTH_GOOD -> "good"
        BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
        BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "overVoltage"
        BatteryManager.BATTERY_HEALTH_COLD -> "cold"
        else -> "unknown"
    }

    companion object {
        private const val INVALID_RSSI = -127

        /** `"setupWizard"` while a configured kiosk waits for setup ([AndroidUserSetup.waitsNow]) and none runs. */
        fun kioskWaitsFor(lockTask: Boolean, waits: () -> Boolean): String? =
            "setupWizard".takeIf { !lockTask && runCatching(waits).getOrDefault(false) }

        fun batteryPercent(level: Int, scale: Int): Int =
            if (scale <= 0 || level < 0) -1 else (level * 100 / scale)

        fun chargingSource(plugged: Int): String = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            else -> "none"
        }
    }
}

private fun hasPhysicalTransport(caps: NetworkCapabilities): Boolean =
    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
