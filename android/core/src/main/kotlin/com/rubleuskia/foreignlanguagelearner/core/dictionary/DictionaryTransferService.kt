package com.rubleuskia.foreignlanguagelearner.core.dictionary

import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.json.UuidSerializer
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import kotlinx.serialization.SerializationException
import java.time.Instant
import java.util.UUID

enum class DictionaryImportMode(val title: String) {
    MERGE("Merge dictionary"),
    RESTORE("Restore backup"),
    TRANSLATIONS("Update translations only"),
}

data class DictionaryImportPreview(
    val document: DictionaryTransferDocument,
    val mode: DictionaryImportMode,
    val additions: Int,
    val translationChanges: Int,
    val unchanged: Int,
    val conflicts: Int,
    val skipped: Int,
    val restorations: Int = 0,
    val vocabularyAdditions: Int = 0,
    val vocabularyDuplicates: Int = 0,
    /** Reading vocabulary keys with their first-learned dates at preview time; the plan refuses to run on a changed set. */
    val vocabularySnapshot: Map<String, Instant>? = null,
)

/** A reading-vocabulary group the import inserts as one batch. */
data class ReadingWordGroup(val language: String, val date: Instant)

/**
 * What an import writes, computed without touching storage: the data layer persists the records,
 * updates the word dates, inserts the groups and saves in one transaction, or rolls everything back.
 */
data class DictionaryImportPlan(
    val updated: List<DictionaryEntryRecord>,
    val inserted: List<DictionaryEntryRecord>,
    val pendingIDs: List<UUID>,
    val wordDateUpdates: Map<String, Instant>,
    val wordAdditions: Map<ReadingWordGroup, Set<String>>,
)

sealed class DictionaryTransferError(val message: LocalizableMessage) {
    constructor(key: String) : this(LocalizableMessage(key))

    object TooLarge : DictionaryTransferError("Backup exceeds the size limit (20 MiB for v1/v2; 64 MiB for v3).")
    object InvalidFormat : DictionaryTransferError("This is not a Foreign Language Learner dictionary file.")
    object UnsupportedVersion : DictionaryTransferError("This dictionary file version is not supported.")
    object TooManyEntries : DictionaryTransferError("Dictionary file contains more than 50,000 entries.")
    object DuplicateID : DictionaryTransferError("Dictionary file contains duplicate entry IDs.")
    class InvalidEntry(message: LocalizableMessage) : DictionaryTransferError(message)
}

class DictionaryTransferException(val error: DictionaryTransferError, cause: Throwable? = null) :
    Exception(error.message.toString(), cause),
    LocalizableFailure {
    override val text: LocalizableMessage get() = error.message
}

object DictionaryTransferService {
    const val MAXIMUM_BYTES_V3 = 64 * 1_024 * 1_024
    const val MAXIMUM_BYTES_LEGACY = 20 * 1_024 * 1_024
    const val MAXIMUM_ENTRIES = 50_000
    const val MAXIMUM_WORDS = 500_000
    const val MAXIMUM_WORD_BYTES = 32 * 1_024 * 1_024
    private const val MAXIMUM_TEXT_BYTES = 65_536
    private const val MAXIMUM_LANGUAGE_LENGTH = 64
    private const val MAXIMUM_TITLE_LENGTH = 500
    private const val MAXIMUM_CONTEXT_LENGTH = 2_000
    private const val MAXIMUM_WORD_HELP_ITEMS = 2_000
    private const val MAXIMUM_TRACK_ID_BYTES = 500
    private val LEVELS = 1..4
    private val SUPPORTED_VERSIONS = 1..3

