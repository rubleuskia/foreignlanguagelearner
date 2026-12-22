package com.rubleuskia.foreignlanguagelearner.core.json

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.util.Locale
import java.util.UUID

/**
 * Swift `UUID` in JSON: written in upper case (`uuidString`), read in any case (`UUID(uuidString:)`).
 */
object UuidSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("SwiftUUID", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(format(value))

    override fun deserialize(decoder: Decoder): UUID = parse(decoder.decodeString())

    fun format(value: UUID): String = value.toString().uppercase(Locale.ROOT)

    private val canonical = Regex("[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}")

    /** `UUID(uuidString:)`: exactly the 8-4-4-4-12 hexadecimal form; `java.util.UUID.fromString` is looser. */
    fun parseOrNull(text: String): UUID? = if (canonical.matches(text)) UUID.fromString(text) else null

    fun parse(text: String): UUID = parseOrNull(text) ?: throw IllegalArgumentException("Invalid UUID string: $text")
}
