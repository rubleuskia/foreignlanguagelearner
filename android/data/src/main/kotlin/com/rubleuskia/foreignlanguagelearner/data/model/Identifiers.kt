package com.rubleuskia.foreignlanguagelearner.data.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.util.UUID

/** The uppercase form Foundation's `UUID.uuidString` uses: folder names and JSON values match iOS byte for byte. */
fun UUID.iosString(): String = toString().uppercase()

fun uuidOrNull(value: String): UUID? = runCatching { UUID.fromString(value) }.getOrNull()

// TODO(phase1): replace with the core serializer once the shared JSON models land.
object UuidSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("UUID", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.iosString())
    override fun deserialize(decoder: Decoder): UUID = UUID.fromString(decoder.decodeString())
}