    fun export(
        entries: List<DictionaryEntryRecord>,
        includeContext: Boolean,
        readingWords: List<DictionaryTransferDocument.ReadingVocabulary.Word> = emptyList(),
        diagnosticEvents: List<PolishLookupDiagnosticEvent> = emptyList(),
        appVersion: String = "unknown",
        operatingSystem: String = "unknown",
        now: Instant = Instant.now(),
    ): ByteArray {
        val exported = entries.sortedWith(compareBy { UuidSerializer.format(it.id) }).map { entry ->
            val translation = clean(entry.translationText)
            val location = entry.contextSelectionLocation
            val length = entry.contextSelectionLength
            val contextText = entry.contextText
            val context = if (includeContext && contextText != null && location != null && length != null) {
                DictionaryTransferDocument.Context(contextText, DictionaryTransferDocument.Selection(location, length))
            } else {
                null
            }
            DictionaryTransferDocument.Entry(
                id = entry.id,
                text = entry.text,
                sourceLanguage = entry.sourceLanguageCode,
                targetLanguage = entry.targetLanguageCode,
                translation = DictionaryTransferDocument.Translation(
                    text = translation,
                    baseText = translation,
                    origin = if (translation == null) null else entry.translationOriginRaw,
                    updatedAt = if (translation == null) null else entry.translationUpdatedAt,
                ),
                learningLevel = entry.learningLevel,
                createdAt = entry.createdAt,
                source = DictionaryTransferDocument.Source(entry.sourceItemID, entry.sourceTitle, context),
                details = DictionaryTransferDocument.Details(
                    contextSelectedTranslationText = entry.contextSelectedTranslationText,
                    contextTranslationText = entry.contextTranslationText,
                    contextAnalysisUpdatedAt = entry.contextAnalysisUpdatedAt,
                    wordHelpItems = entry.wordHelpItems,
                    wordHelpUpdatedAt = entry.wordHelpUpdatedAt,
                    selectedSenseText = entry.selectedSenseText,
                    userNote = entry.userNote,
                    localSourceItemID = entry.localSourceItemID,
                    segmentIndex = entry.segmentIndex,
                    sourceTrackID = entry.sourceTrackID,
                    audioStart = entry.audioStart,
                    audioEnd = entry.audioEnd,
                    phraseAudioStart = entry.phraseAudioStart,
                    phraseAudioEnd = entry.phraseAudioEnd,
                    manualPhraseAudioStart = entry.manualPhraseAudioStart,
                    manualPhraseAudioEnd = entry.manualPhraseAudioEnd,
                    manualAudioStart = entry.manualAudioStart,
                    manualAudioEnd = entry.manualAudioEnd,
                    translationStatus = entry.translationStatus,
                    translationErrorCode = entry.translationErrorCode,
                ),
                levelChangedAt = entry.levelChangedAt,
            )
        }
        val document = DictionaryTransferDocument(
            format = DictionaryTransferDocument.FORMAT,
            schemaVersion = DictionaryTransferDocument.SCHEMA_VERSION,
            exportedAt = now,
            entries = exported,
            diagnostics = DictionaryTransferDocument.Diagnostics(appVersion, operatingSystem, diagnosticEvents),
            readingVocabulary = DictionaryTransferDocument.ReadingVocabulary(
                tokenizerVersion = VocabularyTokenizer.VERSION,
                words = readingWords.sortedWith(
                    compareBy<DictionaryTransferDocument.ReadingVocabulary.Word, String>(
                        SwiftJson::compareByCodePoints,
                    ) { it.languageCode }.thenBy(SwiftJson::compareByCodePoints) { it.normalizedForm },
                ),
            ),
        )
        val data = encode(document)
        // Never produce a backup that our own importer would reject.
        decode(data)
        return data
    }

    /** The iOS writer: pretty printed, sorted keys, unescaped slashes. */
    fun encode(document: DictionaryTransferDocument): ByteArray =
        SwiftJson.encodeToBytes(DictionaryTransferDocument.serializer(), document, SwiftJson.Format.portable)

    fun decode(data: ByteArray): DictionaryTransferDocument {
        if (data.size > MAXIMUM_BYTES_V3) throw DictionaryTransferException(DictionaryTransferError.TooLarge)
        val document = try {
            SwiftJson.decode(DictionaryTransferDocument.serializer(), data)
        } catch (error: SerializationException) {
            throw unreadable(error)
        } catch (error: IllegalArgumentException) {
            throw unreadable(error)
        }
        if (document.format != DictionaryTransferDocument.FORMAT) {
            throw DictionaryTransferException(
                DictionaryTransferError.InvalidFormat,
            )
        }
        if (document.schemaVersion !in SUPPORTED_VERSIONS) {
            throw DictionaryTransferException(
                DictionaryTransferError.UnsupportedVersion,
            )
        }
        if (document.schemaVersion < DictionaryTransferDocument.SCHEMA_VERSION && data.size > MAXIMUM_BYTES_LEGACY) {
            throw DictionaryTransferException(DictionaryTransferError.TooLarge)
        }
        if (document.schemaVersion == DictionaryTransferDocument.SCHEMA_VERSION) {
            validateVocabulary(document.readingVocabulary)
        } else if (document.readingVocabulary != null) {
            throw invalidEntry("Reading vocabulary requires backup v3")
        }
        if (document.entries.size > MAXIMUM_ENTRIES) {
            throw DictionaryTransferException(
                DictionaryTransferError.TooManyEntries,
            )
        }
        if (document.entries.map { it.id }.toSet().size != document.entries.size) {
            throw DictionaryTransferException(DictionaryTransferError.DuplicateID)
        }
        for (entry in document.entries) {
            if (document.schemaVersion >= 2 && entry.details == null) {
                throw invalidEntry(
                    "Invalid dictionary entry %@: missing backup details",
                    UuidSerializer.format(entry.id),
                )
            }
            validate(entry)
        }
        return document
    }

