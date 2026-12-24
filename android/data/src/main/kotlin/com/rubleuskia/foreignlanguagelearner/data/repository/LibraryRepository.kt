package com.rubleuskia.foreignlanguagelearner.data.repository

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.core.library.BookTimeline
import com.rubleuskia.foreignlanguagelearner.core.library.BookTimelineException
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryDeleteTransaction
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryFileTransactionService
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File
import java.time.Instant
import java.util.UUID

/** One chapter row of a book: a track, or a part of a legacy recording (`BookChapterPresentation` on iOS). */
data class BookChapter(
    val id: String,
    val title: String?,
    val number: Int,
    val duration: Double,
    val position: Double,
    val completed: Boolean,
    val current: Boolean,
) {
    val progress: Double
        get() = when {
            completed -> 1.0
            duration > 0 -> (position / duration).coerceIn(0.0, 1.0)
            else -> 0.0
        }
}

/** Library shelf and book detail data: items, phrase counts, deletion with file transactions, chapter positions. */
class LibraryRepository(
    private val database: ProfileDatabase,
    private val paths: LibraryPaths,
    private val transactions: LibraryFileTransactionService = LibraryFileTransactionService(paths),
) {
    fun observeItems(): Flow<List<LearningItemEntity>> = database.learningItems().observeAll()

    fun observeItem(id: UUID): Flow<LearningItemEntity?> = database.learningItems().observe(id)

    suspend fun item(id: UUID): LearningItemEntity? = database.learningItems().get(id)

    suspend fun items(): List<LearningItemEntity> = database.learningItems().all()

    fun observePhraseCounts(): Flow<Map<UUID, Int>> =
        database.dictionaryEntries().observeCountsByItem().map { counts -> counts.associate { it.itemID to it.count } }

    fun bookDirectory(id: UUID): File = paths.bookDirectory(id)

    /** Entries that still point at these books locally are deleted with them. */
    suspend fun deletedPhraseCount(ids: Collection<UUID>): Int =
        ids.sumOf { database.dictionaryEntries().countByLocalSourceItem(it) }

    /**
     * Moves the books' folders to the trash under a journal, deletes rows in one transaction, then completes the
     * file transactions; on failure the folders come back (`ContentView.deleteItems` on iOS).
     */
    suspend fun delete(ids: Collection<UUID>) {
        val fileTransactions = mutableListOf<LibraryDeleteTransaction>()
        var committed = false
        try {
            for (id in ids) fileTransactions += transactions.beginDelete(id)
            database.withTransaction {
                for (id in ids) {
                    database.dictionaryEntries().deleteByLocalSourceItem(id)
                    database.learningItems().deleteById(id)
                }
            }
            committed = true
        } finally {
            if (committed) {
                fileTransactions.forEach(transactions::complete)
            } else {
                fileTransactions.forEach(transactions::rollback)
            }
        }
    }

    /** The book was opened for reading or played: it is the one to continue. */
    suspend fun markPlayed(id: UUID, at: Instant = Instant.now()) = database.learningItems().markPlayed(
        id,
        at.toEpochMilli(),
    )

    /**
     * The book shown as "Continue reading": the unfinished one opened last; if none was opened yet, the
     * newest one with a place to continue from.
     */
    fun continueReadingItem(items: List<LearningItemEntity>): LearningItemEntity? {
        val unfinished = items.filter { !it.isBookCompleted }
        unfinished.filter { it.lastPlayedAt != null }.maxByOrNull { it.lastPlayedAt!! }?.let { return it }
        return unfinished.firstOrNull { it.lastPosition > 0 || it.lastTrackID != null || it.readingCharacterOffset > 0 }
    }

    fun chapters(item: LearningItemEntity): List<BookChapter> {
        if (item.tracks.isNotEmpty()) {
            return item.tracks.mapIndexed { index, track ->
                BookChapter(
                    id = track.id,
                    title = track.title,
                    number = index + 1,
                    duration = track.duration,
                    position = track.lastPosition,
                    completed = track.isCompleted,
                    current = track.id == item.lastTrackID,
                )
            }
        }
        val currentPart = item.partIndex(item.lastPosition)
        return item.parts.mapIndexed { index, part ->
            BookChapter(
                id = part.id.toString(),
                title = null,
                number = index + 1,
                duration = part.end - part.start,
                position = (part.lastPosition - part.start).coerceAtLeast(0.0),
                completed = part.isCompleted,
                current = index == currentPart,
            )
        }
    }

    /** Saves the chapter as the place to continue from, as `BookDetailView.open` does before the reader opens. */
    @Throws(BookTimelineException::class)
    suspend fun openChapter(item: LearningItemEntity, chapter: BookChapter) {
        val track = item.tracks.firstOrNull { it.id == chapter.id }
        val updated = if (track != null) {
            val position = runCatching {
                BookTimeline.ofTracks(item.tracks).globalTime(chapter.id, chapter.position)
            }.getOrDefault(item.lastPosition)
            item.copy(lastTrackID = chapter.id, lastPosition = position)
        } else {
            val part = item.parts.firstOrNull { it.id.toString() == chapter.id } ?: return
            val end = (part.end - PART_END_MARGIN).coerceAtLeast(part.start)
            item.copy(lastPosition = part.lastPosition.coerceAtLeast(part.start).coerceAtMost(end))
        }
        database.learningItems().upsert(updated)
    }

    private companion object {
        const val PART_END_MARGIN = 0.001
    }
}
