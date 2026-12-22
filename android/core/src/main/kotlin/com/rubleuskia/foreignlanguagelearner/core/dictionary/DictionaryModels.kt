package com.rubleuskia.foreignlanguagelearner.core.dictionary

import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSourceResolver
import com.rubleuskia.foreignlanguagelearner.core.json.Iso8601DateSerializer
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftDate
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.json.UuidSerializer
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.time.Instant
import java.util.UUID

@Serializable
enum class TranslationOrigin(val rawValue: String) {
    @SerialName("apple")
    APPLE("apple"),

    @SerialName("manual")
    MANUAL("manual"),

    @SerialName("imported")
    IMPORTED("imported"),

    @SerialName("openAI")
    OPEN_AI("openAI"),
    ;

    companion object {
        fun fromRawValue(rawValue: String): TranslationOrigin? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

/** Retained for v2/v3 dictionary backup compatibility. No live lookup remains. */
@Serializable
data class PolishDictionaryMeaning(
    val id: String,
    val definition: String,
    val examples: List<String>,
    val usageLabels: List<String>,
)

@Serializable
data class PolishDictionaryResult(
    val requestedWord: String,
    val headword: String,
    val resolvedFromForm: String? = null,
    val partOfSpeech: String? = null,
    val meanings: List<PolishDictionaryMeaning>,
    val sourceURL: String,
    val revisionID: Int? = null,
    @Serializable(with = Iso8601DateSerializer::class) val fetchedAt: Instant,
    val formOfLemma: String? = null,
)

@Serializable
data class WordHelpItem(
    val sourceText: String,
    val translationText: String,
    val isGrammarWord: Boolean,
    val polishDictionaryResult: PolishDictionaryResult? = null,
)

@Serializable
data class PolishLookupDiagnosticEvent(
    @Serializable(with = Iso8601DateSerializer::class) val timestamp: Instant,
    val operation: String,
    val word: String,
    val preferredLemma: String? = null,
    @Serializable(with = UuidSerializer::class) val entryID: UUID? = null,
    val errorType: String,
    val errorDomain: String,
    val errorCode: Int,
    val message: String,
)

/** Read-only compatibility adapter for `polish-definition-errors.json`; nothing writes events any more. */
class PolishLookupDiagnosticLog(private val file: File) {
    fun events(): List<PolishLookupDiagnosticEvent> {
        if (!file.isFile) return emptyList()
        return runCatching {
            SwiftJson.decode(ListSerializer(PolishLookupDiagnosticEvent.serializer()), file.readBytes())
        }.getOrDefault(emptyList())
    }

    companion object {
        const val FILE_NAME = "polish-definition-errors.json"
    }
}

object DictionaryText {
    /** `DictionaryEntry.normalized`: whitespace runs collapsed to one space, ends trimmed. */
    fun normalized(text: String): String = SwiftText.collapseWhitespace(text)
}

/** `ReadVocabularyWord.key`: the JSON array `[language, form]`, unambiguous even when strings contain separators. */
object ReadingVocabularyKey {
    fun of(language: String, form: String): String =
        SwiftJson.encode(ListSerializer(String.serializer()), listOf(language, form), SwiftJson.Format.compact)
}

/**
 * Everything a dictionary entry stores, as an immutable value the transfer and backup logic reads and
 * rewrites. The data layer maps its entity to and from this record.
 */
data class DictionaryEntryRecord(
    val id: UUID,
    val text: String,
    val sourceItemID: UUID,
    val sourceTitle: String,
    val segmentIndex: Int? = null,
    val createdAt: Instant,
    val sourceLanguageCode: String = "pl",
    val targetLanguageCode: String = "ru",
    val translationText: String? = null,
    val translationOriginRaw: String? = null,
    val translationStatus: TranslationStatus = TranslationStatus.PENDING,
    val translationErrorCode: String? = null,
    val translationUpdatedAt: Instant? = null,
    val translationRevision: Int = 0,
    val learningLevel: Int = 1,
    val levelChangedAt: Instant? = null,
    val localSourceItemID: UUID? = null,
    val audioStart: Double? = null,
    val audioEnd: Double? = null,
    val phraseAudioStart: Double? = null,
    val phraseAudioEnd: Double? = null,
    val manualPhraseAudioStart: Double? = null,
    val manualPhraseAudioEnd: Double? = null,
    val manualAudioStart: Double? = null,
    val manualAudioEnd: Double? = null,
    val sourceTrackID: String? = null,
    val contextText: String? = null,
    val contextSelectionLocation: Int? = null,
    val contextSelectionLength: Int? = null,
    val contextSelectedTranslationText: String? = null,
    val contextTranslationText: String? = null,
    val contextAnalysisUpdatedAt: Instant? = null,
    val contextAnalysisRevision: Int = 0,
    val wordHelpItems: List<WordHelpItem> = emptyList(),
    val wordHelpUpdatedAt: Instant? = null,
    val selectedSenseText: String? = null,
    val userNote: String? = null,
) {
    val translationOrigin: TranslationOrigin? get() = translationOriginRaw?.let(TranslationOrigin::fromRawValue)

    val hasTranslation: Boolean
        get() = translationText?.let { SwiftText.trimWhitespaceAndNewlines(it).isNotEmpty() } == true

    /** The fields the phrase audio resolver reads. */
    fun phraseAudioEntry(): PhraseAudioSourceResolver.EntrySnapshot = PhraseAudioSourceResolver.EntrySnapshot(
        text = text,
        localSourceItemID = localSourceItemID,
        sourceItemID = sourceItemID,
        sourceTrackID = sourceTrackID,
        segmentIndex = segmentIndex,
        audioStart = audioStart,
        audioEnd = audioEnd,
        phraseAudioStart = phraseAudioStart,
        phraseAudioEnd = phraseAudioEnd,
        manualAudioStart = manualAudioStart,
        manualAudioEnd = manualAudioEnd,
        manualPhraseAudioStart = manualPhraseAudioStart,
        manualPhraseAudioEnd = manualPhraseAudioEnd,
    )

    companion object {
        /** `DictionaryEntry(text:item:segmentIndex:context:audioStart:audioEnd:sourceTrackID:)`; `copy` sets a fixed id or date. */
        fun new(
            text: String,
            sourceItemID: UUID,
            sourceTitle: String,
            sourceLanguageCode: String,
            segmentIndex: Int? = null,
            contextText: String? = null,
            contextSelectionLocation: Int? = null,
            contextSelectionLength: Int? = null,
            audioStart: Double? = null,
            audioEnd: Double? = null,
            sourceTrackID: String? = null,
        ): DictionaryEntryRecord = DictionaryEntryRecord(
            id = UUID.randomUUID(),
            text = DictionaryText.normalized(text),
            sourceItemID = sourceItemID,
            sourceTitle = sourceTitle,
            segmentIndex = segmentIndex,
            createdAt = Instant.now(),
            levelChangedAt = SwiftDate.DISTANT_PAST,
            sourceLanguageCode = sourceLanguageCode,
            localSourceItemID = sourceItemID,
            audioStart = audioStart,
            audioEnd = audioEnd,
            sourceTrackID = sourceTrackID,
            contextText = contextText,
            contextSelectionLocation = contextSelectionLocation,
            contextSelectionLength = contextSelectionLength,
        )
    }
}
