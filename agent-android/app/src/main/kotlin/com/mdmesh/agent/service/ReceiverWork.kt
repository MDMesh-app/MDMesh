package com.mdmesh.agent.service

import android.content.BroadcastReceiver
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Runs [work] off the main thread, keeping this receiver alive until it ends; a failure is logged as [what]. */
fun BroadcastReceiver.runAsync(what: String, work: suspend () -> Unit) {
    // Null when the receiver is called directly (tests) rather than for a broadcast: there is nothing to keep alive.
    val pending: BroadcastReceiver.PendingResult? = goAsync()
    val tag = javaClass.simpleName
    CoroutineScope(Dispatchers.IO).launch {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.w(tag, "$what failed", e)
        } finally {
            pending?.finish()
        }
    }
}
