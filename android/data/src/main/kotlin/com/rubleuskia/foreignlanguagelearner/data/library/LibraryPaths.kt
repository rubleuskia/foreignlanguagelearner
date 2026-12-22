package com.rubleuskia.foreignlanguagelearner.data.library

import com.rubleuskia.foreignlanguagelearner.data.model.iosString
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import java.io.File
import java.util.UUID

/**
 * The profile's library folders: `Library/<itemID>/` holds a book, the sibling folders hold the journals of the
 * file transactions around it. One instance per open profile (`MediaImportService.directory`, `ImportJournal.root`,
 * `LibraryDeleteTransaction.trashRoot` and `BookResourceJournal.root` in the iOS app).
 */
class LibraryPaths(private val storage: ProfileStorage, private val profileId: String) {
    val library: File get() = storage.file(ProfileStorage.Item.LIBRARY, profileId)
    val importStaging: File get() = storage.file(ProfileStorage.Item.IMPORT_STAGING, profileId)
    val importJournals: File get() = storage.file(ProfileStorage.Item.IMPORT_JOURNALS, profileId)
    val trash: File get() = storage.file(ProfileStorage.Item.LIBRARY_TRASH, profileId)
    val deleteJournals: File get() = storage.file(ProfileStorage.Item.DELETE_JOURNALS, profileId)
    val resourceJournals: File get() = storage.file(ProfileStorage.Item.RESOURCE_JOURNALS, profileId)
    val vocabularyIndex: File get() = storage.file(ProfileStorage.Item.VOCABULARY_INDEX, profileId)

    /** `Library/<itemID>/`: every file of the book lives under it. */
    fun bookDirectory(itemID: UUID): File = File(library, itemID.iosString())

    /** `ImportStaging/<transactionID>/`: the archive, transcript candidates and the staged `book/` folder. */
    fun staging(transactionID: UUID): File = File(importStaging, transactionID.iosString())

    fun importJournal(transactionID: UUID): File = File(importJournals, "${transactionID.iosString()}.json")

    fun trashDirectory(transactionID: UUID): File = File(trash, transactionID.iosString())

    fun deleteJournal(transactionID: UUID): File = File(deleteJournals, "${transactionID.iosString()}.json")

    fun resourceJournal(journalID: UUID): File = File(resourceJournals, "${journalID.iosString()}.json")
}