    private fun validateVocabulary(vocabulary: DictionaryTransferDocument.ReadingVocabulary?) {
        if (vocabulary == null || vocabulary.tokenizerVersion != VocabularyTokenizer.VERSION || vocabulary.words.size > MAXIMUM_WORDS) {
            throw invalidEntry("Invalid reading vocabulary version or count")
        }
        val keys = HashSet<String>()
        var bytes = 0L
        for (word in vocabulary.words) {
            bytes += word.languageCode.toByteArray(Charsets.UTF_8).size + word.normalizedForm.toByteArray(Charsets.UTF_8).size
            if (bytes > MAXIMUM_WORD_BYTES) throw DictionaryTransferException(DictionaryTransferError.TooLarge)
            val language = runCatching { VocabularyTokenizer.language(word.languageCode) }.getOrNull()
            if (language != word.languageCode || VocabularyTokenizer.normalized(word.normalizedForm) != word.normalizedForm) {
                throw invalidEntry("Invalid reading vocabulary language, form or date")
            }
            val tokens = VocabularyTokenizer.occurrences(word.normalizedForm)
            val whole = Utf16Range(0, word.normalizedForm.length)
            if (tokens.size != 1 || tokens[0].rangeUTF16 != whole ||
                !keys.add(ReadingVocabularyKey.of(word.languageCode, word.normalizedForm))
            ) {
                throw invalidEntry("Invalid or duplicate reading vocabulary form")
            }
        }
    }

    fun preview(
        document: DictionaryTransferDocument,
        mode: DictionaryImportMode,
        existing: List<DictionaryEntryRecord>,
        existingVocabulary: Map<String, Instant>? = null,
    ): DictionaryImportPreview {
        val local = existing.associateBy { it.id }
        var additions = 0
        var changes = 0
        var unchanged = 0
        var conflicts = 0
        var skipped = 0
        var restorations = 0
        for (incoming in document.entries) {
            val current = local[incoming.id]
            if (current == null) {
                if (mode != DictionaryImportMode.TRANSLATIONS) additions += 1 else skipped += 1
                continue
            }
            if (!sameIdentity(current, incoming)) {
                conflicts += 1
                continue
            }
            if (mode == DictionaryImportMode.RESTORE) {
                restorations += 1
                continue
            }
            val proposed = clean(incoming.translation.text)
            if (proposed == null || proposed == current.translationText) {
                unchanged += 1
                continue
            }
            val base = clean(incoming.translation.baseText)
            if (base != null && base != current.translationText) conflicts += 1 else changes += 1
        }
        var result = DictionaryImportPreview(
            document = document,
            mode = mode,
            additions = additions,
            translationChanges = changes,
            unchanged = unchanged,
            conflicts = conflicts,
            skipped = skipped,
            restorations = restorations,
        )
        if (existingVocabulary != null) {
            result = result.copy(vocabularySnapshot = existingVocabulary)
            val words = document.readingVocabulary?.words
            if (mode != DictionaryImportMode.TRANSLATIONS && words != null) {
                val vocabularyAdditions = words.count {
                    existingVocabulary[ReadingVocabularyKey.of(it.languageCode, it.normalizedForm)] == null
                }
                result = result.copy(vocabularyAdditions = vocabularyAdditions, vocabularyDuplicates = words.size - vocabularyAdditions)
            }
        }
        return result
    }

