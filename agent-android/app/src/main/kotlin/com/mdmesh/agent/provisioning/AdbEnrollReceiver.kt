package com.mdmesh.agent.provisioning

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.mdmesh.agent.MdmApplication
import com.mdmesh.agent.service.CheckInService
import com.mdmesh.core.config.ServerConfigStore
import com.mdmesh.core.config.ServerUrls
import com.mdmesh.core.provisioning.EnrollmentBundle
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.store.DeviceIdentity
import com.mdmesh.core.store.EnrollTokenStore
import com.mdmesh.core.store.SharedPrefsConfigStateStore
import com.mdmesh.core.sync.CheckInWorker
import com.mdmesh.core.sync.EnrollmentLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * ADB-driven Device-Owner enrollment receiver.
 *
 * Exported in `AndroidManifest.xml` with `android:permission="android.permission.DUMP"`, which the
 * ADB `shell` user holds and ordinary third-party apps do not. Reads the two provisioning extras
 * (`com.mdmesh.SERVER_URL` and `com.mdmesh.ENROLL_TOKEN`) via [EnrollmentBundle.from], refuses if
 * the agent is not Device Owner or is already enrolled, and otherwise persists the bundle, applies
 * the Device-Owner baseline policy, and wakes the check-in loop.
 *
 * Returns a non-zero [BroadcastReceiver.PendingResult.resultCode] and short status string in
 * [BroadcastReceiver.PendingResult.resultData] so `am broadcast` callers can distinguish every
 * outcome from `result=0` (receiver did not run).
 */
class AdbEnrollReceiver internal constructor(
    private val lock: EnrollmentLock,
    private val lockTimeoutMs: Long,
    private val scopeProvider: (Context) -> CoroutineScope,
    private val serverConfigProvider: (Context) -> ServerConfigStore,
    private val identityProvider: (Context) -> DeviceIdentity,
    private val tokenStoreProvider: (Context) -> EnrollTokenStore,
) : BroadcastReceiver() {

    constructor() : this(
        lock = EnrollmentLock.Process,
        lockTimeoutMs = DEFAULT_LOCK_TIMEOUT_MS,
        scopeProvider = { ctx ->
            (ctx.applicationContext as? MdmApplication)?.scope
                ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
        },
        serverConfigProvider = { ctx -> ServerConfigStore(ctx.applicationContext) },
        identityProvider = { ctx -> AgentDataStores.stores(ctx.applicationContext).deviceIdStore() },
        tokenStoreProvider = { ctx -> AgentDataStores.stores(ctx.applicationContext).enrollTokenStore() },
    )

    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val extras = intent.extras
        val action = intent.action
        val launched = runCatching {
            scopeProvider(appContext).launch {
                var outcome = Outcome(RESULT_ERROR, DATA_ERROR)
                try {
                    outcome = handle(appContext, action, EnrollmentBundle.from(extras))
                } catch (e: CancellationException) {
                    throw e
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    Log.w(TAG, "ADB enrollment failed", e)
                } finally {
                    finishWith(pendingResult, outcome)
                }
            }
        }
        if (launched.isFailure) {
            Log.w(TAG, "Failed to launch ADB enrollment work", launched.exceptionOrNull())
            finishWith(pendingResult, Outcome(RESULT_ERROR, DATA_ERROR))
        }
    }

    private suspend fun handle(
        context: Context,
        action: String?,
        bundle: EnrollmentBundle,
    ): Outcome {
        val invalid = validate(context, action, bundle)
        if (invalid != null) return invalid

        val outcome = lock.tryWithLock(lockTimeoutMs) {
            enrollUnderLock(context, bundle)
        } ?: Outcome(RESULT_BUSY, DATA_BUSY)

        if (outcome.code == RESULT_ENROLLING) {
            wakeCheckIn(context)
        }
        return outcome
    }

    private fun validate(
        context: Context,
        action: String?,
        bundle: EnrollmentBundle,
    ): Outcome? = when {
        !isDeviceOwner(context) -> Outcome(RESULT_NOT_DEVICE_OWNER, DATA_NOT_DEVICE_OWNER)
        action != null && action != ACTION_ADB_ENROLL -> Outcome(RESULT_INVALID_ARGS, DATA_INVALID_ACTION)
        bundle.serverUrl == null -> Outcome(RESULT_INVALID_ARGS, DATA_MISSING_SERVER_URL)
        ServerUrls.normalize(bundle.serverUrl) == null -> Outcome(RESULT_INVALID_ARGS, DATA_INVALID_SERVER_URL)
        bundle.enrollToken == null -> Outcome(RESULT_INVALID_ARGS, DATA_MISSING_ENROLL_TOKEN)
        else -> null
    }

    private suspend fun enrollUnderLock(context: Context, bundle: EnrollmentBundle): Outcome {
        val identity = identityProvider(context)
        val alreadyEnrolled = !identity.current().isNullOrBlank() || !identity.secret().isNullOrBlank()
        if (alreadyEnrolled) return Outcome(RESULT_ALREADY_ENROLLED, DATA_ALREADY_ENROLLED)

        val persisted = bundle.saveServerUrl(serverConfigProvider(context)) &&
            bundle.saveEnrollToken(tokenStoreProvider(context))
        return if (persisted) {
            runCatching { SharedPrefsConfigStateStore(context).saveGrantAllManaged(true) }
            applyBaselinePolicy(context)
            Outcome(RESULT_ENROLLING, DATA_ENROLLING)
        } else {
            Outcome(RESULT_ERROR, DATA_ERROR)
        }
    }

    private fun wakeCheckIn(context: Context) {
        CheckInWorker.schedule(context)
        CheckInWorker.scheduleNow(context)
        CheckInService.start(context)
    }

    private fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        return dpm?.isDeviceOwnerApp(context.packageName) == true
    }

    private fun finishWith(pendingResult: PendingResult?, outcome: Outcome) {
        pendingResult?.let { pending ->
            pending.resultCode = outcome.code
            pending.resultData = outcome.data
            pending.finish()
        }
    }

    private data class Outcome(val code: Int, val data: String)

    companion object {
        const val ACTION_ADB_ENROLL = "com.mdmesh.agent.action.ADB_ENROLL"

        const val RESULT_ENROLLING = Activity.RESULT_OK
        const val RESULT_NOT_DEVICE_OWNER = 2
        const val RESULT_INVALID_ARGS = 3
        const val RESULT_ALREADY_ENROLLED = 4
        const val RESULT_BUSY = 5
        const val RESULT_ERROR = 6

        const val DATA_ENROLLING = "enrolling"
        const val DATA_NOT_DEVICE_OWNER = "not_device_owner: run dpm set-device-owner first"
        const val DATA_INVALID_ACTION = "invalid_action"
        const val DATA_MISSING_SERVER_URL = "missing_server_url"
        const val DATA_INVALID_SERVER_URL = "invalid_server_url"
        const val DATA_MISSING_ENROLL_TOKEN = "missing_enroll_token"
        const val DATA_ALREADY_ENROLLED = "already_enrolled"
        const val DATA_BUSY = "busy: enrollment already in progress, run again"
        const val DATA_ERROR = "error: failed to persist enrollment"

        private const val TAG = "AdbEnrollReceiver"
        private const val DEFAULT_LOCK_TIMEOUT_MS = 5_000L
    }
}
