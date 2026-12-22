package com.rubleuskia.foreignlanguagelearner.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.rubleuskia.foreignlanguagelearner.data.model.BookSynchronizationState
import com.rubleuskia.foreignlanguagelearner.data.model.LearningPart
import com.rubleuskia.foreignlanguagelearner.data.model.LearningTrack
import com.rubleuskia.foreignlanguagelearner.data.model.TranscriptSegment
import java.time.Instant
import java.util.UUID

/** A book or recording of the library; the same fields and defaults as `LearningItem` in `App/Models/LibraryModels.swift`. */
@Entity(tableName = "learning_items")
data class LearningItemEntity(
    @PrimaryKey val id: UUID,
    val title: String,
    val createdAt: Instant = Instant.now(),
    val mediaKind: String,
    val mediaFilename: String,
    val transcriptFilename: String,
    val duration: Double,
    val lastPosition: Double = 0.0,
    val segments: List<TranscriptSegment> = emptyList(),
    val parts: List<LearningPart> = emptyList(),
    @ColumnInfo(defaultValue = "pl") val sourceLanguageCode: String = "pl",
    val tracks: List<LearningTrack> = emptyList(),
    val lastTrackID: String? = null,
    val lastPlayedAt: Instant? = null,
    val builtinLibraryID: String? = null,
    val youtubeVideoID: String? = null,
    val youtubeSourceURL: String? = null,
    @ColumnInfo(defaultValue = "") val resourceRevision: String = "",
    @ColumnInfo(defaultValue = "") val coverFilename: String = "",
    @ColumnInfo(defaultValue = "cover-books") val bundledCoverName: String = "cover-books",
    @ColumnInfo(defaultValue = "0") val readingCharacterOffset: Int = 0,
    @ColumnInfo(defaultValue = "0") val sourceLanguageLockedByHistory: Boolean = false,
    @ColumnInfo(defaultValue = "0") val isBookCompleted: Boolean = false,
    @ColumnInfo(defaultValue = "0") val readingVocabularyMigrationVersion: Int = 0,
) {
    val hasAudio: Boolean get() = mediaFilename.isNotEmpty() || tracks.isNotEmpty()
    val hasText: Boolean
        get() = transcriptFilename.isNotEmpty() || segments.isNotEmpty() || tracks.any { it.subtitleFilename != null }
    val hasReadingCompletion: Boolean
        get() = isBookCompleted || tracks.any { it.isCompleted } || parts.any { it.isCompleted }
    val isSourceLanguageLocked: Boolean get() = sourceLanguageLockedByHistory || hasReadingCompletion

    /** The English key of the status line; the UI localizes it through the generated strings. */
    val resourceStatus: String
        get() = when {
            youtubeVideoID != null -> "YouTube · Synchronized"
            !hasAudio -> "Text only"
            !hasText -> "Audio only"
            tracks.isEmpty() -> if (segments.any { it.start != null }) "Synchronized" else "Without synchronization"
            else -> when (BookSynchronizationState.resolve(tracks)) {
                BookSynchronizationState.SYNCED -> "Synchronized"
                BookSynchronizationState.REVIEW_REQUIRED -> "Synchronization needs review"
                BookSynchronizationState.PARTLY_SYNCED_REVIEW -> "Partly synchronized · needs review"
                BookSynchronizationState.PARTLY_SYNCED -> "Partly synchronized"
                BookSynchronizationState.UNTIMED -> "Without synchronization"
            }
        }

    val readingProgress: Double
        get() {
            if (isBookCompleted) return 1.0
            val chapters = if (tracks.isEmpty()) {
                parts.map { (it.end - it.start) to it.isCompleted }
            } else {
                tracks.map { it.duration to it.isCompleted }
            }
            val valid = chapters.filter { it.first.isFinite() && it.first > 0 }
            val total = valid.sumOf { it.first }
            if (total <= 0) return 0.0
            return valid.filter { it.second }.sumOf { it.first } / total
        }

    fun partIndex(position: Double): Int = parts.indexOfFirst { position >= it.start && position < it.end }.coerceAtLeast(
        0,
    )
}
