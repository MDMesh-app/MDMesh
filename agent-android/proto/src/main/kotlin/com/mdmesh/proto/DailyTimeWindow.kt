package com.mdmesh.proto

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Rejects quoted numeric strings (such as `"60"`), floats, and out-of-Int32 numbers when decoding
 * JSON. `kotlinx.serialization`'s default `Int` serializer accepts quoted integer strings even
 * when `isLenient = false`, which would diverge from the server and web validators.
 */
internal object StrictIntSerializer : KSerializer<Int> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("StrictInt", PrimitiveKind.INT)

    override fun serialize(encoder: Encoder, value: Int) {
        encoder.encodeInt(value)
    }

    override fun deserialize(decoder: Decoder): Int {
        if (decoder !is JsonDecoder) {
            return decoder.decodeInt()
        }
        val element = decoder.decodeJsonElement()
        val parsed = if (element is JsonPrimitive && !element.isString) {
            element.content.toIntOrNull()
        } else {
            null
        }
        return parsed ?: throw SerializationException("Expected JSON integer, got $element")
    }
}

/**
 * Rejects quoted boolean strings (such as `"true"`) and numbers when decoding JSON.
 * `kotlinx.serialization`'s default `Boolean` serializer accepts quoted `"true"`/`"false"` even when
 * `isLenient = false`, which would diverge from the server and web validators.
 */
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
            element.booleanOrNull
        } else {
            null
        }
        return parsed ?: throw SerializationException("Expected JSON boolean, got $element")
    }
}

/**
 * A recurring daily time window in local device time, optionally restricted to ISO-8601 weekdays
 * (`1` = Monday .. `7` = Sunday). Pinned by `proto/vectors/daily-time-window.json`.
 *
 * When [startMinute] > [endMinute], the window wraps past midnight: the evening half
 * (`minuteOfDay >= startMinute`) matches [days] on the current day and the morning spillover half
 * (`minuteOfDay < endMinute`) matches [days] on the previous ISO weekday.
 */
@Serializable
data class DailyTimeWindow(
    @Serializable(with = StrictIntSerializer::class)
    val startMinute: Int,
    @Serializable(with = StrictIntSerializer::class)
    val endMinute: Int,
    val days: List<@Serializable(with = StrictIntSerializer::class) Int>? = null,
) {
    fun isValid(): Boolean {
        val validMinutes = startMinute in MIN_MINUTE..MAX_MINUTE &&
            endMinute in MIN_MINUTE..MAX_MINUTE &&
            startMinute != endMinute
        val validDays = days == null || (
            days.isNotEmpty() &&
                days.all { it in MIN_ISO_DAY..MAX_ISO_DAY } &&
                days.toSet().size == days.size
            )
        return validMinutes && validDays
    }

    fun contains(isoDayOfWeek: Int, minuteOfDay: Int): Boolean {
        if (!isValid() || isoDayOfWeek !in MIN_ISO_DAY..MAX_ISO_DAY || minuteOfDay !in MIN_MINUTE..MAX_MINUTE) {
            return false
        }
        return when {
            startMinute < endMinute -> minuteOfDay in startMinute until endMinute && matchesDay(isoDayOfWeek)
            minuteOfDay >= startMinute -> matchesDay(isoDayOfWeek)
            minuteOfDay < endMinute -> matchesDay(previousIsoDay(isoDayOfWeek))
            else -> false
        }
    }

    private fun matchesDay(isoDayOfWeek: Int): Boolean = days == null || isoDayOfWeek in days

    companion object {
        const val MIN_MINUTE: Int = 0
        const val MAX_MINUTE: Int = 1439
        const val MIN_ISO_DAY: Int = 1
        const val MAX_ISO_DAY: Int = 7

        private fun previousIsoDay(isoDayOfWeek: Int): Int =
            if (isoDayOfWeek == MIN_ISO_DAY) MAX_ISO_DAY else isoDayOfWeek - 1
    }
}
