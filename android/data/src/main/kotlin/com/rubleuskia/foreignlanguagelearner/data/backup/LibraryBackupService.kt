package com.rubleuskia.foreignlanguagelearner.data.backup

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.core.backup.BookFiles
import com.rubleuskia.foreignlanguagelearner.core.backup.BookIdentity
import com.rubleuskia.foreignlanguagelearner.core.backup.BookProgress
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupDocument
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupException
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupPreview
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryExport
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryState
import com.rubleuskia.foreignlanguagelearner.core.backup.LocalBook
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestException
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecord
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecords
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportMode
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportPlan
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportPreview
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferDocument
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferException
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferService
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundCheckpoint
import com.rubleuskia.foreignlanguagelearner.core.settings.AppLanguage
import com.rubleuskia.foreignlanguagelearner.core.settings.ContextAnalysisSettings
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.Sha256
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.toEntity
import com.rubleuskia.foreignlanguagelearner.data.db.toRecord
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.PreferenceSnapshot
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingKnowledge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupService as CoreBackup

/** What the import sheet shows before restoring a library backup (`LibraryBackupPreview` on iOS). */
data class LibraryBackupSummary(
    val exportedAt: Instant?,
    val bookCount: Int,
    val matchedBooks: Int,
    val dictionaryEntries: Int,
    val studiedWords: Int,
    val wordExplanations: Int,
    val hasRound: Boolean,
    val issues: List<LocalizableMessage>,
) {
    val canRestore: Boolean get() = issues.isEmpty()
}

/** The counts of an older dictionary JSON about to be merged (`DictionaryImportPreview` on iOS). */
data class DictionaryImportSummary(
    val mode: DictionaryImportMode,
    val entries: Int,
    val studiedWords: Int,
    val issues: List<LocalizableMessage>,
)

/** A reviewed file: the summary the sheet shows and the `core` preview the restore is planned from. */
sealed class BackupImportPreview {
    /** Why the reviewed plan no longer holds, given the [current] preview of the same file; null when it still does. */
    abstract fun change(current: BackupImportPreview): LocalizableMessage?

    data class Library(val preview: LibraryBackupSummary, val plan: LibraryBackupPreview) : BackupImportPreview() {
        override fun change(current: BackupImportPreview): LocalizableMessage? =
            LocalizableMessage("Library changed. Review the updated matches before restoring.").takeUnless {
                current is Library && current.plan.canRestore && current.plan.matches == plan.matches
            }
    }

    data class Dictionary(
        val preview: DictionaryImportSummary,
        val plan: DictionaryImportPreview,
    ) : BackupImportPreview() {
        override fun change(current: BackupImportPreview): LocalizableMessage? =
            LocalizableMessage(ReadingVocabularyError.CHANGED.message).takeUnless {
                current is Dictionary && current.plan.vocabularySnapshot == plan.vocabularySnapshot
            }
    }
}

/** Library backup export and import; the interface is what the Library screen needs. */
interface LibraryBackupService {
    /** The JSON bytes of a `foreign-language-learner.library` document. */
    @Throws(LibraryBackupException::class)
    suspend fun export(): ByteArray

    /** Reads either a library backup or an older dictionary JSON and describes what a restore would do. */
    @Throws(LibraryBackupException::class)
    suspend fun preview(bytes: ByteArray, mode: DictionaryImportMode): BackupImportPreview

    /** The reviewed file against the library as it is now. */
    @Throws(LibraryBackupException::class)
    suspend fun refresh(preview: BackupImportPreview): BackupImportPreview

    /** Applies the reviewed file and returns the ids of the restored entries whose translation is still pending. */
    @Throws(LibraryBackupException::class)
    suspend fun restore(preview: BackupImportPreview): List<UUID>

    companion object {
        const val FORMAT = LibraryBackupDocument.FORMAT
        val MAXIMUM_BYTES: Long = CoreBackup.MAXIMUM_BYTES.toLong()
    }
}

/**
 * The data-layer half of `LibraryBackupService.swift`: reads the records, files and preferences the `core` service
 * fingerprints, matches and plans with, and applies a restore plan in one Room transaction followed by the
 * preference writes. The interface language and "Enable cloud analysis" travel with the backup but live in the
 * device settings; the word explanations are the records of the cache file (`WordExplanationCache.defaultFile`),
 * which the restore replaces as a whole.
 */
