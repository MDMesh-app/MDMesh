package com.mdmesh.core.telemetry

import android.net.IpPrefix
import android.net.LinkAddress
import android.net.MacAddress
import android.net.RouteInfo
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiInfo
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.net.InetAddress

internal fun testLinkAddress(host: String, prefixLength: Int): LinkAddress =
    ReflectionHelpers.callConstructor(
        LinkAddress::class.java,
        ClassParameter.from(InetAddress::class.java, InetAddress.getByName(host)),
        ClassParameter.from(Int::class.javaPrimitiveType, prefixLength),
    )

internal fun testDefaultRoute(destination: String, gateway: String, iface: String): RouteInfo =
    ReflectionHelpers.callConstructor(
        RouteInfo::class.java,
        ClassParameter.from(IpPrefix::class.java, IpPrefix(InetAddress.getByName(destination), 0)),
        ClassParameter.from(InetAddress::class.java, InetAddress.getByName(gateway)),
        ClassParameter.from(String::class.java, iface),
    )

internal fun WifiInfo.setTestWifiStandard(standard: Int) {
    ReflectionHelpers.callInstanceMethod<Unit>(
        this,
        "setWifiStandard",
        ClassParameter.from(Int::class.javaPrimitiveType, standard),
    )
}

@Suppress("DEPRECATION")
internal fun WifiConfiguration.setTestRandomizedMac(mac: String) {
    ReflectionHelpers.callInstanceMethod<Unit>(
        this,
        "setRandomizedMacAddress",
        ClassParameter.from(MacAddress::class.java, MacAddress.fromString(mac)),
    )
}
