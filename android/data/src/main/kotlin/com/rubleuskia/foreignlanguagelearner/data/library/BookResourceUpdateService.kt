package com.rubleuskia.foreignlanguagelearner.data.library

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.book.BookTextNormalization
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParser
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.importChecked
import com.rubleuskia.foreignlanguagelearner.data.importing.isSafeRelativePath
import com.rubleuskia.foreignlanguagelearner.data.importing.withImportFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** What a resource update replaces on an existing book (`BookResourceAction` on iOS). */
enum class BookResourceAction(val raw: String) {
    TEXT("text"),
    AUDIO("audio"),
    SYNCHRONIZATION("synchronization"),
    ;

    companion object {
        fun fromRaw(raw: String?): BookResourceAction? = entries.firstOrNull { it.raw == raw }
    }
}

/**
 * Replaces the text, the audio tracks or the synchronization of a book: the staged files move into a journaled
 * generation under the book folder, the record is rewritten in one transaction, then obsolete files go away.
 * A port of `BookResourceUpdateService` and `BookSynchronizationValidator` in the iOS app.
 */
class BookResourceUpdateService(
    private val database: ProfileDatabase,
    private val paths: LibraryPaths,
) {
    /** The tracks a synchronization package must match: a legacy recording counts as one `legacy` track. */
    fun synchronizationTracks(item: LearningItemEntity): List<LearningTrack> {
        if (item.tracks.isNotEmpty()) return item.tracks
        if (!item.hasAudio) return emptyList()
        return listOf(
            LearningTrack(
                id = "legacy",
                title = item.title,
                mediaFilename = item.mediaFilename,
                duration = item.duration,
                lastPosition = item.lastPosition,
                isCompleted = item.isBookCompleted,
            ),
        )
    }

    /** Same recordings in the same order and the same text; word-timing files are remapped to the old track ids. */
    @Suppress("ThrowsCount")
    @Throws(BookImportException::class)
    suspend fun validateSynchronization(prepared: BookImportService.Prepared, item: LearningItemEntity) =
        withImportFiles {
            val existing = synchronizationTracks(item)
            if (prepared.tracks.size != existing.size || prepared.tracks.none { it.alignmentStatus.hasTimedTranscript }) {
                throw BookImportException(
                    "Choose a synchronized book package with the same audio tracks in the same order.",
                )
            }
            val directory = paths.bookDirectory(item.id)
            if (item.transcriptFilename.isNotEmpty()) {
                val oldFile = File(directory, item.transcriptFilename)
                val old = TranscriptParser.parse(oldFile.readText(Charsets.UTF_8), oldFile.extension).text
                val new = File(prepared.stagedBookDirectory, prepared.transcriptFilename).readText(Charsets.UTF_8)
                if (importChecked { BookTextNormalization.normalize(old) != BookTextNormalization.normalize(new) }) {
                    throw BookImportException(
                        "The package text differs from this book. Replace the text separately before adding synchronization.",
                    )
                }
            }
            for ((incoming, old) in prepared.tracks.zip(existing)) {
                val incomingHash = audioHash(File(prepared.stagedBookDirectory, incoming.mediaFilename))
                if (incomingHash != audioHash(File(directory, old.mediaFilename))) {
                    throw BookImportException(
                        LocalizableMessage(
                            "Audio differs for %@. Choose a package made from the current recordings in the displayed order.",
                            old.title,
                        ),
                    )
                }
                incoming.wordTimingsFilename?.let { name ->
                    val file = File(prepared.stagedBookDirectory, name)
                    val value = json.decodeFromString<JsonObject>(file.readText())
                    val remapped = JsonObject(value + ("trackID" to JsonPrimitive(old.id)))
                    JournalFiles.writeAtomically(
                        file,
                        json.encodeToString(JsonObject.serializer(), remapped).toByteArray(),
                    )
                }
            }
        }

    /**
     * Applies the prepared files to the item. [expectedRevision] is the `resourceRevision` the wizard started
     * from; a different one means the book changed meanwhile and the update is refused.
     */
    @Suppress("ThrowsCount", "LongMethod", "CyclomaticComplexMethod")
    @Throws(BookImportException::class, ReadingVocabularyException::class)
    suspend fun apply(
        prepared: BookImportService.Prepared,
        itemID: UUID,
        action: BookResourceAction,
        expectedRevision: String,
    ): LearningItemEntity = withImportFiles {
        val item = database.learningItems().get(itemID) ?: throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
        // Its words follow the video through the captured cues; `YouTubeTranscriptUpdateService` is the only way to replace them.
        if (item.youtubeVideoID != null) {
            throw BookImportException("A YouTube video has its own subtitles. Use “Update subtitles” in its menu.")
        }
        if (item.resourceRevision != expectedRevision) throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
        if (action == BookResourceAction.TEXT && prepared.transcriptFilename.isEmpty()) {
            throw BookImportException("Choose a TXT file.")
        }
        if (action != BookResourceAction.TEXT && prepared.tracks.isEmpty()) {
            throw BookImportException("Choose audio or an audiobook ZIP.")
        }
        val entries = database.dictionaryEntries().all().filter { (it.localSourceItemID ?: it.sourceItemID) == item.id }
        val oldFiles = listOf(item.mediaFilename, item.transcriptFilename) +
            item.tracks.flatMap { listOf(it.mediaFilename, it.subtitleFilename.orEmpty(), it.wordTimingsFilename.orEmpty()) }
        val journalID = UUID.randomUUID()
        val prefix = "${BookResourceJournal.GENERATIONS_DIRECTORY}/${journalID.toString().uppercase()}"
        fun path(name: String?): String = if (name.isNullOrEmpty()) "" else "$prefix/$name"
        val journal = BookResourceJournal(
            id = journalID,
            itemID = item.id,
            obsoleteFiles = oldFiles.filter { it.isNotEmpty() } +
                prepared.tracks.flatMap {
                    listOf(path(it.mediaFilename), path(it.subtitleFilename), path(it.wordTimingsFilename))
                }.filter { it.isNotEmpty() },
            stagingID = prepared.transactionID,
        )
        val generation = journal.directory(paths)
        JournalFiles.write(paths.resourceJournal(journal.id), journal)
        var done = false
        try {
            LibraryFileTransactionService.createDirectory(generation.parentFile!!)
            LibraryFileTransactionService.move(prepared.stagedBookDirectory, generation)
            val wasLegacy = item.tracks.isEmpty()
            val oldTracks = if (action == BookResourceAction.SYNCHRONIZATION) {
                synchronizationTracks(
                    item,
                )
            } else {
                item.tracks
            }
            var updated = item.copy(sourceLanguageLockedByHistory = item.isSourceLanguageLocked)
            var updatedEntries = entries
            when (action) {
                BookResourceAction.TEXT -> {
                    val segments = if (oldTracks.isEmpty()) {
                        TranscriptParser.parse(
                            File(generation, prepared.transcriptFilename).readText(Charsets.UTF_8),
                            "txt",
                        ).segments
                    } else {
                        emptyList()
                    }
                    updated = updated.copy(
                        transcriptFilename = path(prepared.transcriptFilename),
                        segments = segments,
                        readingCharacterOffset = 0,
                        isBookCompleted = false,
                        parts = emptyList(),
                        tracks = oldTracks.map {
                            it.copy(
                                subtitleFilename = null,
                                wordTimingsFilename = null,
                                alignmentStatus = TrackAlignmentStatus.UNTIMED,
                                isCompleted = false,
                                readingCharacterOffset = null,
                            )
                        },
                    )
                }
                BookResourceAction.AUDIO -> {
                    // Replacements get fresh identities, even when a strict package reuses the ids of another recording.
                    val tracks = prepared.tracks.map {
                        LearningTrack(
                            id = UUID.randomUUID().toString().uppercase(),
                            title = it.title,
                            mediaFilename = path(it.mediaFilename),
                            duration = it.duration,
                        )
                    }
                    // Legacy segments are the full reading text when adding or replacing audio.
                    var segments = item.segments.map { TranscriptSegment(text = it.text) }
                    var transcriptFilename = item.transcriptFilename
                    if (oldTracks.isEmpty() && segments.isNotEmpty()) {
                        // A legacy SRT/VTT becomes a genuine untimed full-text file.
                        val filename = "preserved-text.txt"
                        JournalFiles.writeAtomically(
                            File(generation, filename),
                            TranscriptDocument(segments).text.toByteArray(Charsets.UTF_8),
                        )
                        transcriptFilename = path(filename)
                        segments = emptyList()
                    }
                    if (transcriptFilename.isNotEmpty() && oldTracks.isNotEmpty()) segments = emptyList()
                    updated = updated.copy(
                        tracks = tracks,
                        mediaFilename = "",
                        mediaKind = "audio",
                        lastPosition = 0.0,
                        lastTrackID = tracks.firstOrNull()?.id,
                        duration = prepared.duration,
                        parts = emptyList(),
                        isBookCompleted = false,
                        segments = segments,
                        transcriptFilename = transcriptFilename,
                    )
                }
                BookResourceAction.SYNCHRONIZATION -> {
                    if (oldTracks.size != prepared.tracks.size) {
                        throw ReadingVocabularyException(
                            ReadingVocabularyError.CHANGED,
                        )
                    }
                    val tracks = prepared.tracks.zip(oldTracks).map { (incoming, old) ->
                        old.copy(
                            subtitleFilename = incoming.subtitleFilename?.let(::path),
                            wordTimingsFilename = incoming.wordTimingsFilename?.let(::path),
                            alignmentStatus = incoming.alignmentStatus,
                            readingCharacterOffset = null,
                        )
                    }
                    updated = updated.copy(tracks = tracks)
                    if (wasLegacy) {
                        updated = updated.copy(
                            mediaFilename = "",
                            mediaKind = "audio",
                            segments = emptyList(),
                            parts = emptyList(),
                            lastTrackID = oldTracks.firstOrNull()?.id,
                            transcriptFilename = path(prepared.transcriptFilename),
                        )
                        updatedEntries = updatedEntries.map {
                            if (it.sourceTrackID == null) it.copy(sourceTrackID = oldTracks.firstOrNull()?.id) else it
                        }
                    } else if (item.transcriptFilename.isEmpty()) {
                        updated = updated.copy(transcriptFilename = path(prepared.transcriptFilename), isBookCompleted = false)
                    }
                }
            }
            updatedEntries = updatedEntries.map { entry ->
                if (action == BookResourceAction.SYNCHRONIZATION) {
                    // Old cue indices cannot be applied to a changed segmentation; audio ranges stay on the same recordings.
                    entry.copy(segmentIndex = null)
                } else {
                    entry.clearedAudio()
                }
            }
            updated = updated.copy(resourceRevision = journal.id.toString().uppercase())
            val result = updated
            database.withTransaction {
                val current = database.learningItems().get(itemID)
                if (current == null || current.resourceRevision != expectedRevision) {
                    throw ReadingVocabularyException(
                        ReadingVocabularyError.CHANGED,
                    )
                }
                database.learningItems().upsert(result)
                database.dictionaryEntries().upsert(updatedEntries)
            }
            done = true
            cleanup(journal, result)
            paths.resourceJournal(journal.id).delete()
            result
        } finally {
            if (!done) {
                if (generation.exists() && !prepared.stagedBookDirectory.exists()) {
                    runCatching { LibraryFileTransactionService.move(generation, prepared.stagedBookDirectory) }
                }
                paths.resourceJournal(journal.id).delete()
            }
        }
    }

    private fun DictionaryEntryEntity.clearedAudio(): DictionaryEntryEntity = copy(
        audioStart = null,
        audioEnd = null,
        phraseAudioStart = null,
        phraseAudioEnd = null,
        manualAudioStart = null,
        manualAudioEnd = null,
        manualPhraseAudioStart = null,
        manualPhraseAudioEnd = null,
        segmentIndex = null,
    )

    /** Removes the files an applied update made obsolete, never one the record still references. */
    private fun cleanup(journal: BookResourceJournal, item: LearningItemEntity) {
        val references = (
            listOf(item.transcriptFilename, item.mediaFilename, item.coverFilename) +
                item.tracks.flatMap { listOf(it.mediaFilename, it.subtitleFilename.orEmpty(), it.wordTimingsFilename.orEmpty()) }
            ).toSet()
        val directory = paths.bookDirectory(item.id)
        for (name in journal.obsoleteFiles) {
            if (name in references || !isSafeRelativePath(name)) continue
            File(directory, name).deleteRecursively()
        }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = false }

        fun audioHash(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        const val BUFFER_SIZE = 64 * 1024
    }
}
