package com.rubleuskia.foreignlanguagelearner.data.library

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

/**
 * Moves a book folder to the trash under a journal so a delete can be rolled back when the database write fails,
 * and finished (or undone) by [LibraryRecoveryService] after a crash. Mirrors `LibraryFileTransactionService`.
 */
class LibraryFileTransactionService(private val paths: LibraryPaths) {
    @Throws(IOException::class)
    fun beginDelete(itemID: UUID): LibraryDeleteTransaction {
        val transaction = LibraryDeleteTransaction(transactionID = UUID.randomUUID(), itemID = itemID)
        createDirectory(paths.trash)
        createDirectory(paths.deleteJournals)
        JournalFiles.write(paths.deleteJournal(transaction.transactionID), transaction)
        val source = paths.bookDirectory(itemID)
        if (source.exists()) move(source, paths.trashDirectory(transaction.transactionID))
        return transaction
    }

    fun rollback(transaction: LibraryDeleteTransaction) {
        val destination = paths.bookDirectory(transaction.itemID)
        val trashed = paths.trashDirectory(transaction.transactionID)
        if (trashed.exists() && !destination.exists()) {
            runCatching { move(trashed, destination) }
        }
        paths.deleteJournal(transaction.transactionID).delete()
    }

    fun complete(transaction: LibraryDeleteTransaction) {
        paths.trashDirectory(transaction.transactionID).deleteRecursively()
        paths.deleteJournal(transaction.transactionID).delete()
    }

    companion object {
        @Throws(IOException::class)
        fun createDirectory(directory: File) {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create $directory")
        }

        /** A rename on the same volume; the profile's folders all sit under one `filesDir`. */
        @Throws(IOException::class)
        fun move(source: File, destination: File) {
            destination.parentFile?.let(::createDirectory)
            Files.move(source.toPath(), destination.toPath())
        }
    }
}
