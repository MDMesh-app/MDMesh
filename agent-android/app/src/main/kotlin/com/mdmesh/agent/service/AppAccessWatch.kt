package com.mdmesh.agent.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Tells [onInstalled] the package of every app installed or reinstalled, so an app access rule can be set again for
 * an app that came back (from the Play Store, or by hand) while the agent runs. Android 8+ doesn't deliver
 * `PACKAGE_ADDED` to a manifest receiver, so [start] registers one for the life of the process.
 *
 * A reinstall (`EXTRA_REPLACING`) is passed on too. Our own unhide sends this broadcast as well; the recheck it
 * causes changes nothing and sends no other, so there is no loop.
 */
class AppAccessWatch(private val context: Context, private val onInstalled: (String) -> Unit) {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_PACKAGE_ADDED) intent.data?.schemeSpecificPart?.let(onInstalled)
        }
    }

    fun start() = context.registerPackageReceiver(receiver, Intent.ACTION_PACKAGE_ADDED)
}
