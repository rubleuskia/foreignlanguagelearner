package com.rubleuskia.foreignlanguagelearner.data.library

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.core.book.BookTextNormalization
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.sha256Hex
import com.rubleuskia.foreignlanguagelearner.data.importing.importChecked
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Which library book a learning item is: the explicit `builtinLibraryID`, or the same text and audio layout as a
 * catalog book (`BuiltinLibraryIdentity` in `App/Services/BuiltinLibraryService.swift`).
 */
object BuiltinLibraryIdentity {
    fun fingerprint(text: String, trackIDs: List<String>): String =
        sha256Hex(importChecked { BookTextNormalization.normalize(text) } + "\u0000" + trackIDs.joinToString("\u0000"))

    /** The item's own fingerprint: inline segments for legacy items, the transcript file for books with tracks. */
    @Throws(IOException::class)
    fun fingerprint(item: LearningItemEntity, directory: File): String {
        val text = if (item.tracks.isEmpty()) {
            item.segments.joinToString(" ") { it.text }
        } else {
            File(directory, item.transcriptFilename).readText(Charsets.UTF_8)
        }
        return fingerprint(text, item.tracks.map { it.id })
    }

    fun existing(bookID: String, items: List<LearningItemEntity>): LearningItemEntity? =
        items.firstOrNull { it.builtinLibraryID == bookID }

    fun existing(
        bookID: String,
        fingerprint: String,
        items: List<LearningItemEntity>,
        directory: (UUID) -> File,
    ): LearningItemEntity? = existing(bookID, items) ?: items.firstOrNull { item ->
        item.builtinLibraryID == null && runCatching { fingerprint(item, directory(item.id)) }.getOrNull() == fingerprint
    }

    /**
     * Inserts the candidate, or returns the item that already is this library book (marking it with the book id).
     * Runs inside one transaction so another import cannot insert the same book between the check and the write.
     */
    suspend fun commit(
        database: ProfileDatabase,
        candidate: LearningItemEntity,
        bookID: String?,
        directory: (UUID) -> File,
    ): LearningItemEntity = database.withTransaction {
        val dao = database.learningItems()
        if (bookID != null) {
            val fingerprint = fingerprint(candidate, directory(candidate.id))
            val existing = existing(bookID, fingerprint, dao.all(), directory)
            if (existing != null) {
                dao.setBuiltinLibraryID(existing.id, bookID)
                return@withTransaction existing.copy(builtinLibraryID = bookID)
            }
        }
        val value = candidate.copy(builtinLibraryID = bookID ?: candidate.builtinLibraryID)
        dao.upsert(value)
        value
    }

    /**
     * Marks unlabeled books whose fingerprint matches a catalog book. [fingerprints] maps a book id to the catalog's
     * `contentFingerprint`; books without one are skipped.
     */
    suspend fun reconcile(
        database: ProfileDatabase,
        fingerprints: Map<String, String?>,
        directory: (UUID) -> File,
    ) {
        val byFingerprint = fingerprints.entries.mapNotNull { (bookID, value) -> value?.let { it to bookID } }.toMap()
        if (byFingerprint.isEmpty()) return
        val dao = database.learningItems()
        val candidates = dao.all().filter { it.builtinLibraryID == null && it.hasText }
        val matches = withContext(Dispatchers.IO) {
            candidates.mapNotNull { item ->
                ensureActive()
                val fingerprint = runCatching { fingerprint(item, directory(item.id)) }.getOrNull()
                byFingerprint[fingerprint]?.let { Triple(item.id, it, item.resourceRevision) }
            }
        }
        for ((id, bookID, revision) in matches) {
            val current = dao.get(id) ?: continue
            if (current.builtinLibraryID != null || current.resourceRevision != revision) continue
            dao.setBuiltinLibraryID(id, bookID)
        }
    }
}