class ProfileLibraryBackupService(
    private val database: ProfileDatabase,
    private val paths: LibraryPaths,
    private val settings: ProfileSettings,
    private val device: DeviceSettings,
    private val explanationCache: File?,
    private val client: BackupClient = BackupClient.UNKNOWN,
) : LibraryBackupService {
    /** Only `format` decides between the two file kinds; the full decoding belongs to `core`. */
    @Serializable
    private data class Header(val format: String? = null)

    override suspend fun export(): ByteArray = withContext(Dispatchers.IO) {
        val preferences = snapshot()
        val export = LibraryExport(
            books = database.learningItems().all().map { exported(it) },
            entries = database.dictionaryEntries().all().map { it.toRecord() },
            readingWords = readingWords(),
            activity = database.userActivityEvents().all().map { it.toRecord() },
            wordExplanations = explanationRecords(),
            preferences = preferences,
            appVersion = client.appVersion,
            operatingSystem = client.operatingSystem,
        )
        asBackupErrors { CoreBackup.export(export) }
    }

    /** `WordExplanationCache.backupRecords`: an unreadable cache file fails the export, as on iOS. */
    private fun explanationRecords(): List<WordExplanationRecord> = try {
        WordExplanationRecords.backupRecords(explanationCache)
    } catch (error: IOException) {
        throw LibraryBackupException("Cannot read the word explanation cache.", error)
    } catch (error: IllegalArgumentException) {
        throw LibraryBackupException("Cannot read the word explanation cache.", error)
    }

    override suspend fun preview(bytes: ByteArray, mode: DictionaryImportMode): BackupImportPreview =
        withContext(Dispatchers.IO) {
            if (bytes.size > LibraryBackupService.MAXIMUM_BYTES) {
                throw LibraryBackupException("Library backup exceeds 128 MiB.")
            }
            val header = runCatching { SwiftJson.decode(Header.serializer(), bytes) }.getOrNull()
                ?: throw LibraryBackupException("Unsupported library backup format or version.")
            asBackupErrors {
                if (header.format == LibraryBackupDocument.FORMAT) {
                    libraryPreview(CoreBackup.decode(bytes))
                } else {
                    dictionaryPreview(DictionaryTransferService.decode(bytes), mode)
                }
            }
        }

    /** The library backup contains a dictionary file; its errors reach the screen the same way. */
    private inline fun <T> asBackupErrors(body: () -> T): T = try {
        body()
    } catch (error: DictionaryTransferException) {
        throw LibraryBackupException(error.error.message, error)
    }

    override suspend fun refresh(preview: BackupImportPreview): BackupImportPreview = withContext(Dispatchers.IO) {
        asBackupErrors {
            when (preview) {
                is BackupImportPreview.Library -> libraryPreview(preview.plan.document)
                is BackupImportPreview.Dictionary -> dictionaryPreview(preview.plan.document, preview.plan.mode)
            }
        }
    }

    private suspend fun libraryPreview(document: LibraryBackupDocument): BackupImportPreview.Library {
        val plan = CoreBackup.preview(document, localBooks(), database.dictionaryEntries().all().map { it.toRecord() })
        val summary = LibraryBackupSummary(
            exportedAt = document.exportedAt,
            bookCount = document.books.size,
            matchedBooks = plan.matches.size,
            dictionaryEntries = plan.dictionary.entries.size,
            studiedWords = plan.dictionary.readingVocabulary?.words?.size ?: 0,
            wordExplanations = document.wordExplanations.size,
            hasRound = document.round != null || !document.rounds.isNullOrEmpty(),
            issues = plan.issues,
        )
        return BackupImportPreview.Library(summary, plan)
    }

    private suspend fun dictionaryPreview(
        document: DictionaryTransferDocument,
        mode: DictionaryImportMode,
    ): BackupImportPreview.Dictionary {
        val plan = DictionaryTransferService.preview(
            document,
            mode,
            database.dictionaryEntries().all().map { it.toRecord() },
            existingVocabulary = localWords(),
        )
        val summary = DictionaryImportSummary(
            mode = mode,
            entries = document.entries.size,
            studiedWords = document.readingVocabulary?.words?.size ?: 0,
            issues = emptyList(),
        )
        return BackupImportPreview.Dictionary(summary, plan)
    }

    override suspend fun restore(preview: BackupImportPreview): List<UUID> = withContext(Dispatchers.IO) {
        when (preview) {
            is BackupImportPreview.Library -> restoreLibrary(preview.plan)
            is BackupImportPreview.Dictionary -> restoreDictionary(preview.plan)
        }
    }

    private suspend fun restoreLibrary(preview: LibraryBackupPreview): List<UUID> {
        val preferences = snapshot()
        val state = LibraryState(
            books = localBooks(),
            entries = database.dictionaryEntries().all().map { it.toRecord() },
            localWords = localWords(),
            persistedWordKeys = database.readingVocabulary().words().mapTo(HashSet()) { it.key },
            activity = database.userActivityEvents().all().map { it.toRecord() },
            rounds = LearningRoundCheckpoint.all(preferences),
        )
        val plan = CoreBackup.restore(preview, state)
        try {
            WordExplanationRecords.restoreRecords(plan.wordExplanations, explanationCache)
        } catch (error: IOException) {
            throw LibraryBackupException("Cannot write the word explanation cache.", error)
        }
        database.withTransaction {
            applyDictionary(plan.dictionary)
            val items = database.learningItems()
            for ((localID, book) in plan.books) {
                val item = items.get(localID) ?: continue
                items.upsert(item.applying(book))
            }
            database.userActivityEvents().upsert((plan.activityUpdates + plan.activityInsertions).map { it.toEntity() })
        }
        plan.applyPreferences(preferences)
        commit(preferences)
        return plan.pendingIDs
    }

    private suspend fun restoreDictionary(preview: DictionaryImportPreview): List<UUID> {
        val plan = DictionaryTransferService.plan(
            preview,
            database.dictionaryEntries().all().map { it.toRecord() },
            localWords(),
            database.readingVocabulary().words().mapTo(HashSet()) { it.key },
        )
        database.withTransaction { applyDictionary(plan) }
        return plan.pendingIDs
    }

    private suspend fun applyDictionary(plan: DictionaryImportPlan) {
        database.dictionaryEntries().upsert((plan.updated + plan.inserted).map { it.toEntity() })
        val dao = database.readingVocabulary()
        if (plan.wordDateUpdates.isNotEmpty()) {
            val byKey = dao.words().associateBy { it.key }
            dao.upsertWords(plan.wordDateUpdates.mapNotNull { (key, date) -> byKey[key]?.copy(firstLearnedAt = date) })
        }
        for ((group, forms) in plan.wordAdditions) {
            ReadingKnowledge.insert(dao, ReadingKnowledge.encode(forms), group.language, group.date)
        }
    }

    /** The profile preferences plus the two device settings the backup carries: interface language, cloud analysis. */
    private suspend fun snapshot(): PreferenceSnapshot {
        val preferences = PreferenceSnapshot.of(settings.store)
        preferences.set(AppLanguage.KEY, device.interfaceLanguage.first())
        preferences.set(ContextAnalysisSettings.CLOUD_ANALYSIS_ENABLED_KEY, device.isCloudAnalysisEnabled.first())
        return preferences
    }

    /** The device settings go back to the device store; the profile store never holds them. */
    private suspend fun commit(preferences: PreferenceSnapshot) {
        preferences.string(AppLanguage.KEY)?.let { device.setInterfaceLanguage(it) }
        preferences.remove(AppLanguage.KEY)
        preferences.boolean(
            ContextAnalysisSettings.CLOUD_ANALYSIS_ENABLED_KEY,
        )?.let { device.setCloudAnalysisEnabled(it) }
        preferences.remove(ContextAnalysisSettings.CLOUD_ANALYSIS_ENABLED_KEY)
        preferences.commit(settings.store)
    }

    private suspend fun readingWords(): List<DictionaryTransferDocument.ReadingVocabulary.Word> =
        ReadingKnowledge.words(database.readingVocabulary()).map {
            DictionaryTransferDocument.ReadingVocabulary.Word(it.languageCode, it.normalizedForm, it.firstLearnedAt)
        }

    private suspend fun localWords(): Map<String, Instant> =
        ReadingKnowledge.words(database.readingVocabulary()).associate { it.key to it.firstLearnedAt }

    private suspend fun localBooks(): List<LocalBook> = database.learningItems().all().map { item ->
        LocalBook(
            id = item.id,
            fingerprint = runCatching { fingerprint(item) }.getOrNull(),
            sourceLanguage = item.sourceLanguageCode,
            duration = item.duration,
            tracks = item.tracks,
        )
    }

    private fun exported(item: LearningItemEntity): LibraryBackupDocument.Book = LibraryBackupDocument.Book(
        id = item.id,
        fingerprint = fingerprint(item),
        title = item.title,
        createdAt = item.createdAt,
        sourceLanguage = item.sourceLanguageCode,
        lastPosition = item.lastPosition,
        lastTrackID = item.lastTrackID,
        isCompleted = item.isBookCompleted,
        migrationVersion = item.readingVocabularyMigrationVersion,
        parts = item.parts,
        tracks = item.tracks.map { LibraryBackupDocument.Track(it.id, it.lastPosition, it.isCompleted) },
        readingCharacterOffset = item.readingCharacterOffset,
        sourceLanguageLockedByHistory = item.sourceLanguageLockedByHistory,
        lastPlayedAt = item.lastPlayedAt,
        bundledCoverName = item.bundledCoverName,
        builtinLibraryID = item.builtinLibraryID,
    )

    /** `LibraryBackupService.fingerprint(item)`: the text form and audio layout; an unreadable book fails the export. */
    private fun fingerprint(item: LearningItemEntity): String {
        val identity = BookIdentity(
            title = item.title,
            hasText = item.hasText,
            mediaFilename = item.mediaFilename,
            segmentTexts = item.segments.map { it.text },
            tracks = item.tracks,
        )
        return try {
            CoreBackup.fingerprint(identity, ItemFiles(paths.bookDirectory(item.id), item.transcriptFilename))
        } catch (error: BookManifestException) {
            throw unreadableFiles(item, error)
        } catch (error: IOException) {
            throw unreadableFiles(item, error)
        }
    }

    private fun unreadableFiles(item: LearningItemEntity, cause: Exception) =
        LibraryBackupException(LocalizableMessage("Cannot read the files of %@.", item.title), cause)

    private class ItemFiles(private val directory: File, private val transcriptFilename: String) : BookFiles {
        override fun audioHash(filename: String): String = File(
            directory,
            filename,
        ).inputStream().use { Sha256.hex(it) }

        override fun audioBytes(filename: String): Long {
            val file = File(directory, filename)
            if (!file.isFile) throw IOException("Missing audio file $filename")
            return file.length()
        }

        override fun transcriptText(): String = File(directory, transcriptFilename).readText(Charsets.UTF_8)
    }

    private fun LearningItemEntity.applying(book: LibraryBackupDocument.Book): LearningItemEntity {
        val current = BookProgress(
            title = title,
            createdAt = createdAt,
            sourceLanguageCode = sourceLanguageCode,
            lastPosition = lastPosition,
            lastTrackID = lastTrackID,
            isBookCompleted = isBookCompleted,
            readingVocabularyMigrationVersion = readingVocabularyMigrationVersion,
            parts = parts,
            tracks = tracks,
            readingCharacterOffset = readingCharacterOffset,
            sourceLanguageLockedByHistory = sourceLanguageLockedByHistory,
            lastPlayedAt = lastPlayedAt,
            bundledCoverName = bundledCoverName,
            builtinLibraryID = builtinLibraryID,
        )
        val applied = CoreBackup.applied(book, current)
        return copy(
            title = applied.title,
            createdAt = applied.createdAt,
            sourceLanguageCode = applied.sourceLanguageCode,
            lastPosition = applied.lastPosition,
            lastTrackID = applied.lastTrackID,
            isBookCompleted = applied.isBookCompleted,
            readingVocabularyMigrationVersion = applied.readingVocabularyMigrationVersion,
            parts = applied.parts,
            tracks = applied.tracks,
            readingCharacterOffset = applied.readingCharacterOffset,
            sourceLanguageLockedByHistory = applied.sourceLanguageLockedByHistory,
            lastPlayedAt = applied.lastPlayedAt,
            bundledCoverName = applied.bundledCoverName ?: bundledCoverName,
            builtinLibraryID = applied.builtinLibraryID,
        )
    }
}
