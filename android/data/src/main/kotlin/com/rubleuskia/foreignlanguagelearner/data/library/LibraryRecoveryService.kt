package com.rubleuskia.foreignlanguagelearner.data.library

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.importing.isSafeRelativePath
import java.io.IOException

/**
 * Runs once when a profile opens: finishes or undoes the file transactions whose journals survived a crash.
 * Resource updates first (their generations live inside the book folder), then imports, then deletes.
 * The rule for every journal: the database decides. A record that exists keeps its files; one that does not
 * loses the files staged for it. Stagings without a journal belong to imports that never reached the library.
 * Mirrors `LibraryRecoveryService` and `BookResourceUpdateService.recover`.
 */
class LibraryRecoveryService(
    private val database: ProfileDatabase,
    private val paths: LibraryPaths,
    private val transactions: LibraryFileTransactionService = LibraryFileTransactionService(paths),
) {
    class LibraryRecoveryException(override val text: LocalizableMessage) :
        IOException(text.toString()),
        LocalizableFailure

    @Throws(LibraryRecoveryException::class)
    suspend fun recover() {
        paths.abandonedStagings().forEach { it.deleteRecursively() }
        val items = database.learningItems().all().associateBy { it.id }
        recoverResourceUpdates(items)
        recoverImports(items)
        recoverDeletes(items)
    }

    private fun recoverResourceUpdates(items: Map<java.util.UUID, LearningItemEntity>) {
        for (file in JournalFiles.journals(paths.resourceJournals)) {
            val id = JournalFiles.journalID(file) ?: continue
            val journal = JournalFiles.read<BookResourceJournal>(file)?.takeIf { it.id == id } ?: continue
            val item = items[journal.itemID]
            val generation = journal.directory(paths)
            if (item != null && item.references().any { it.startsWith(journal.prefix + "/") }) {
                // The record already points into the new generation: its files must be there.
                if (!generation.exists()) {
                    throw LibraryRecoveryException(
                        LocalizableMessage(
                            "A recovered library record is missing its resource update %@.",
                            journal.id.toString(),
                        ),
                    )
                }
                cleanup(journal, item)
            } else {
                generation.deleteRecursively()
            }
            journal.stagingID?.let { paths.staging(it).deleteRecursively() }
            file.delete()
        }
    }

    /** Removes the files an applied update made obsolete, never one the record still references. */
    private fun cleanup(journal: BookResourceJournal, item: LearningItemEntity) {
        val references = item.references().toSet()
        val directory = paths.bookDirectory(item.id)
        for (name in journal.obsoleteFiles) {
            if (name in references || !isSafeRelativePath(name)) continue
            File(directory, name).deleteRecursively()
        }
    }

    @Throws(LibraryRecoveryException::class)
    private fun recoverImports(items: Map<java.util.UUID, LearningItemEntity>) {
        for (file in JournalFiles.journals(paths.importJournals)) {
            val id = JournalFiles.journalID(file) ?: continue
            val journal = JournalFiles.read<ImportJournal>(file)?.takeIf { it.transactionID == id } ?: continue
            val final = paths.bookDirectory(journal.itemID)
            if (journal.itemID in items) {
                if (!final.exists()) {
                    throw LibraryRecoveryException(
                        LocalizableMessage(
                            "A recovered library record is missing its book files. Keep the database for repair.",
                        ),
                    )
                }
            } else {
                final.deleteRecursively()
            }
            paths.staging(journal.transactionID).deleteRecursively()
            file.delete()
        }
    }

    private fun recoverDeletes(items: Map<java.util.UUID, LearningItemEntity>) {
        for (file in JournalFiles.journals(paths.deleteJournals)) {
            val id = JournalFiles.journalID(file) ?: continue
            val transaction = JournalFiles.read<LibraryDeleteTransaction>(file)?.takeIf { it.transactionID == id } ?: continue
            if (transaction.itemID in items) transactions.rollback(transaction) else transactions.complete(transaction)
        }
    }

    private fun LearningItemEntity.references(): List<String> =
        listOf(transcriptFilename, mediaFilename, coverFilename) +
            tracks.flatMap { listOf(it.mediaFilename, it.subtitleFilename.orEmpty(), it.wordTimingsFilename.orEmpty()) }
}

private typealias File = java.io.File
