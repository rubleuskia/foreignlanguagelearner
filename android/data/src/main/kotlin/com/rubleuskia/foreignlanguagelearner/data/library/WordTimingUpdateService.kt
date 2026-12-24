package com.rubleuskia.foreignlanguagelearner.data.library

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSourceResolver
import com.rubleuskia.foreignlanguagelearner.core.audio.WordAudioTimingFile
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportLimits
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifest
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestValidator
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParser
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.Sha256
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.dictionary.ProfilePhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.data.dictionary.audioSnapshot
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.importing.copyStreamed
import com.rubleuskia.foreignlanguagelearner.data.importing.extractData
import com.rubleuskia.foreignlanguagelearner.data.importing.importChecked
import com.rubleuskia.foreignlanguagelearner.data.importing.openArchive
import com.rubleuskia.foreignlanguagelearner.data.importing.pathExtension
import com.rubleuskia.foreignlanguagelearner.data.model.iosString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * "Update phrase audio": takes only the validated word-timing sidecars of a book ZIP into an existing book and moves
 * the automatic audio ranges of its saved phrases to them. Media, reading progress and manual ranges stay in place.
 * Mirrors `WordTimingUpdateService` and `WordTimingUpdateCommit`.
 */
class WordTimingUpdateService(
    private val database: ProfileDatabase,
    private val paths: LibraryPaths,
    private val limits: BookImportLimits = BookImportLimits.standard,
) {
    data class Result(val tracks: Int, val phrases: Int)

    /** The sidecars written under `word-timing-updates/<id>/`, not yet referenced by the book. */
    private class Prepared(val directory: File, val filenames: Map<String, String>)

    suspend fun update(itemID: UUID, source: ImportSource): Result = withContext(Dispatchers.IO) {
        val item = database.learningItems().get(itemID) ?: throw BookImportException("The book is no longer in the library.")
        val staging = paths.openStaging(UUID.randomUUID())
        try {
            val archive = File(staging, "update.zip")
            copyStreamed(source, archive, limits.maximumArchiveBytes)
            val prepared = prepare(archive, item)
            var committed = false
            try {
                val phrases = commit(prepared, itemID, item.tracks.map { it.id })
                committed = true
                Result(prepared.filenames.size, phrases)
            } finally {
                if (!committed) prepared.directory.deleteRecursively()
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    @Suppress("ThrowsCount")
    private fun prepare(archiveFile: File, item: LearningItemEntity): Prepared = openArchive(
        archiveFile,
    ).use { archive ->
        val entries = archive.entries.toList()
        val byPath = entries.associateBy { it.name }
        val manifestEntry = byPath[BookManifest.FILE_NAME]
        if (entries.size > limits.maximumEntries || manifestEntry == null) {
            throw BookImportException("Choose a book ZIP containing word timings.")
        }
        val manifestData = extractData(archive, manifestEntry, limits.maximumManifestBytes.toLong())
        val manifest = importChecked { BookManifestValidator.decode(manifestData, limits = limits) }
        if (manifest.tracks.map { it.id } != item.tracks.map { it.id }) {
            throw BookImportException("This archive has different tracks from the open book.")
        }
        val book = paths.bookDirectory(item.id)
        val relative = "$UPDATES_DIRECTORY/${UUID.randomUUID().iosString()}"
        val directory = File(book, relative)
        LibraryFileTransactionService.createDirectory(directory)
        var done = false
        try {
            val filenames = mutableMapOf<String, String>()
            var total = 0L
            for ((incoming, track) in manifest.tracks.zip(item.tracks)) {
                val path = incoming.wordTimings ?: continue
                val entry = byPath[path]
                    ?: throw BookImportException(
                        LocalizableMessage("Missing word timings or local subtitles for track %@.", track.id),
                    )
                val data = extractData(archive, entry, WordAudioTimingFile.MAXIMUM_BYTES.toLong())
                total += data.size
                if (total > WordAudioTimingFile.MAXIMUM_COMBINED_BYTES) {
                    throw BookImportException("Combined word timings exceed 50 MB.")
                }
                validate(data, track, book)
                JournalFiles.writeAtomically(File(directory, "${track.id}.json"), data)
                filenames[track.id] = "$relative/${track.id}.json"
            }
            if (filenames.isEmpty()) throw BookImportException("This book archive has no word timings.")
            done = true
            Prepared(directory, filenames)
        } finally {
            if (!done) directory.deleteRecursively()
        }
    }

    /** The timings must match the local subtitles token for token and the local recording by hash. */
    private fun validate(data: ByteArray, track: LearningTrack, book: File) {
        val subtitle = track.subtitleFilename
            ?: throw BookImportException(
                LocalizableMessage("Missing word timings or local subtitles for track %@.", track.id),
            )
        val text = File(book, subtitle).readText(Charsets.UTF_8)
        val file = importChecked {
            WordAudioTimingFile.decode(data).also {
                it.applying(TranscriptParser.parse(text, pathExtension(subtitle)), track.id, track.duration)
            }
        }
        if (file.audioSHA256 != File(book, track.mediaFilename).inputStream().use { Sha256.hex(it) }) {
            throw BookImportException(
                LocalizableMessage("This archive's word timings belong to different audio (track %@).", track.id),
            )
        }
    }

    /** Points the tracks at the new files and moves the phrase ranges in one transaction; returns the moved phrases. */
    private suspend fun commit(
        prepared: Prepared,
        itemID: UUID,
        trackIDs: List<String>,
    ): Int = database.withTransaction {
        // Read again: the reader may have saved a position while the archive was checked.
        val current = database.learningItems().get(itemID)
        if (current == null || current.tracks.map { it.id } != trackIDs) {
            throw BookImportException("This archive has different tracks from the open book.")
        }
        val item = current.copy(
            tracks = current.tracks.map { track ->
                prepared.filenames[track.id]?.let { track.copy(wordTimingsFilename = it) } ?: track
            },
        )
        val environment = ProfilePhraseAudioEnvironment(paths)
        val snapshot = listOf(item.audioSnapshot())
        val moved = database.dictionaryEntries().all()
            .filter { (it.localSourceItemID ?: it.sourceItemID) == itemID }
            .mapNotNull { entry ->
                PhraseAudioSourceResolver.resolve(
                    entry.audioSnapshot(),
                    snapshot,
                    environment,
                    ignoreManualRange = true,
                    includePadding = false,
                )?.takeIf { it.usesWordTimings }?.identity?.range
                    ?.let { entry.copy(audioStart = it.start, audioEnd = it.endInclusive) }
            }
        database.learningItems().upsert(item)
        database.dictionaryEntries().upsert(moved)
        moved.size
    }

    private companion object {
        const val UPDATES_DIRECTORY = "word-timing-updates"
    }
}
