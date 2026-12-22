package com.rubleuskia.foreignlanguagelearner.core.dictionary

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** The `JSONSerialization` round trips the iOS tests use to corrupt a document one field at a time. */
object JsonMutation {
    fun parse(data: ByteArray): JsonObject = Json.parseToJsonElement(data.toString(Charsets.UTF_8)).jsonObject

    fun bytes(element: JsonElement): ByteArray = Json.encodeToString(
        JsonElement.serializer(),
        element,
    ).toByteArray(Charsets.UTF_8)

    fun JsonObject.with(key: String, value: JsonElement?): JsonObject =
        JsonObject(if (value == null) this - key else this + (key to value))

    fun JsonObject.obj(key: String): JsonObject = getValue(key).jsonObject

    fun JsonObject.array(key: String): JsonArray = getValue(key).jsonArray

    fun JsonArray.replacing(index: Int, value: JsonElement): JsonArray = JsonArray(
        toMutableList().also { it[index] = value },
    )
}
