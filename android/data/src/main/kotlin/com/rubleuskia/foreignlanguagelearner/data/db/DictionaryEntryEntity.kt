package com.rubleuskia.foreignlanguagelearner.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.rubleuskia.foreignlanguagelearner.data.model.TranslationOrigin
import com.rubleuskia.foreignlanguagelearner.data.model.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.data.model.WordHelpItem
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
    @ColumnInfo(defaultValue = "pending") val translationStatusRaw: String = TranslationStatus.PENDING.raw,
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
    val translationStatus: TranslationStatus get() = TranslationStatus.fromRaw(translationStatusRaw)
    val translationOrigin: TranslationOrigin? get() = TranslationOrigin.fromRaw(translationOriginRaw)
    val hasTranslation: Boolean get() = !translationText.isNullOrBlank()

    companion object {
        /** Collapses runs of whitespace, as `DictionaryEntry.normalized` does. */
        fun normalized(text: String): String = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    }
}
