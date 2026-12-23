package com.rubleuskia.foreignlanguagelearner.data.youtube

import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.importing.BookCoverService
import com.rubleuskia.foreignlanguagelearner.data.library.JournalFiles
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Adds a captured video to the library: a `youtube` item without a media file, the cues as its timed text, the
 * thumbnail as its cover when one could be downloaded (the save step of `YouTubeImportView` on iOS). The video
 * streams from YouTube in the reader; only the transcript lives on the device.
 */
class YouTubeImportService(
    private val database: ProfileDatabase,
    private val paths: LibraryPaths,
    private val covers: YouTubeCoverService,
) {
    /** The item for [payload]: the existing one when this capture was already saved, else a new row and folder. */
    @Throws(YouTubeImportException::class, ReadingVocabularyException::class, BookImportException::class)
    suspend fun add(payload: YouTubeImport, language: String): LearningItemEntity = withContext(Dispatchers.IO) {
        val value = payload.validated()
        VocabularyTokenizer.language(language)
        database.learningItems().get(value.id)?.let { return@withContext it }
        val cover = covers.fetch(value.videoID)
        val root = paths.bookDirectory(value.id)
        if (!root.isDirectory && !root.mkdirs()) throw BookImportException("Could not create the book folder.")
        var done = false
        try {
            if (cover != null) JournalFiles.writeAtomically(File(root, BookCoverService.FILE_NAME), cover)
            val item = LearningItemEntity(
                id = value.id,
                title = value.title,
                mediaKind = MEDIA_KIND,
                mediaFilename = "",
                transcriptFilename = "",
                duration = value.duration,
                segments = value.segments,
                sourceLanguageCode = language,
                youtubeVideoID = value.videoID,
                youtubeSourceURL = value.watchURL,
                coverFilename = if (cover != null) BookCoverService.FILE_NAME else "",
                readingVocabularyMigrationVersion = 1,
            )
            database.learningItems().upsert(item)
            done = true
            item
        } finally {
            if (!done) root.deleteRecursively()
        }
    }

    companion object {
        /** `mediaKind` of a YouTube item, as on iOS. */
        const val MEDIA_KIND = "youtube"
    }
}