    /**
     * The pure half of `apply`: `existing` are all stored entries, `localWords` every known reading
     * word with its first-learned date (rows and batches), `persistedWordKeys` the rows that can
     * take a date update. Throws `ReadingVocabularyError.changed` when the vocabulary moved since the preview.
     */
    fun plan(
        preview: DictionaryImportPreview,
        existing: List<DictionaryEntryRecord>,
        localWords: Map<String, Instant> = emptyMap(),
        persistedWordKeys: Set<String> = emptySet(),
        now: Instant = Instant.now(),
    ): DictionaryImportPlan {
        val document = preview.document
        val readingWords = if (document.schemaVersion == DictionaryTransferDocument.SCHEMA_VERSION &&
            preview.mode != DictionaryImportMode.TRANSLATIONS
        ) {
            document.readingVocabulary?.words
        } else {
            null
        }
        val snapshot = preview.vocabularySnapshot
        if (readingWords != null && snapshot != null && snapshot != localWords) {
            throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
        }
        val dateUpdates = LinkedHashMap<String, Instant>()
        val additions = LinkedHashMap<ReadingWordGroup, MutableSet<String>>()
        for (word in readingWords ?: emptyList()) {
            val key = ReadingVocabularyKey.of(word.languageCode, word.normalizedForm)
            val current = localWords[key]
            if (current != null && current <= word.firstLearnedAt) continue
            if (key in persistedWordKeys) {
                dateUpdates[key] = word.firstLearnedAt
            } else {
                additions.getOrPut(
                    ReadingWordGroup(word.languageCode, word.firstLearnedAt),
                ) { LinkedHashSet() }.add(word.normalizedForm)
            }
        }
        val local = existing.associateBy { it.id }
        val updated = ArrayList<DictionaryEntryRecord>()
        val inserted = ArrayList<DictionaryEntryRecord>()
        val pending = ArrayList<UUID>()
        for (incoming in document.entries) {
            val current = local[incoming.id]
            if (current != null) {
                if (!sameIdentity(current, incoming)) continue
                if (preview.mode == DictionaryImportMode.RESTORE) {
                    val restored = restored(incoming, current, now)
                    updated.add(restored)
                    if (restored.translationStatus == TranslationStatus.PENDING) pending.add(restored.id)
                    continue
                }
                val proposed = clean(incoming.translation.text)
                if (proposed == null || proposed == current.translationText) continue
                val base = clean(incoming.translation.baseText)
                if (base != null && base != current.translationText) continue
                updated.add(
                    current.copy(
                        translationText = proposed,
                        translationOriginRaw = TranslationOrigin.IMPORTED.rawValue,
                        translationStatus = TranslationStatus.READY,
                        translationUpdatedAt = now,
                        translationRevision = current.translationRevision + 1,
                    ),
                )
            } else if (preview.mode != DictionaryImportMode.TRANSLATIONS) {
                val entry = restored(incoming, imported(incoming), now)
                inserted.add(entry)
                if (entry.translationStatus == TranslationStatus.PENDING) pending.add(entry.id)
            }
        }
        return DictionaryImportPlan(updated, inserted, pending, dateUpdates, additions)
    }

    /** `DictionaryEntry(id:text:sourceItemID:...)`: the row an imported entry starts from before `restore`. */
    private fun imported(incoming: DictionaryTransferDocument.Entry): DictionaryEntryRecord {
        val translation = clean(incoming.translation.text)
        val context = incoming.source.context
        return DictionaryEntryRecord(
            id = incoming.id,
            text = DictionaryText.normalized(incoming.text),
            sourceItemID = incoming.source.id,
            sourceTitle = incoming.source.title,
            createdAt = incoming.createdAt,
            sourceLanguageCode = incoming.sourceLanguage,
            targetLanguageCode = incoming.targetLanguage,
            translationText = translation,
            translationOriginRaw = if (translation == null) null else TranslationOrigin.IMPORTED.rawValue,
            translationStatus = if (translation == null) TranslationStatus.PENDING else TranslationStatus.READY,
            translationUpdatedAt = incoming.translation.updatedAt,
            learningLevel = incoming.learningLevel.coerceIn(LEVELS),
            contextText = context?.text,
            contextSelectionLocation = context?.selectionUTF16?.location,
            contextSelectionLength = context?.selectionUTF16?.length,
        )
    }

