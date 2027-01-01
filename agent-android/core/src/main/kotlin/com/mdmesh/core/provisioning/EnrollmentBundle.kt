package com.mdmesh.core.provisioning

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.BaseBundle
import android.os.Bundle
import android.os.PersistableBundle
import androidx.core.content.IntentCompat
import com.mdmesh.core.config.ServerConfigStore
import com.mdmesh.core.store.AgentDataStores
import com.mdmesh.core.store.EnrollTokenStore

/**
 * Server address and single-use enrollment token carried in provisioning extras (QR
 * `PROVISIONING_ADMIN_EXTRAS_BUNDLE` or an intent's `Bundle` extras).
 *
 * Blank or whitespace-only values normalize to `null` so absent extras are always no-ops when
 * persisted.
 */
data class EnrollmentBundle(
    val serverUrl: String?,
    val enrollToken: String?,
) {

    /**
     * Persists a non-blank [serverUrl] via [ServerConfigStore], preserving its URL validation and
     * normalization rules. Absent or blank input is a no-op returning `false`.
     */
    fun saveServerUrl(serverConfigStore: ServerConfigStore): Boolean =
        serverUrl?.takeIf { it.isNotBlank() }?.let(serverConfigStore::save) ?: false

    /**
     * Persists a non-blank [enrollToken] via [EnrollTokenStore]. Absent or blank input is a no-op
     * returning `false`.
     */
    suspend fun saveEnrollToken(enrollTokenStore: EnrollTokenStore): Boolean {
        val token = enrollToken?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        enrollTokenStore.save(token)
        return true
    }

    /** Persists non-blank fields into [serverConfigStore] and [enrollTokenStore]. */
    suspend fun saveInto(
        serverConfigStore: ServerConfigStore,
        enrollTokenStore: EnrollTokenStore,
    ) {
        saveServerUrl(serverConfigStore)
        saveEnrollToken(enrollTokenStore)
    }

    /**
     * Persists non-blank fields using the application's stores. Only accesses [AgentDataStores]
     * when [enrollToken] is present so callers without a token avoid unneeded DataStore access.
     */
    suspend fun save(context: Context) {
        val appContext = context.applicationContext
        saveServerUrl(ServerConfigStore(appContext))
        if (!enrollToken.isNullOrBlank()) {
            saveEnrollToken(AgentDataStores.stores(appContext).enrollTokenStore())
        }
    }

    companion object {
        /** Key carrying the server base URL so one prebuilt APK serves any deployment. */
        const val EXTRA_SERVER_URL = "com.mdmesh.SERVER_URL"

        /** Key carrying the single-use enrollment token in provisioning extras. */
        const val EXTRA_ENROLL_TOKEN = "com.mdmesh.ENROLL_TOKEN"

        /** Parses provisioning extras from a [PersistableBundle]; blank strings become `null`. */
        fun from(bundle: PersistableBundle?): EnrollmentBundle = fromBase(bundle)

        /** Parses provisioning extras from a [Bundle]; blank strings become `null`. */
        fun from(bundle: Bundle?): EnrollmentBundle = fromBase(bundle)

        /** Extracts [DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE] from [intent]. */
        fun adminExtras(intent: Intent?): PersistableBundle? =
            intent?.let {
                IntentCompat.getParcelableExtra(
                    it,
                    DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE,
                    PersistableBundle::class.java,
                )
            }

        /** Parses [DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE] from [intent]. */
        fun fromProvisioningIntent(intent: Intent?): EnrollmentBundle = from(adminExtras(intent))

        private fun fromBase(bundle: BaseBundle?): EnrollmentBundle = EnrollmentBundle(
            serverUrl = bundle?.getString(EXTRA_SERVER_URL)?.trim()?.takeIf { it.isNotEmpty() },
            enrollToken = bundle?.getString(EXTRA_ENROLL_TOKEN)?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}
