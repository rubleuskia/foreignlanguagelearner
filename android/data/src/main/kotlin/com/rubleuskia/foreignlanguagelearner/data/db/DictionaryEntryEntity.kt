package com.rubleuskia.foreignlanguagelearner.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryEntryRecord
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationOrigin
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.dictionary.WordHelpItem
import java.time.Instant
import java.util.UUID

/** A saved phrase; the same fields and defaults as `DictionaryEntry` in `App/Models/LibraryModels.swift`. */
@Entity(tableName = "dictionary_entries", indices = [Index("localSourceItemID"), Index("sourceItemID")])
data class DictionaryEntryEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val text: String,
    val sourceItemID: UUID,
    val sourceTitle: String,
    val segmentIndex: Int? = null,
    val createdAt: Instant = Instant.now(),
    @ColumnInfo(defaultValue = "pl") val sourceLanguageCode: String = "pl",
    @ColumnInfo(defaultValue = "ru") val targetLanguageCode: String = "ru",
    val translationText: String? = null,
    val translationOriginRaw: String? = null,
    @ColumnInfo(defaultValue = "pending") val translationStatusRaw: String = TranslationStatus.PENDING.rawValue,
    val translationErrorCode: String? = null,
    val translationUpdatedAt: Instant? = null,
    @ColumnInfo(defaultValue = "0") val translationRevision: Int = 0,
    @ColumnInfo(defaultValue = "1") val learningLevel: Int = 1,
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
    @ColumnInfo(defaultValue = "0") val contextAnalysisRevision: Int = 0,
    @ColumnInfo(defaultValue = "[]") val wordHelpItems: List<WordHelpItem> = emptyList(),
    val wordHelpUpdatedAt: Instant? = null,
    val selectedSenseText: String? = null,
    val userNote: String? = null,
) {
    val translationStatus: TranslationStatus get() = TranslationStatus.fromRawValue(translationStatusRaw) ?: TranslationStatus.PENDING
    val translationOrigin: TranslationOrigin? get() = translationOriginRaw?.let(TranslationOrigin::fromRawValue)
    val hasTranslation: Boolean get() = !translationText.isNullOrBlank()

    companion object {
        /** Collapses runs of whitespace, as `DictionaryEntry.normalized` does. */
        fun normalized(text: String): String = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    }
}

/** The entry as the portable transfer and backup logic of `core` reads it. */
fun DictionaryEntryEntity.toRecord(): DictionaryEntryRecord = DictionaryEntryRecord(
    id = id,
    text = text,
    sourceItemID = sourceItemID,
    sourceTitle = sourceTitle,
    segmentIndex = segmentIndex,
    createdAt = createdAt,
    sourceLanguageCode = sourceLanguageCode,
    targetLanguageCode = targetLanguageCode,
    translationText = translationText,
    translationOriginRaw = translationOriginRaw,
    translationStatus = translationStatus,
    translationErrorCode = translationErrorCode,
    translationUpdatedAt = translationUpdatedAt,
    translationRevision = translationRevision,
    learningLevel = learningLevel,
    levelChangedAt = levelChangedAt,
    localSourceItemID = localSourceItemID,
    audioStart = audioStart,
    audioEnd = audioEnd,
    phraseAudioStart = phraseAudioStart,
    phraseAudioEnd = phraseAudioEnd,
    manualPhraseAudioStart = manualPhraseAudioStart,
    manualPhraseAudioEnd = manualPhraseAudioEnd,
    manualAudioStart = manualAudioStart,
    manualAudioEnd = manualAudioEnd,
    sourceTrackID = sourceTrackID,
    contextText = contextText,
    contextSelectionLocation = contextSelectionLocation,
    contextSelectionLength = contextSelectionLength,
    contextSelectedTranslationText = contextSelectedTranslationText,
    contextTranslationText = contextTranslationText,
    contextAnalysisUpdatedAt = contextAnalysisUpdatedAt,
    contextAnalysisRevision = contextAnalysisRevision,
    wordHelpItems = wordHelpItems,
    wordHelpUpdatedAt = wordHelpUpdatedAt,
    selectedSenseText = selectedSenseText,
    userNote = userNote,
)

/** The row a `core` record is stored as. */
fun DictionaryEntryRecord.toEntity(): DictionaryEntryEntity = DictionaryEntryEntity(
    id = id,
    text = text,
    sourceItemID = sourceItemID,
    sourceTitle = sourceTitle,
    segmentIndex = segmentIndex,
    createdAt = createdAt,
    sourceLanguageCode = sourceLanguageCode,
    targetLanguageCode = targetLanguageCode,
    translationText = translationText,
    translationOriginRaw = translationOriginRaw,
    translationStatusRaw = translationStatus.rawValue,
    translationErrorCode = translationErrorCode,
    translationUpdatedAt = translationUpdatedAt,
    translationRevision = translationRevision,
    learningLevel = learningLevel,
    levelChangedAt = levelChangedAt,
    localSourceItemID = localSourceItemID,
    audioStart = audioStart,
    audioEnd = audioEnd,
    phraseAudioStart = phraseAudioStart,
    phraseAudioEnd = phraseAudioEnd,
    manualPhraseAudioStart = manualPhraseAudioStart,
    manualPhraseAudioEnd = manualPhraseAudioEnd,
    manualAudioStart = manualAudioStart,
    manualAudioEnd = manualAudioEnd,
    sourceTrackID = sourceTrackID,
    contextText = contextText,
    contextSelectionLocation = contextSelectionLocation,
    contextSelectionLength = contextSelectionLength,
    contextSelectedTranslationText = contextSelectedTranslationText,
    contextTranslationText = contextTranslationText,
    contextAnalysisUpdatedAt = contextAnalysisUpdatedAt,
    contextAnalysisRevision = contextAnalysisRevision,
    wordHelpItems = wordHelpItems,
    wordHelpUpdatedAt = wordHelpUpdatedAt,
    selectedSenseText = selectedSenseText,
    userNote = userNote,
)
