package com.mdmesh.agent.provisioning

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.util.Log
import com.mdmesh.agent.admin.AdminReceiver
import com.mdmesh.agent.service.CheckInService
import com.mdmesh.core.config.ServerConfigStore
import com.mdmesh.core.config.ServerUrls
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.sync.CheckInWorker
import com.mdmesh.core.sync.EnrollmentLock
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Enrollment without QR or NFC (#196): for devices that can only become Device Owner over adb
 * (AOSP boxes without a camera or Google's setup wizard, GrapheneOS, embedded hardware).
 *
 * ```
 * adb install mdmesh-agent.apk
 * adb shell dpm set-device-owner com.mdmesh.agent/.admin.AdminReceiver
 * adb push enroll.json /sdcard/Android/data/com.mdmesh.agent/files/enroll.json
 * adb shell am start -n com.mdmesh.agent/.MainActivity
 * ```
 *
 * `enroll.json` is either the console's enrollment QR content as is (its
 * `android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE` is read), or a flat object with the same two keys:
 * `{"com.mdmesh.SERVER_URL": "https://mdm.example.com", "com.mdmesh.ENROLL_TOKEN": "<token>"}`.
 * The QR's Wi-Fi keys (`android.app.extra.PROVISIONING_WIFI_SSID`, `_SECURITY_TYPE`, `_PASSWORD`, `_HIDDEN`), at the
 * top level, are joined first ([ProvisioningWifi]), as the setup wizard would. The values go where the QR path puts
 * them ([AdminPolicyComplianceActivity]), the file is deleted (it holds a token and maybe a Wi-Fi password), and a
 * check-in starts, so the device enrolls within seconds.
 *
 * Read only while the agent is Device Owner and not enrolled: an enrolled device ignores (and deletes) the file, so
 * a leftover or planted file can never move it to another server. The file lives in the agent's own external files
 * directory, which adb's shell can write and, from Android 11, other apps cannot.
 */
object FileProvisioning {

    const val FILE_NAME = "enroll.json"

    /** The QR's admin extras key (DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE). */
    private const val ADMIN_EXTRAS = "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE"

    /** A real enroll.json is well under 4 KB; anything much larger is not one. */
    private const val MAX_BYTES = 64 * 1024

    private const val TAG = "FileProvisioning"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The app start and the status screen can both call [importInBackground]: one import at a time. */
    private val mutex = Mutex()

    /** What an enroll.json carries. Any may be absent (a file can set just the server, or just the token). */
    internal data class Values(
        val serverUrl: String?,
        val enrollToken: String?,
        val wifi: ProvisioningWifi? = null,
    )

    /**
     * Parses [json]: the enrollment QR content (the admin extras bundle inside it) or a flat object with the same keys.
     * Null when it is not JSON, names neither key, or names a server address that isn't an http(s) address.
     */
    internal fun parse(json: String): Values? {
        val root = try {
            JSONObject(json)
        } catch (ignored: JSONException) {
            return null
        }
        val extras = root.optJSONObject(ADMIN_EXTRAS) ?: root
        val values = Values(
            serverUrl = extras.optString(AdminReceiver.EXTRA_SERVER_URL).trim().ifEmpty { null },
            enrollToken = extras.optString(AdminReceiver.EXTRA_ENROLL_TOKEN).trim().ifEmpty { null },
            wifi = wifiOf(root),
        )
        // A server address that isn't one makes the file unusable: no token is saved for an address that can't work.
        val serverOk = values.serverUrl == null || ServerUrls.normalize(values.serverUrl) != null
        return values.takeIf { serverOk && (it.serverUrl != null || it.enrollToken != null) }
    }

    /** The QR's Wi-Fi keys, at the top level in both forms of the file. Null without a network name. */
    private fun wifiOf(root: JSONObject): ProvisioningWifi? {
        // As written: spaces around a network name are part of it.
        val ssid = root.optString(ProvisioningWifi.KEY_SSID).takeIf { it.isNotBlank() } ?: return null
        val password = root.optString(ProvisioningWifi.KEY_PASSWORD).ifEmpty { null }
        val security = root.optString(ProvisioningWifi.KEY_SECURITY).trim().uppercase()
            .ifEmpty { if (password == null) ProvisioningWifi.NONE else ProvisioningWifi.WPA }
        return ProvisioningWifi(ssid, security, password, root.optBoolean(ProvisioningWifi.KEY_HIDDEN, false))
    }

    /** Looks for enroll.json off the main thread, and starts enrolling when one was imported. Never throws. */
    fun importInBackground(context: Context) {
        val app = context.applicationContext
        scope.launch {
            val imported = runCatching { mutex.withLock { importIfPresent(app) } }
                .onFailure { Log.w(TAG, "reading $FILE_NAME failed; it is tried again at the next start", it) }
                .getOrDefault(false)
            if (imported) {
                CheckInWorker.scheduleNow(app)
                CheckInService.start(app)
            }
        }
    }

    /** True when enroll.json was found and its values saved. */
    private suspend fun importIfPresent(context: Context): Boolean {
        val file = context.getExternalFilesDir(null)?.let { File(it, FILE_NAME) }?.takeIf { it.isFile }
        val deviceOwner = file != null && isDeviceOwner(context)
        // Pushed before `dpm set-device-owner`: kept for the start after that.
        if (file != null && !deviceOwner) Log.i(TAG, "$FILE_NAME found, but the agent is not Device Owner yet; kept")
        if (file == null || !deviceOwner) return false
        // Checked and written with no enrollment in flight: an enroll answer can't then be saved for one server after
        // this moved the agent to another.
        val enrollment = EntryPointAccessors.fromApplication(context.applicationContext, Enrollment::class.java)
        return enrollment.enrollmentLock().withLock { importLocked(context, file) }
    }

    private suspend fun importLocked(context: Context, file: File): Boolean {
        val stores = AgentDataStores.stores(context)
        val values = when {
            !stores.deviceIdStore().current().isNullOrBlank() -> {
                Log.i(TAG, "$FILE_NAME ignored: this device is already enrolled")
                null
            }
            file.length() > MAX_BYTES -> {
                Log.w(TAG, "$FILE_NAME ignored: larger than $MAX_BYTES bytes")
                null
            }
            else -> parse(file.readText()).also {
                if (it == null) Log.w(TAG, "$FILE_NAME ignored: not JSON with a usable server address or token")
            }
        }
        if (values != null) save(context, stores, values)
        // Done with it either way: it may hold a token, and a bad file would only be read again at every start.
        if (!file.delete()) Log.w(TAG, "could not delete $FILE_NAME")
        return values != null
    }

    private suspend fun save(context: Context, stores: AgentDataStores.Stores, values: Values) {
        // The QR's Wi-Fi first, as the setup wizard joins it before anything else: the enroll needs the network.
        values.wifi?.let { wifi ->
            runCatching { ProvisioningWifi.join(context, wifi) }
                .onFailure { Log.w(TAG, "joining Wi-Fi ${wifi.ssid} failed; enrolling over the current network", it) }
        }
        // As on the QR path: the server first (so no check-in goes to the built-in placeholder), the org id before the
        // first enroll reports the hardware id, the Device Owner baseline, then the token.
        values.serverUrl?.let { url -> storeServer(url) { ServerConfigStore(context).save(it) } }
        AdminReceiver.setStableOrganizationId(context)
        applyBaselinePolicy(context)
        // A token that can't be saved throws (IOException): the file is then kept, and the next start tries again.
        values.enrollToken?.let { stores.enrollTokenStore().save(it) }
        Log.i(
            TAG,
            "imported $FILE_NAME (server: ${values.serverUrl != null}, token: ${values.enrollToken != null}, " +
                "wifi: ${values.wifi != null})",
        )
    }

    /**
     * Stores the (valid: [parse] checked it) server address with [save], which is false only when it couldn't be
     * written. That throws: the import stops before the token is saved, the file is kept, and the next start tries
     * again, so no token goes to the built-in placeholder.
     */
    internal fun storeServer(url: String, save: (String) -> Boolean) {
        if (!save(url)) throw IOException("the server address could not be stored")
    }

    /** The enrollment lock, for an import that must not overlap an enroll ([EnrollmentLock]). */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Enrollment {
        fun enrollmentLock(): EnrollmentLock
    }

    private fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        return dpm?.isDeviceOwnerApp(context.packageName) == true
    }
}
