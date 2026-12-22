package com.rubleuskia.foreignlanguagelearner.core.json

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.util.UUID

/**
 * Swift encodes `[UUID: Int]` as a flat array `["<uuid>", 1, "<uuid>", 2]` because `UUID` is
 * neither a string nor an integer key. The learning checkpoint stores two such dictionaries.
 */
object UuidIntMapSerializer : KSerializer<Map<UUID, Int>> {
    private val delegate = ListSerializer(JsonPrimitive.serializer())

    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: Map<UUID, Int>) {
        val flat = value.flatMap { (id, count) ->
            listOf(
                JsonPrimitive(UuidSerializer.format(id)),
                JsonPrimitive(count),
            )
        }
        encoder.encodeSerializableValue(delegate, flat)
    }

    override fun deserialize(decoder: Decoder): Map<UUID, Int> {
        val flat = decoder.decodeSerializableValue(delegate)
        if (flat.size % 2 != 0) throw SerializationException("Expected an even number of elements in a keyed array.")
        val result = LinkedHashMap<UUID, Int>()
        for (index in flat.indices step 2) {
            val key = flat[index]
            if (!key.isString) throw SerializationException("Expected a UUID string key.")
            val value = flat[index + 1].intOrNull ?: throw SerializationException("Expected an integer value.")
            result[UuidSerializer.parse(key.content)] = value
        }
        return result
    }
}
