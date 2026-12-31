package com.mdmesh.core.sync

import com.mdmesh.core.store.DeviceIdentity
import com.mdmesh.core.store.logRetry
import com.mdmesh.core.transport.TransportManager
import com.mdmesh.core.transport.WakeSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * The credentials the wake socket dials with, and what keeps them current: the one place that hands them to
 * [TransportManager]. The host (the foreground service) decides only whether the socket is wanted now ([hot]), and
 * calls [reevaluate] when the screen or the charger changes; a change of the power mode re-evaluates here.
 *
 * A check-in that saves new credentials (the one that enrolls a device, or one that recovers the secret the server
 * holds after a refused enrollment) moves the socket onto them at once, instead of it dialling with none or a refused
 * one until the service restarts.
 */
@Suppress("LongParameterList") // Each parameter is one input of the socket decision or one collaborator.
class CredentialsFollower(
    private val scope: CoroutineScope,
    private val successes: Flow<Unit>,
    private val identity: DeviceIdentity,
    private val transport: TransportManager,
    /** Whether the socket should be held now (the host's power rules). */
    private val hot: () -> Boolean,
    /** The power mode [hot] reads; each value it takes re-evaluates the socket, whichever writer set it. */
    powerMode: Flow<*>,
    private val onWake: suspend (WakeSignal) -> Unit,
) {
    /** What the socket dials with; null until both the device id and the secret are saved. */
    @Volatile var current: Credentials? = null
        private set

    init {
        // Follows check-ins for [scope]'s lifetime, subscribed before the constructor returns whatever the dispatcher:
        // the host builds this before it starts any check-in, so one that saves new credentials can't be missed.
        // Each success compares what is saved with [current], not with the last one it saw: if [load] put an older
        // read back (it raced a recovery's save), the next success corrects it.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            Credentials.changes(successes, ::read).collect { saved ->
                if (saved != current) {
                    current = saved
                    reevaluate()
                }
            }
        }
        // A mode change comes inside a check-in (a command, a configuration) after its success is recorded, or at
        // boot (the configuration applied again), with no broadcast: without this the socket waited for a screen-on.
        // Changes only: the host's first evaluation (the sticky power broadcast) covers the value it starts with.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { powerMode.drop(1).collect { reevaluate() } }
    }

    /** Re-reads the saved credentials now (after the first sync, which may have just enrolled the device). */
    suspend fun load() {
        current = read().let { (id, secret) ->
            if (id.isNullOrBlank() || secret.isNullOrBlank()) null else Credentials(id, secret)
        }
    }

    /** Holds the socket when [hot], drops it otherwise. Without credentials, re-reads them once (enrollment may have
     *  finished elsewhere, in the worker or the heartbeat) and tries again if they appeared. Does nothing once [scope]
     *  is gone: a wake check-in runs outside it and can end after the host stopped the transport. */
    fun reevaluate() {
        if (!scope.isActive) return
        val saved = current
        if (saved == null) {
            scope.launch {
                load()
                if (current != null) reevaluate()
            }
            return
        }
        if (hot()) {
            transport.start(saved.deviceId, saved.secret, canConnect = hot, onWake = onWake)
        } else {
            transport.stop()
        }
    }

    /**
     * What is saved. A storage error changes nothing: it reads as what is already held ([current], none before the
     * first read), is logged rather than left to end the process, and the next check-in, screen or charger change
     * reads again. Only the socket uses this: whether to enroll is [EnrollmentManager]'s own read, which fails.
     */
    private suspend fun read(): Pair<String?, String?> = try {
        identity.current() to identity.secret()
    } catch (e: IOException) {
        logRetry("credentials", e)
        current?.deviceId to current?.secret
    }
}
