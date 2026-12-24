package com.rubleuskia.foreignlanguagelearner.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.rubleuskia.foreignlanguagelearner.core.library.BookSynchronizationState
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPart
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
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
    /** When the book was last opened for reading or played. Backups of both platforms carry it under this name. */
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
                BookSynchronizationState.Synced -> "Synchronized"
                // Review flags from alignment stay in Book files (⋮ menu); the learner reports a sync issue from the player.
                BookSynchronizationState.ReviewRequired -> "Synchronized"
                is BookSynchronizationState.PartlySynced -> "Partly synchronized"
                BookSynchronizationState.Untimed -> "Without synchronization"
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

    /** Whether the book was ever read. [lastTrackID] does not tell: a download and an import set the first chapter. */
    val isStarted: Boolean
        get() = lastPlayedAt != null || hasReadingCompletion || lastPosition > 0 || readingCharacterOffset > 0 ||
            tracks.any { it.lastPosition > 0 }

    /** Started and not finished: the "In progress" filter and the only books "Continue reading" offers. */
    val isInProgress: Boolean get() = isStarted && !isBookCompleted && readingProgress < 1

    companion object {
        /** The book of "Continue reading": the one opened last, else the first of [items] with a trace of reading. */
        fun continueReading(items: List<LearningItemEntity>): LearningItemEntity? {
            val reading = items.filter { it.isInProgress }
            return reading.filter { it.lastPlayedAt != null }.maxByOrNull { it.lastPlayedAt!! } ?: reading.firstOrNull()
        }
    }
}
