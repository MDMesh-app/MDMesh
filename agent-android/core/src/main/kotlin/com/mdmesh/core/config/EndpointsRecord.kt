package com.mdmesh.core.config

import com.mdmesh.proto.ProtocolJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The addresses this agent may use to reach its server, and where the list came from. Stored beside `base_url` by
 * [ServerConfigStore.commit]; the address in use is always one of [endpoints].
 */
@Serializable
data class EndpointsRecord(val endpoints: List<String>, val source: Source) {

    enum class Source {
        /** The address baked into the build (nothing provisioned). */
        @SerialName("build") BUILD,
        /** Provisioning (the QR code, or an enrollment file). */
        @SerialName("qr") QR,
        /** Set over adb. */
        @SerialName("adb") ADB,
        /** The server's list. */
        @SerialName("server") SERVER,
    }

    /** True for 1 to [MAX] distinct entries, each already a normalised origin ([ServerUrls.normalize]). */
    fun validated(): Boolean =
        endpoints.size in 1..MAX && endpoints.distinct().size == endpoints.size &&
            endpoints.all { ServerUrls.normalize(it) == it }

    fun encode(): String = ProtocolJson.json.encodeToString(serializer(), this)

    companion object {
        const val MAX = 3

        /** The stored [raw] record, or null when it can't be read or isn't [validated]. */
        fun decode(raw: String): EndpointsRecord? =
            runCatching { ProtocolJson.json.decodeFromString(serializer(), raw) }.getOrNull()?.takeIf { it.validated() }
    }
}
