package com.rubleuskia.foreignlanguagelearner.cloud

import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportDecision
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.importing.LibraryBookImporter
import java.io.File

/**
 * Puts the aligned package of a cloud alignment into the library as a new book: the package's own title, language,
 * track order, transcript and cover, with no catalog identity. iOS opens the import wizard on the downloaded ZIP;
 * on Android the package is complete and goes straight in, like a catalog download.
 */
class CloudAlignmentImporter(
    private val service: BookImportService,
    private val importer: LibraryBookImporter,
) {
    suspend fun import(archive: File, language: String): LearningItemEntity {
        val preview = service.previewArchive(ImportSource.of(archive))
        try {
            val words = service.vocabularyPreview(preview, preview.selectedTranscript, null)
            val decision = ImportDecision(
                preview = preview,
                title = preview.title,
                language = preview.sourceLanguage.ifEmpty { language },
                orderedTracks = preview.tracks,
                transcriptPath = preview.selectedTranscript,
                externalTranscript = null,
                coverSelection = if (preview.coverFilename != null) "archive" else "cover-books",
                coverData = null,
                reviewedFingerprint = words.fingerprint,
            )
            return importer.commitNew(decision, hasText = preview.selectedTranscript != null).item
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            // Any failure, cancellation included, drops the staged preview before the error travels on.
            service.cancel(preview)
            throw error
        }
    }
}
