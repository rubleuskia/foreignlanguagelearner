package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.data.library.BookImportException
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.model.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.BasicTranscriptParser
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.TranscriptParsing
import java.io.File
import java.util.UUID

/**
 * The legacy import: one audio or video file plus its SRT, VTT or TXT transcript, copied straight into
 * `Library/<id>/` as `media.<ext>` and `transcript.<ext>`. Mirrors `MediaImportService.importFiles`.
 */
class MediaImportService(
    private val paths: LibraryPaths,
    private val probe: MediaProbe,
    private val parser: TranscriptParsing = BasicTranscriptParser,
    private val maximumTranscriptBytes: Long = MAXIMUM_TRANSCRIPT_BYTES,
) {
    data class Imported(
        val id: UUID,
        val title: String,
        val mediaKind: String,
        val mediaFilename: String,
        val transcriptFilename: String,
        val duration: Double,
        val document: TranscriptDocument,
    )

    @Throws(BookImportException::class)
    suspend fun importFiles(media: ImportSource, transcript: ImportSource): Imported {
        val size = transcript.size
        if (size != null && size > maximumTranscriptBytes) {
            throw BookImportException("Choose a transcript smaller than 10 MB.")
        }
        val bytes = transcript.open().use { it.readBytesLimited(maximumTranscriptBytes) }
            ?: throw BookImportException("Choose a transcript smaller than 10 MB.")
        val text = BookManifestValidator.utf8OrNull(bytes) ?: throw BookImportException("Choose a UTF-8 transcript.")
        val document = parser.parse(text, transcript.extension)
        val id = UUID.randomUUID()
        val directory = paths.bookDirectory(id)
        if (!directory.mkdirs()) throw BookImportException("Could not create the book folder.")
        var done = false
        try {
            val mediaName = "media.${media.extension}"
            val transcriptName = "transcript.${transcript.extension}"
            val destination = File(directory, mediaName)
            media.open().use { input -> destination.outputStream().use { input.copyTo(it, BUFFER_SIZE) } }
            File(directory, transcriptName).writeBytes(bytes)
            val info = probe.probe(destination)
            if (!info.hasAudio && !info.hasVideo) {
                throw BookImportException("This media format cannot be played on this device.")
            }
            val imported = Imported(
                id = id,
                title = media.nameWithoutExtension,
                mediaKind = if (info.hasVideo) "video" else "audio",
                mediaFilename = mediaName,
                transcriptFilename = transcriptName,
                duration = info.duration,
                document = document,
            )
            done = true
            return imported
        } finally {
            if (!done) directory.deleteRecursively()
        }
    }

    private companion object {
        const val MAXIMUM_TRANSCRIPT_BYTES = 10_000_000L
    }
}