    /** `restore(_:to:)`: the incoming entry replaces every portable field; requests cannot survive a restore. */
    fun restored(
        incoming: DictionaryTransferDocument.Entry,
        entry: DictionaryEntryRecord,
        now: Instant = Instant.now(),
    ): DictionaryEntryRecord {
        val context = incoming.source.context
        val details = incoming.details
        var result = entry.copy(
            translationRevision = entry.translationRevision + 1,
            contextAnalysisRevision = entry.contextAnalysisRevision + 1,
            text = DictionaryText.normalized(incoming.text),
            sourceLanguageCode = incoming.sourceLanguage,
            targetLanguageCode = incoming.targetLanguage,
            sourceItemID = incoming.source.id,
            sourceTitle = incoming.source.title,
            createdAt = incoming.createdAt,
            translationText = clean(incoming.translation.text),
            translationOriginRaw = incoming.translation.origin,
            translationUpdatedAt = incoming.translation.updatedAt,
            learningLevel = incoming.learningLevel,
            levelChangedAt = incoming.levelChangedAt ?: now,
            contextText = context?.text,
            contextSelectionLocation = context?.selectionUTF16?.location,
            contextSelectionLength = context?.selectionUTF16?.length,
        )
        result = if (details != null) {
            result.copy(
                contextSelectedTranslationText = details.contextSelectedTranslationText,
                contextTranslationText = details.contextTranslationText,
                contextAnalysisUpdatedAt = details.contextAnalysisUpdatedAt,
                wordHelpItems = details.wordHelpItems,
                wordHelpUpdatedAt = details.wordHelpUpdatedAt,
                selectedSenseText = details.selectedSenseText,
                userNote = details.userNote,
                localSourceItemID = details.localSourceItemID,
                segmentIndex = details.segmentIndex,
                sourceTrackID = details.sourceTrackID,
                audioStart = details.audioStart,
                audioEnd = details.audioEnd,
                phraseAudioStart = details.phraseAudioStart,
                phraseAudioEnd = details.phraseAudioEnd,
                manualPhraseAudioStart = details.manualPhraseAudioStart,
                manualPhraseAudioEnd = details.manualPhraseAudioEnd,
                manualAudioStart = details.manualAudioStart,
                manualAudioEnd = details.manualAudioEnd,
                translationStatus = details.translationStatus,
                translationErrorCode = details.translationErrorCode,
            )
        } else {
            result.copy(
                phraseAudioStart = null,
                phraseAudioEnd = null,
                manualPhraseAudioStart = null,
                manualPhraseAudioEnd = null,
                manualAudioStart = null,
                manualAudioEnd = null,
                translationStatus = if (result.hasTranslation) TranslationStatus.READY else TranslationStatus.PENDING,
            )
        }
        // Requests cannot survive a restore; usable translations are immediately ready.
        return when {
            result.hasTranslation -> result.copy(
                translationStatus = TranslationStatus.READY,
                translationErrorCode = null,
            )
            result.translationStatus == TranslationStatus.TRANSLATING || result.translationStatus == TranslationStatus.READY ->
                result.copy(translationStatus = TranslationStatus.PENDING, translationErrorCode = null)
            else -> result
        }
    }

    private fun sameIdentity(current: DictionaryEntryRecord, incoming: DictionaryTransferDocument.Entry): Boolean =
        current.text == incoming.text && current.sourceLanguageCode == incoming.sourceLanguage &&
            current.targetLanguageCode == incoming.targetLanguage

