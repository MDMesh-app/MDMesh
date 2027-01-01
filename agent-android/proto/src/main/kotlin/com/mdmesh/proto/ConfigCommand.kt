package com.mdmesh.proto

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Payload of `config.apply` (proto/payloads/config-apply.schema.json): the server-computed desired state of the
 * device's configuration. Every field defaults so a newer server can add keys freely.
 *
 * @property revision sha256 of the canonical document; reported back as `appliedConfigRevision` once applied.
 * @property policies only the keys the configuration manages (true = allowed/enabled).
 * @property kiosk present = ensure kiosk with this payload; absent = the configuration does not assert kiosk
 *   (exit only if the previously applied configuration did — see ConfigApplier).
 * @property location capture cadence (`passive`, `active`, or `off` since 1.4), see [DeviceAction.LOCATION_MODE].
 * @property connectivity (1.5) present = set the live-connection mode (`adaptive` or `alwaysOn`), the same modes as
 *   [DeviceAction.POWER_MODE]; absent = not managed, the device keeps its mode.
 */
@Serializable
data class ConfigApplyPayload(
    val revision: String = "",
    val configurationId: Int? = null,
    val policies: Map<String, Boolean> = emptyMap(),
    val kiosk: KioskApplyPayload? = null,
    val location: ConfigLocation? = null,
    val connectivity: ConfigConnectivity? = null,
    /** Null = server does not manage app permissions; empty = deliberately release all earlier overrides. */
    val appPermissions: List<ConfigAppPermissions>? = null,
    /** (1.14) Present = enforce OS system update policy and optional freeze periods; null = not managed. */
    val systemUpdate: ConfigSystemUpdate? = null,
    /** (1.14) Present = organization identity, lock-screen text, and support messages; null = not managed. */
    val organization: ConfigOrganization? = null,
    /** (1.14) Present = enforce device system and display settings; null = not managed. */
    val system: ConfigSystemSettings? = null,
    /**
     * (1.14) Present = enforce screen-lock password complexity (API 31+) and lock timeout (API 24+);
     * null = not managed.
     */
    val passwordPolicy: ConfigPasswordPolicy? = null,
    /** (1.14) Present = enforce global Private DNS mode and optional user lock (API 29+); null = not managed. */
    val privateDns: ConfigPrivateDns? = null,
    /** (1.15) Present = enforce connectivity check-in schedule window; null = not managed. */
    val checkInSchedule: ConfigCheckInSchedule? = null,
)

@Serializable
data class ConfigLocation(val mode: String = DeviceAction.LOCATION_PASSIVE)

@Serializable
data class ConfigConnectivity(val mode: String = DeviceAction.POWER_ADAPTIVE)

@Serializable
data class ConfigAppPermissions(
    val packageName: String,
    /** Exact Android runtime permission names mapped to `grant` or `deny`. */
    val permissions: Map<String, String> = emptyMap(),
)

@Serializable
data class ConfigSystemUpdate(
    val policy: String,
    @Serializable(with = StrictIntSerializer::class)
    val windowStart: Int? = null,
    @Serializable(with = StrictIntSerializer::class)
    val windowEnd: Int? = null,
    val freezePeriods: List<ConfigFreezePeriod>? = null,
)

@Serializable
data class ConfigFreezePeriod(
    val start: String,
    val end: String,
)

@Serializable
data class ConfigOrganization(
    val name: String? = null,
    val lockScreenInfo: String? = null,
    val shortSupportMessage: String? = null,
    val longSupportMessage: String? = null,
)

internal object StrictBooleanSerializer : KSerializer<Boolean> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("StrictBoolean", PrimitiveKind.BOOLEAN)

    override fun serialize(encoder: Encoder, value: Boolean) {
        encoder.encodeBoolean(value)
    }

    override fun deserialize(decoder: Decoder): Boolean {
        if (decoder !is JsonDecoder) {
            return decoder.decodeBoolean()
        }
        val element = decoder.decodeJsonElement()
        val parsed = if (element is JsonPrimitive && !element.isString) {
            when (element.content) {
                "true" -> true
                "false" -> false
                else -> null
            }
        } else {
            null
        }
        return parsed ?: throw SerializationException("Expected JSON boolean, got $element")
    }
}

internal object StrictStringSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("StrictString", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: String) {
        encoder.encodeString(value)
    }

    override fun deserialize(decoder: Decoder): String {
        if (decoder !is JsonDecoder) {
            return decoder.decodeString()
        }
        val element = decoder.decodeJsonElement()
        if (element is JsonPrimitive && element.isString) {
            return element.content
        }
        throw SerializationException("Expected JSON string, got $element")
    }
}

