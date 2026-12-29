package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportLimits
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestValidator
import com.rubleuskia.foreignlanguagelearner.core.book.CatalogChapterNames
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPartPlanner
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParser
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.keepingProfileOpen
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceAction
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceUpdateService
import com.rubleuskia.foreignlanguagelearner.data.library.BuiltinLibraryIdentity
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryFileTransactionService
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/** The outcome of committing a wizard: the book now in the library, and whether it was already there. */
data class ImportOutcome(val item: LearningItemEntity, val alreadyImported: Boolean)

/** What the wizard decided on the review step. */
data class ImportDecision(
    val preview: BookImportService.Preview,
    val title: String,
    val language: String,
    val orderedTracks: List<BookImportService.PreviewTrack>,
    val transcriptPath: String?,
    /** "custom" with [coverData], "archive", or a bundled cover name. */
    val coverSelection: String,
    val coverData: ByteArray?,
    /** The reviewed word preview the user saw; the import is refused when the text changed since. */
    val reviewedFingerprint: String?,
    val libraryBookID: String? = null,
    /** The bundled cover under a custom or the archive's own one. */
    val bundledCoverName: String = coverSelection.takeIf { it in BookCoverService.bundled } ?: "cover-books",
    /** Chapter names for the library, in the order of [orderedTracks]; the package itself keeps the titles of its manifest. */
    val chapterNames: List<String>? = null,
)

/** A prepared package of the catalog or of the built-in library: what its list says about the book. */
class PackagedBook(
    val id: String,
    val title: String,
    val author: String,
    val language: String,
    /** The bundled cover of the built-in library. */
    val coverName: String?,
    /** Downloads the cover of the catalog; asked only when the package has none of its own. */
    val cover: suspend () -> ByteArray? = { null },
)

/**
 * The commit step of the book wizard and of the legacy media import: the business logic of
 * `BookImportView.commit` and `ImportItemView.importItem`, kept out of the view models.
 *
 * An import writes files and rows of its profile for a screen or the catalog, outside [scope], the scope of that profile:
 * the profile does not close before the import has ended or, cancelled, put its files back.
 */
