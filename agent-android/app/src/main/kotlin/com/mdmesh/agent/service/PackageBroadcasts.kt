package com.mdmesh.agent.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.Build

/**
 * Registers [receiver] for the package broadcasts [actions] (`Intent.ACTION_PACKAGE_ADDED` and the like). Android 8+
 * doesn't deliver them to a manifest receiver, so one that wants them registers at runtime.
 */
fun Context.registerPackageReceiver(receiver: BroadcastReceiver, vararg actions: String) {
    val filter = IntentFilter().apply {
        actions.forEach(::addAction)
        addDataScheme("package")
    }
    // Package broadcasts are protected (only the system sends them). Not exported on 33+, where a flag is
    // required; before 33 a plain registration, rather than ContextCompat's permission-guarded one.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
    } else {
        @Suppress("UnspecifiedRegisterReceiverFlag")
        registerReceiver(receiver, filter)
    }
}
