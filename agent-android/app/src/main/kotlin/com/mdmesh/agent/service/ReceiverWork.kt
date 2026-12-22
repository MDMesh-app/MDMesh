package com.mdmesh.agent.service

import android.content.BroadcastReceiver
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Keeps this receiver alive after `onReceive` returns (`goAsync`) and returns its release, which must be called once
 * the work ends. When the receiver is called directly (tests) rather than for a broadcast, there is nothing to keep
 * alive and the release does nothing.
 */
fun BroadcastReceiver.keepAlive(): () -> Unit {
    val pending: BroadcastReceiver.PendingResult? = goAsync()
    return { pending?.finish() }
}

/** Runs [work] off the main thread, keeping this receiver alive until it ends; a failure is logged as [what]. */
fun BroadcastReceiver.runAsync(what: String, work: suspend () -> Unit) {
    val release = keepAlive()
    CoroutineScope(Dispatchers.IO).launchLogged(javaClass.simpleName, what) {
        try {
            work()
        } finally {
            release()
        }
    }
}

/**
 * Launches [work] whose failure is logged as [what] under [tag] rather than left uncaught, which would end the
 * process (a launch on a scope without a handler, the agent's own scope included).
 */
fun CoroutineScope.launchLogged(tag: String, what: String, work: suspend () -> Unit): Job = launch {
    try {
        work()
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Log.w(tag, "$what failed", e)
    }
}