class LibraryBookImporter(
    private val database: ProfileDatabase,
    private val paths: LibraryPaths,
    private val service: BookImportService,
    private val media: MediaImportService,
    private val updates: BookResourceUpdateService,
    private val scope: CoroutineScope,
) {
    private val bookDirectory: (java.util.UUID) -> File = paths::bookDirectory

    /** Adds a new book. The staged files stay when it fails: the caller tries again or cancels the preview. */
    @Throws(BookImportException::class, ReadingVocabularyException::class)
    suspend fun commitNew(decision: ImportDecision, hasText: Boolean): ImportOutcome =
        scope.keepingProfileOpen { addBook(decision, hasText) }

    @Suppress("ReturnCount", "LongMethod")
    private suspend fun addBook(decision: ImportDecision, hasText: Boolean): ImportOutcome {
        decision.libraryBookID?.let { bookID ->
            BuiltinLibraryIdentity.existing(bookID, database.learningItems().all())?.let {
                return ImportOutcome(it, alreadyImported = true)
            }
        }
        VocabularyTokenizer.language(decision.language)
        val reviewed = reviewedPreview(decision)
        if (hasText && reviewed.fingerprint != decision.reviewedFingerprint) {
            throw ReadingVocabularyException(
                ReadingVocabularyError.CHANGED,
            )
        }
        val prepared = service.prepare(
            preview = decision.preview,
            title = decision.title,
            sourceLanguage = decision.language,
            orderedTracks = decision.orderedTracks,
            transcriptPath = decision.transcriptPath,
            externalTranscript = null,
            coverData = if (decision.coverSelection == "custom") decision.coverData else null,
            useArchiveCover = decision.coverSelection == "archive",
        )
        val staged = service.vocabularyPreview(prepared)
        if (staged.fingerprint != reviewed.fingerprint) throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
        val segments = if (prepared.tracks.isEmpty()) {
            TranscriptParser.parse(
                File(prepared.stagedBookDirectory, prepared.transcriptFilename).readText(Charsets.UTF_8),
                "txt",
            ).segments
        } else {
            emptyList()
        }
        service.movePreparedToLibrary(prepared)
        var done = false
        try {
            val added = LearningItemEntity(
                id = prepared.itemID,
                title = prepared.title,
                mediaKind = if (prepared.tracks.isEmpty()) "text" else "audio",
                mediaFilename = "",
                transcriptFilename = prepared.transcriptFilename,
                duration = prepared.duration,
                segments = segments,
                sourceLanguageCode = prepared.sourceLanguage,
                tracks = decision.chapterNames
                    ?.let { names -> prepared.tracks.zip(names) { track, name -> track.copy(title = name) } }
                    ?: prepared.tracks,
                lastTrackID = prepared.tracks.firstOrNull()?.id,
                coverFilename = prepared.coverFilename.orEmpty(),
                bundledCoverName = decision.bundledCoverName,
                readingVocabularyMigrationVersion = 1,
            )
            val saved = BuiltinLibraryIdentity.commit(database, added, decision.libraryBookID, bookDirectory)
            done = true
            if (saved.id != added.id) {
                service.rollback(prepared)
                service.cancel(decision.preview)
                return ImportOutcome(saved, alreadyImported = true)
            }
            service.complete(prepared)
            return ImportOutcome(added, alreadyImported = false)
        } finally {
            if (!done) withContext(NonCancellable) { service.returnToStaging(prepared) }
        }
    }

    /**
     * A prepared package from the built-in library goes straight into the library, without the wizard
     * (`CatalogImporter.commit` on iOS): title and language from the catalog, the package's own track order,
     * transcript and cover, and chapter names without the author and the title of the book.
     */
    @Throws(BookImportException::class, ReadingVocabularyException::class)
    suspend fun importPackage(archive: File, book: PackagedBook): ImportOutcome =
        scope.keepingProfileOpen { addPackage(archive, book) }

    private suspend fun addPackage(archive: File, book: PackagedBook): ImportOutcome {
        BuiltinLibraryIdentity.existing(book.id, database.learningItems().all())?.let {
            return ImportOutcome(it, alreadyImported = true)
        }
        val preview = service.previewArchive(ImportSource.of(archive))
        try {
            val words = service.vocabularyPreview(preview, preview.selectedTranscript, null)
            val bundled = book.coverName?.takeIf { it in BookCoverService.bundled } ?: "cover-books"
            val cover = if (preview.coverFilename == null) catalogCover(book) else null
            val names = CatalogChapterNames.short(preview.tracks.map { it.title }, book.title, book.author)
            val decision = ImportDecision(
                preview = preview,
                title = book.title,
                language = book.language,
                orderedTracks = preview.tracks,
                transcriptPath = preview.selectedTranscript,
                coverSelection = when {
                    preview.coverFilename != null -> "archive"
                    cover != null -> "custom"
                    else -> bundled
                },
                coverData = cover,
                reviewedFingerprint = words.fingerprint,
                libraryBookID = book.id,
                bundledCoverName = bundled,
                chapterNames = names,
            )
            return addBook(decision, hasText = preview.selectedTranscript != null)
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            // Any failure, cancellation included, drops the staged preview before the error travels on.
            service.cancel(preview)
            throw error
        }
    }

    /** The cover of the catalog as the library keeps it; a book without one is still a book. */
    private suspend fun catalogCover(book: PackagedBook): ByteArray? = try {
        book.cover()?.let(BookCoverService::jpeg)
    } catch (@Suppress("SwallowedException") error: BookImportException) {
        null
    }

    /**
     * Replaces the text, audio or synchronization of an existing book. The staged files stay when it fails: the caller
     * tries again or cancels the preview.
     */
    @Throws(BookImportException::class, ReadingVocabularyException::class)
    suspend fun commitUpdate(
        decision: ImportDecision,
        itemID: java.util.UUID,
        action: BookResourceAction,
        expectedRevision: String,
        hasText: Boolean,
    ): LearningItemEntity = scope.keepingProfileOpen {
        updateBook(decision, itemID, action, expectedRevision, hasText)
    }

    private suspend fun updateBook(
        decision: ImportDecision,
        itemID: java.util.UUID,
        action: BookResourceAction,
        expectedRevision: String,
        hasText: Boolean,
    ): LearningItemEntity {
        VocabularyTokenizer.language(decision.language)
        val reviewed = reviewedPreview(decision)
        if (hasText && action != BookResourceAction.AUDIO && reviewed.fingerprint != decision.reviewedFingerprint) {
            throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
        }
        val prepared = service.prepare(
            preview = decision.preview,
            title = decision.title,
            sourceLanguage = decision.language,
            orderedTracks = decision.orderedTracks,
            transcriptPath = decision.transcriptPath,
            externalTranscript = null,
            coverData = null,
            useArchiveCover = true,
        )
        val staged = service.vocabularyPreview(prepared)
        if (staged.fingerprint != reviewed.fingerprint) throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
        val item = database.learningItems().get(itemID) ?: throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
        if (action == BookResourceAction.SYNCHRONIZATION) updates.validateSynchronization(prepared, item)
        val result = updates.apply(prepared, itemID, action, expectedRevision)
        service.cancel(decision.preview)
        return result
    }

    /** Audio or video with an SRT, VTT or TXT transcript, optionally split into parts (`ImportItemView`). */
    @Throws(BookImportException::class, ReadingVocabularyException::class)
    suspend fun importMedia(
        mediaSource: ImportSource,
        transcript: ImportSource,
        language: String,
        reviewedFingerprint: String?,
        partMinutes: Int?,
    ): LearningItemEntity = scope.keepingProfileOpen {
        addMedia(mediaSource, transcript, language, reviewedFingerprint, partMinutes)
    }

    @Suppress("ThrowsCount")
    private suspend fun addMedia(
        mediaSource: ImportSource,
        transcript: ImportSource,
        language: String,
        reviewedFingerprint: String?,
        partMinutes: Int?,
    ): LearningItemEntity = withImportFiles {
        val languageCode = VocabularyTokenizer.language(language)
        val latest = transcriptPreview(transcript)
        if (latest.fingerprint != reviewedFingerprint) throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
        val imported = media.importFiles(mediaSource, transcript)
        val directory = paths.bookDirectory(imported.id)
        var done = false
        try {
            val committed = VocabularyImportPreview.of(imported.document.text)
            if (committed.fingerprint != latest.fingerprint) {
                throw ReadingVocabularyException(
                    ReadingVocabularyError.CHANGED,
                )
            }
            val parts = partMinutes?.let {
                LearningPartPlanner.makeParts(imported.document.segments, imported.duration, it * SECONDS_PER_MINUTE)
            }.orEmpty()
            if (partMinutes != null && parts.isEmpty()) {
                throw BookImportException(
                    "Splitting needs a timed transcript and media longer than the selected part length.",
                )
            }
            ensureActive()
            val item = LearningItemEntity(
                id = imported.id,
                title = imported.title,
                mediaKind = imported.mediaKind,
                mediaFilename = imported.mediaFilename,
                transcriptFilename = imported.transcriptFilename,
                duration = imported.duration,
                segments = imported.document.segments,
                parts = parts,
                sourceLanguageCode = languageCode,
                readingVocabularyMigrationVersion = 1,
            )
            database.learningItems().upsert(item)
            done = true
            item
        } finally {
            if (!done) directory.deleteRecursively()
        }
    }

    /** The words the wizard shows for a preview; the same call the commit repeats to detect a changed file. */
    @Throws(BookImportException::class)
    suspend fun reviewedPreview(decision: ImportDecision): VocabularyImportPreview =
        wizardPreview(decision.preview, decision.transcriptPath)

    @Throws(BookImportException::class)
    suspend fun wizardPreview(
        preview: BookImportService.Preview,
        transcriptPath: String?,
    ): VocabularyImportPreview = service.vocabularyPreview(preview, transcriptPath, null)

    /** The words of a transcript about to be imported through the legacy path. */
    @Throws(BookImportException::class)
    suspend fun transcriptPreview(transcript: ImportSource): VocabularyImportPreview = withImportFiles {
        val copy = tempCopy(transcript)
        try {
            VocabularyImportPreview.of(TranscriptParser.parse(readUtf8(copy), transcript.extension).text)
        } finally {
            copy.delete()
        }
    }

    private fun readUtf8(file: File): String {
        val bytes = file.readBytes()
        if (bytes.isEmpty() || bytes.size > BookImportLimits.standard.maximumTranscriptBytes) {
            throw BookImportException("Transcript must be nonempty and smaller than 10 MB.")
        }
        return BookManifestValidator.decodeUtf8(bytes) ?: throw BookImportException("Choose a UTF-8 transcript.")
    }

    /** A document opened through the Storage Access Framework is copied once so the preview can be hashed as a file. */
    private fun tempCopy(source: ImportSource): File {
        val file = paths.openStagedCopy(source.extension.ifEmpty { "txt" })
        LibraryFileTransactionService.createDirectory(paths.importStaging)
        source.open().use { input -> file.outputStream().use { input.copyTo(it, BUFFER_SIZE) } }
        return file
    }

    private companion object {
        const val SECONDS_PER_MINUTE = 60.0
    }
}