@Serializable
data class ConfigSystemSettings(
    @Serializable(with = StrictIntSerializer::class)
    val screenTimeout: Int? = null,
    @Serializable(with = StrictStringSerializer::class)
    val timeZone: String? = null,
    @Serializable(with = StrictBooleanSerializer::class)
    val autoTime: Boolean? = null,
    @Serializable(with = StrictBooleanSerializer::class)
    val autoBrightness: Boolean? = null,
    @Serializable(with = StrictIntSerializer::class)
    val brightness: Int? = null,
    @Serializable(with = StrictBooleanSerializer::class)
    val keepScreenOn: Boolean? = null,
)

@Serializable
data class ConfigPasswordPolicy(
    val complexity: String? = null,
    @Serializable(with = StrictIntSerializer::class)
    val maxTimeToLockSec: Int? = null,
)

@Serializable
data class ConfigPrivateDns(
    val mode: String,
    val host: String? = null,
    @Serializable(with = StrictBooleanSerializer::class)
    val lock: Boolean? = null,
)

/**
 * (1.15) Connectivity schedule section (`config.apply.checkInSchedule`).
 *
 * Uses [ConfigCheckInScheduleSerializer] so malformed schedule JSON never throws during
 * [ConfigApplyPayload] deserialization and cannot block unrelated configuration sections.
 */
@Serializable(with = ConfigCheckInScheduleSerializer::class)
data class ConfigCheckInSchedule(
    val window: DailyTimeWindow? = null,
    val malformed: Boolean = false,
)

internal object ConfigCheckInScheduleSerializer : KSerializer<ConfigCheckInSchedule> {
    private val allowedTopKeys = setOf("window")
    private val allowedWindowKeys = setOf("days", "startMinute", "endMinute")

    override val descriptor: SerialDescriptor = buildClassSerialDescriptor(
        "com.mdmesh.proto.ConfigCheckInSchedule",
    ) {
        element("window", DailyTimeWindow.serializer().descriptor, isOptional = true)
    }

    override fun serialize(encoder: Encoder, value: ConfigCheckInSchedule) {
        if (encoder !is JsonEncoder) {
            throw SerializationException("ConfigCheckInSchedule requires JSON encoding")
        }
        val payload = buildJsonObject {
            if (!value.malformed) {
                value.window?.let { w ->
                    put("window", encoder.json.encodeToJsonElement(DailyTimeWindow.serializer(), w))
                }
            }
        }
        encoder.encodeJsonElement(payload)
    }

    override fun deserialize(decoder: Decoder): ConfigCheckInSchedule {
        if (decoder !is JsonDecoder) {
            throw SerializationException("ConfigCheckInSchedule requires JSON decoding")
        }
        return decodeElement(decoder.json, decoder.decodeJsonElement())
    }

    private fun decodeElement(json: Json, element: JsonElement): ConfigCheckInSchedule {
        val obj = element as? JsonObject
        val strict = !json.configuration.ignoreUnknownKeys
        val windowObj = obj?.get("window") as? JsonObject
        val hasDisallowedKeys = strict && (
            (obj != null && obj.keys.any { it !in allowedTopKeys }) ||
                (windowObj != null && windowObj.keys.any { it !in allowedWindowKeys })
            )
        val decodedWindow = if (windowObj != null && !hasDisallowedKeys) {
            decodeWindowOrNull(json, windowObj)
        } else {
            null
        }
        return if (decodedWindow != null) {
            ConfigCheckInSchedule(window = decodedWindow, malformed = false)
        } else {
            ConfigCheckInSchedule(window = null, malformed = true)
        }
    }

    private fun decodeWindowOrNull(json: Json, windowObj: JsonObject): DailyTimeWindow? = try {
        json.decodeFromJsonElement(DailyTimeWindow.serializer(), windowObj)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** JSON-encoded into `CommandResult.detail` (proto/payloads/config-apply-result.schema.json). */
@Serializable
data class ConfigApplyResult(
    val revision: String,
    /** keys: `policies.<key>`, `kiosk`, `location`, `connectivity` → [ConfigOutcome] strings. */
    val outcomes: Map<String, String>,
)

object ConfigOutcome {
    const val APPLIED = "applied"
    const val UNSUPPORTED = "unsupported"
    fun failed(reason: String): String = "failed: $reason"

    /** 1.4: deliberately not applied now (e.g. Wi-Fi off while Wi-Fi is the only network); does not block. */
    fun deferred(reason: String): String = "deferred: $reason"
    fun isFailed(outcome: String): Boolean = outcome.startsWith("failed")
}