    private fun validate(entry: DictionaryTransferDocument.Entry) {
        val id = UuidSerializer.format(entry.id)
        if (SwiftText.trimWhitespaceAndNewlines(entry.text).isEmpty() || utf8Count(entry.text) > MAXIMUM_TEXT_BYTES) {
            throw invalidEntry("Invalid dictionary entry %@: invalid original text", id)
        }
        if (entry.learningLevel !in LEVELS) throw invalidEntry("Invalid dictionary entry %@: invalid level", id)
        if (entry.sourceLanguage.isEmpty() || SwiftText.scalarCount(entry.sourceLanguage) > MAXIMUM_LANGUAGE_LENGTH ||
            entry.targetLanguage.isEmpty() || SwiftText.scalarCount(entry.targetLanguage) > MAXIMUM_LANGUAGE_LENGTH
        ) {
            throw invalidEntry("Invalid dictionary entry %@: invalid language", id)
        }
        if (SwiftText.scalarCount(entry.source.title) > MAXIMUM_TITLE_LENGTH) {
            throw invalidEntry("Invalid dictionary entry %@: source title too long", id)
        }
        entry.translation.text?.let {
            if (isBlankOrTooLong(it)) {
                throw invalidEntry("Invalid dictionary entry %@: invalid translation", id)
            }
        }
        entry.translation.baseText?.let {
            if (isBlankOrTooLong(it)) {
                throw invalidEntry("Invalid dictionary entry %@: invalid base translation", id)
            }
        }
        entry.translation.origin?.let {
            if (TranslationOrigin.fromRawValue(it) == null) {
                throw invalidEntry("Invalid dictionary entry %@: invalid translation origin", id)
            }
        }
        if (entry.translation.text == null &&
            (entry.translation.baseText != null || entry.translation.origin != null || entry.translation.updatedAt != null)
        ) {
            throw invalidEntry("Invalid dictionary entry %@: untranslated entry has translation metadata", id)
        }
        entry.details?.let { validate(it, id) }
        entry.source.context?.let { context ->
            val count = context.text.length
            val range = Utf16Range(context.selectionUTF16.location, context.selectionUTF16.length)
            val valid = count <= MAXIMUM_CONTEXT_LENGTH && range.location >= 0 && range.location <= count &&
                range.length > 0 && range.length <= count - range.location && range.isValidIn(context.text) &&
                DictionaryText.normalized(range.substring(context.text)) == DictionaryText.normalized(entry.text)
            if (!valid) throw invalidEntry("Invalid dictionary entry %@: invalid context selection", id)
        }
    }

    private fun validate(details: DictionaryTransferDocument.Details, id: String) {
        val values = listOf(
            details.contextSelectedTranslationText,
            details.contextTranslationText,
            details.selectedSenseText,
            details.userNote,
            details.translationErrorCode,
        )
        val valid = values.all { (it?.let(::utf8Count) ?: 0) <= MAXIMUM_TEXT_BYTES } &&
            details.wordHelpItems.size <= MAXIMUM_WORD_HELP_ITEMS &&
            details.wordHelpItems.all {
                it.sourceText.isNotEmpty() && it.translationText.isNotEmpty() &&
                    utf8Count(it.sourceText) <= MAXIMUM_TEXT_BYTES && utf8Count(it.translationText) <= MAXIMUM_TEXT_BYTES
            } &&
            (details.segmentIndex?.let { it >= 0 } ?: true) &&
            (details.sourceTrackID?.let { it.isNotEmpty() && utf8Count(it) <= MAXIMUM_TRACK_ID_BYTES } ?: true)
        if (!valid) throw invalidEntry("Invalid dictionary entry %@: invalid backup details", id)
        if (!validRange(details.phraseAudioStart, details.phraseAudioEnd) ||
            !validRange(details.manualPhraseAudioStart, details.manualPhraseAudioEnd)
        ) {
            throw invalidEntry("Invalid dictionary entry %@: invalid phrase audio range", id)
        }
        if (!validRange(details.manualAudioStart, details.manualAudioEnd)) {
            throw invalidEntry("Invalid dictionary entry %@: invalid manual audio range", id)
        }
        if (!validRange(details.audioStart, details.audioEnd)) {
            throw invalidEntry("Invalid dictionary entry %@: invalid audio range", id)
        }
    }

    private fun validRange(start: Double?, end: Double?): Boolean = when {
        start == null && end == null -> true
        start != null && end != null -> start.isFinite() && end.isFinite() && start >= 0 && end > start
        else -> false
    }

    private fun isBlankOrTooLong(value: String): Boolean =
        SwiftText.trimWhitespaceAndNewlines(value).isEmpty() || utf8Count(value) > MAXIMUM_TEXT_BYTES

    private fun utf8Count(value: String): Int = value.toByteArray(Charsets.UTF_8).size

    private fun invalidEntry(key: String, vararg arguments: String) =
        DictionaryTransferException(DictionaryTransferError.InvalidEntry(LocalizableMessage(key, *arguments)))

    private fun unreadable(cause: Exception) = DictionaryTransferException(
        DictionaryTransferError.InvalidEntry(LocalizableMessage("The dictionary file could not be read.")),
        cause,
    )

    fun clean(value: String?): String? {
        if (value == null) return null
        val result = SwiftText.trimWhitespaceAndNewlines(value)
        return result.ifEmpty { null }
    }
}
