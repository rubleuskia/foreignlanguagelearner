package com.rubleuskia.foreignlanguagelearner.core.json

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * The dictionary file's dates: written like `ISO8601DateFormatter` with `.withInternetDateTime` and
 * `.withFractionalSeconds` (three fraction digits, rounded, `Z`), read with fractional seconds or
 * whole seconds, with `Z` or a numeric offset — the two formatters the iOS importer tries in turn — and rounded to the
 * millisecond like every date the app stores ([roundedToMilliseconds]).
 */
object Iso8601DateSerializer : KSerializer<Instant> {
    private val writer = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    private val accepted = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,6})?(Z|[+-]\d{2}:\d{2})""")

    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Iso8601Date", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(format(value))

    override fun deserialize(decoder: Decoder): Instant = parse(decoder.decodeString())

    fun format(value: Instant): String = writer.format(value.roundedToMilliseconds())

    fun parseOrNull(text: String): Instant? {
        if (!accepted.matches(text)) return null
        return try {
            OffsetDateTime.parse(text).toInstant().roundedToMilliseconds()
        } catch (_: DateTimeParseException) {
            null
        }
    }

    fun parse(text: String): Instant = parseOrNull(text) ?: throw SerializationException("Invalid ISO 8601 date: $text")
}
