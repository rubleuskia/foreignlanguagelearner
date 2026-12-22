package com.rubleuskia.foreignlanguagelearner.core.dictionary

import com.rubleuskia.foreignlanguagelearner.core.json.Iso8601DateSerializer
import com.rubleuskia.foreignlanguagelearner.core.json.UuidSerializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.util.UUID

/**
 * The dictionary file (`docs/dictionary.schema.json`, versions 1–3). Encoded like the Swift
 * `Codable` structs: optionals are omitted when null, except `translation.*` and `source.context`,
 * which iOS writes as explicit `null` so a language model can round-trip the file.
 */
@Serializable
data class DictionaryTransferDocument(
    val format: String,
    val schemaVersion: Int,
    @Serializable(with = Iso8601DateSerializer::class) val exportedAt: Instant,
    val entries: List<Entry>,
    val diagnostics: Diagnostics? = null,
    val readingVocabulary: ReadingVocabulary? = null,
) {
    @Serializable
    data class ReadingVocabulary(val tokenizerVersion: Int, val words: List<Word>) {
        @Serializable
        data class Word(
            val languageCode: String,
            val normalizedForm: String,
            @Serializable(with = Iso8601DateSerializer::class) val firstLearnedAt: Instant,
        )
    }

    @Serializable
    data class Entry(
        @Serializable(with = UuidSerializer::class) val id: UUID,
        val text: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val translation: Translation,
        val learningLevel: Int,
        @Serializable(with = Iso8601DateSerializer::class) val createdAt: Instant,
        val source: Source,
        val details: Details? = null,
        @Serializable(with = Iso8601DateSerializer::class) val levelChangedAt: Instant? = null,
    )

    @Serializable
    data class Details(
        val contextSelectedTranslationText: String? = null,
        val contextTranslationText: String? = null,
        @Serializable(with = Iso8601DateSerializer::class) val contextAnalysisUpdatedAt: Instant? = null,
        val wordHelpItems: List<WordHelpItem>,
        @Serializable(with = Iso8601DateSerializer::class) val wordHelpUpdatedAt: Instant? = null,
        val selectedSenseText: String? = null,
        val userNote: String? = null,
        @Serializable(with = UuidSerializer::class) val localSourceItemID: UUID? = null,
        val segmentIndex: Int? = null,
        val sourceTrackID: String? = null,
        val audioStart: Double? = null,
        val audioEnd: Double? = null,
        val phraseAudioStart: Double? = null,
        val phraseAudioEnd: Double? = null,
        val manualPhraseAudioStart: Double? = null,
        val manualPhraseAudioEnd: Double? = null,
        val manualAudioStart: Double? = null,
        val manualAudioEnd: Double? = null,
        val translationStatus: TranslationStatus,
        val translationErrorCode: String? = null,
    )

    /** All four keys are always written, `null` included. */
    @Serializable(with = TranslationSerializer::class)
    data class Translation(
        val text: String? = null,
        val baseText: String? = null,
        val origin: String? = null,
        val updatedAt: Instant? = null,
    )

    /** `context` is always written, `null` included. */
    @Serializable(with = SourceSerializer::class)
    data class Source(val id: UUID, val title: String, val context: Context? = null)

    @Serializable
    data class Context(val text: String, val selectionUTF16: Selection)

    @Serializable
    data class Selection(val location: Int, val length: Int)

    @Serializable
    data class Diagnostics(
        val appVersion: String,
        val operatingSystem: String,
        val polishDefinitionErrors: List<PolishLookupDiagnosticEvent>,
    )

    companion object {
        const val FORMAT = "foreign-language-learner.dictionary"
        const val SCHEMA_VERSION = 3
    }
}

/** Reads an optional string the way `decodeIfPresent(String.self)` does: absent and `null` are `null`, other types fail. */
private fun JsonObject.optionalString(key: String): String? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: throw SerializationException("Expected a string for '$key'.")
    if (!primitive.isString) throw SerializationException("Expected a string for '$key'.")
    return primitive.content
}

private fun JsonElement.asJsonObject(name: String): JsonObject =
    this as? JsonObject ?: throw SerializationException("Expected an object for $name.")

private fun nullableString(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

private fun Encoder.asJsonEncoder(): JsonEncoder =
    this as? JsonEncoder ?: throw SerializationException("The dictionary document encodes to JSON only.")

private fun Decoder.asJsonDecoder(): JsonDecoder =
    this as? JsonDecoder ?: throw SerializationException("The dictionary document decodes from JSON only.")

object TranslationSerializer : KSerializer<DictionaryTransferDocument.Translation> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("Translation") {
        element<String?>("text")
        element<String?>("baseText")
        element<String?>("origin")
        element<String?>("updatedAt")
    }

    override fun serialize(encoder: Encoder, value: DictionaryTransferDocument.Translation) {
        encoder.asJsonEncoder().encodeJsonElement(
            JsonObject(
                mapOf(
                    "text" to nullableString(value.text),
                    "baseText" to nullableString(value.baseText),
                    "origin" to nullableString(value.origin),
                    "updatedAt" to nullableString(value.updatedAt?.let(Iso8601DateSerializer::format)),
                ),
            ),
        )
    }

    override fun deserialize(decoder: Decoder): DictionaryTransferDocument.Translation {
        val obj = decoder.asJsonDecoder().decodeJsonElement().asJsonObject("translation")
        return DictionaryTransferDocument.Translation(
            text = obj.optionalString("text"),
            baseText = obj.optionalString("baseText"),
            origin = obj.optionalString("origin"),
            updatedAt = obj.optionalString("updatedAt")?.let(Iso8601DateSerializer::parse),
        )
    }
}

object SourceSerializer : KSerializer<DictionaryTransferDocument.Source> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("Source") {
        element<String>("id")
        element<String>("title")
        element<DictionaryTransferDocument.Context?>("context")
    }

    override fun serialize(encoder: Encoder, value: DictionaryTransferDocument.Source) {
        val json = encoder.asJsonEncoder()
        val context = value.context?.let {
            json.json.encodeToJsonElement(
                DictionaryTransferDocument.Context.serializer(),
                it,
            )
        }
        json.encodeJsonElement(
            JsonObject(
                mapOf(
                    "id" to JsonPrimitive(UuidSerializer.format(value.id)),
                    "title" to JsonPrimitive(value.title),
                    "context" to (context ?: JsonNull),
                ),
            ),
        )
    }

    override fun deserialize(decoder: Decoder): DictionaryTransferDocument.Source {
        val json = decoder.asJsonDecoder()
        val obj = json.decodeJsonElement().asJsonObject("source")
        val id = obj.optionalString("id") ?: throw SerializationException("Missing 'id' in source.")
        val title = obj.optionalString("title") ?: throw SerializationException("Missing 'title' in source.")
        val context = obj["context"]?.takeUnless { it is JsonNull }?.let {
            json.json.decodeFromJsonElement(DictionaryTransferDocument.Context.serializer(), it.jsonObject)
        }
        return DictionaryTransferDocument.Source(UuidSerializer.parse(id), title, context)
    }
}
