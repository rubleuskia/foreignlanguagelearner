package com.rubleuskia.foreignlanguagelearner.data.backup

import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant

class LibraryBackupException(message: String) : Exception(message)

/** How an older dictionary JSON is merged (`DictionaryImportMode` on iOS). */
enum class DictionaryImportMode(val title: String) {
    MERGE("Merge dictionary"),
    RESTORE("Restore backup"),
    TRANSLATIONS("Update translations only"),
}

/** What the import sheet shows before restoring (`LibraryBackupPreview` on iOS). */
data class LibraryBackupPreview(
    val exportedAt: Instant?,
    val bookCount: Int,
    val matchedBooks: Int,
    val dictionaryEntries: Int,
    val studiedWords: Int,
    val wordExplanations: Int,
    val hasRound: Boolean,
    val issues: List<String>,
) {
    val canRestore: Boolean get() = issues.isEmpty()
}

/** The counts of an older dictionary JSON about to be merged (`DictionaryImportPreview` on iOS). */
data class DictionaryImportPreview(
    val mode: DictionaryImportMode,
    val entries: Int,
    val studiedWords: Int,
    val issues: List<String>,
)

sealed class BackupImportPreview {
    data class Library(val preview: LibraryBackupPreview, val bytes: ByteArray) : BackupImportPreview()
    data class Dictionary(val preview: DictionaryImportPreview, val bytes: ByteArray) : BackupImportPreview()
}

/**
 * Library backup export and import. The document models and the matching rules are phase 1 work in `core`
 * (`LibraryBackupService.swift`, `DictionaryTransferService.swift`); the interface is what the Library screen needs.
 */
interface LibraryBackupService {
    /** The JSON bytes of a `foreign-language-learner.library` document. */
    @Throws(LibraryBackupException::class)
    suspend fun export(): ByteArray

    /** Reads either a library backup or an older dictionary JSON and describes what a restore would do. */
    @Throws(LibraryBackupException::class)
    suspend fun preview(bytes: ByteArray, mode: DictionaryImportMode): BackupImportPreview

    @Throws(LibraryBackupException::class)
    suspend fun restore(preview: BackupImportPreview)

    companion object {
        const val FORMAT = "foreign-language-learner.library"
        const val MAXIMUM_BYTES = 128L * 1024 * 1024
        const val DICTIONARY_MAXIMUM_BYTES = 64L * 1024 * 1024
    }
}

/**
 * TODO(phase1): replace with the core backup models. Until they land, the preview reads the header of a backup
 * so the sheet can show what the file holds, and export and restore report that the feature is not ready.
 */
class HeaderOnlyLibraryBackupService(@Suppress("unused") private val database: ProfileDatabase) : LibraryBackupService {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun export(): ByteArray =
        throw LibraryBackupException("Library backup export arrives with the shared backup models.")

    @Suppress("ThrowsCount")
    override suspend fun preview(bytes: ByteArray, mode: DictionaryImportMode): BackupImportPreview {
        if (bytes.size > LibraryBackupService.MAXIMUM_BYTES) {
            throw LibraryBackupException("Library backup exceeds 128 MiB.")
        }
        val root = runCatching { json.parseToJsonElement(bytes.decodeToString()).jsonObject }.getOrNull()
            ?: throw LibraryBackupException("Unsupported library backup format or version.")
        if (root["format"]?.jsonPrimitive?.content == LibraryBackupService.FORMAT) {
            return BackupImportPreview.Library(libraryPreview(root), bytes)
        }
        if (bytes.size > LibraryBackupService.DICTIONARY_MAXIMUM_BYTES) {
            throw LibraryBackupException("Backup exceeds the size limit (20 MiB for v1/v2; 64 MiB for v3).")
        }
        if (root["entries"] == null && root["dictionary"] == null) {
            throw LibraryBackupException("Unsupported library backup format or version.")
        }
        val entries = (root["entries"] ?: root["dictionary"]?.jsonObject?.get("entries"))?.jsonArray?.size ?: 0
        val studied = root["readingVocabulary"]?.jsonObject?.get("words")?.jsonArray?.size ?: 0
        return BackupImportPreview.Dictionary(DictionaryImportPreview(mode, entries, studied, listOf(NOT_READY)), bytes)
    }

    private fun libraryPreview(root: JsonObject): LibraryBackupPreview {
        val dictionary = root["dictionary"]?.jsonObject
        val exportedAt = root["exportedAt"]?.jsonPrimitive?.content?.let(::instantOrNull)
        return LibraryBackupPreview(
            exportedAt = exportedAt,
            bookCount = root["books"]?.jsonArray?.size ?: 0,
            matchedBooks = 0,
            dictionaryEntries = dictionary?.get("entries")?.jsonArray?.size ?: 0,
            studiedWords = dictionary?.get("readingVocabulary")?.jsonObject?.get("words")?.jsonArray?.size ?: 0,
            wordExplanations = root["wordExplanations"]?.jsonArray?.size ?: 0,
            hasRound = root["round"] != null,
            issues = listOf(NOT_READY),
        )
    }

    override suspend fun restore(preview: BackupImportPreview) = throw LibraryBackupException(NOT_READY)

    private fun instantOrNull(value: String): Instant? = runCatching { Instant.parse(value) }.getOrNull()

    private companion object {
        const val NOT_READY = "Restoring a backup arrives with the shared backup models."
    }
}
