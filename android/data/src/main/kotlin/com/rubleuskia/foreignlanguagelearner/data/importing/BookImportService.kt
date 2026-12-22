package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.data.library.BookImportException
import com.rubleuskia.foreignlanguagelearner.data.library.BookPaths
import com.rubleuskia.foreignlanguagelearner.data.library.ImportJournal
import com.rubleuskia.foreignlanguagelearner.data.library.JournalFiles
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryFileTransactionService
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.model.LearningTrack
import com.rubleuskia.foreignlanguagelearner.data.model.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.model.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.data.model.iosString
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.BasicTranscriptParser
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.BasicVocabularyTokenizer
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingTextSource
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.TranscriptParsing
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyTokenizing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.File
import java.io.InputStream
import java.util.Base64
import java.util.UUID
import java.util.zip.CRC32
import kotlin.coroutines.coroutineContext

/**
 * Stages a book under `ImportStaging/<transaction>/` (archive, transcript candidates and the `book/` folder that
 * becomes `Library/<item>/`), then moves it into the library under an import journal. One operation at a time per
 * profile, as the iOS actor. Mirrors `BookImportService`.
 */
@Suppress("TooManyFunctions", "LargeClass")
class BookImportService(
    private val paths: LibraryPaths,
    private val probe: MediaProbe,
    private val limits: BookImportLimits = BookImportLimits.standard,
    private val parser: TranscriptParsing = BasicTranscriptParser,
    private val tokenizer: VocabularyTokenizing = BasicVocabularyTokenizer,
    private val wordTimings: WordTimingsValidating = BasicWordTimingsValidator(parser),
    private val availableBytes: (File) -> Long = { it.usableSpace },
) {
    data class PreviewTrack(
        val id: String,
        val title: String,
        val sourcePath: String,
        val mediaFilename: String,
        val subtitleFilename: String?,
        val duration: Double,
        val alignmentStatus: TrackAlignmentStatus,
        val wordTimingsFilename: String? = null,
    )

    data class Preview(
        val id: UUID,
        val itemID: UUID,
        val title: String,
        val sourceLanguage: String,
        val tracks: List<PreviewTrack>,
        val transcriptCandidates: List<String>,
        val selectedTranscript: String?,
        val isManifestPackage: Boolean,
        val ignoredFileCount: Int,
        val coverFilename: String? = null,
    )

    data class Prepared(
        val transactionID: UUID,
        val itemID: UUID,
        val title: String,
        val sourceLanguage: String,
        val tracks: List<LearningTrack>,
        val transcriptFilename: String,
        val duration: Double,
        val stagedBookDirectory: File,
        val coverFilename: String? = null,
    )

    private val lock = Mutex()
    private val vocabularyCache = mutableMapOf<String, VocabularyImportPreview>()
    private val manifests = mutableMapOf<UUID, BookManifest>()

    /** Stage independent resources through the same checked prepare/commit path as ZIP books. */
    @Throws(BookImportException::class)
    suspend fun previewFiles(audio: ImportSource?, text: ImportSource?): Preview = lock.withLock {
        withContext(Dispatchers.IO) {
            if (audio == null && text == null) throw BookImportException("Choose text or audio to start.")
            val id = UUID.randomUUID()
            val root = paths.staging(id)
            val book = File(root, BOOK_DIRECTORY)
            LibraryFileTransactionService.createDirectory(book)
            var done = false
            try {
                var tracks = emptyList<PreviewTrack>()
                if (audio != null) {
                    val name = "audio/${UUID.randomUUID().iosString()}.${audio.extension}"
                    val destination = File(book, name)
                    copyStreamed(audio, destination, limits.maximumAudioBytes)
                    val duration = probeAudio(destination)
                    tracks = listOf(
                        PreviewTrack(
                            id = UUID.randomUUID().iosString(),
                            title = audio.nameWithoutExtension,
                            sourcePath = audio.displayName,
                            mediaFilename = name,
                            subtitleFilename = null,
                            duration = duration,
                            alignmentStatus = TrackAlignmentStatus.UNTIMED,
                        ),
                    )
                }
                var candidates = emptyList<String>()
                if (text != null) {
                    if (text.extension != "txt") {
                        throw BookImportException(
                            "Choose a UTF-8 TXT file. For SRT/VTT use audio or video with subtitles.",
                        )
                    }
                    val destination = File(File(root, CANDIDATES_DIRECTORY), candidateName(text.displayName))
                    copyStreamed(text, destination, limits.maximumTranscriptBytes.toLong())
                    cachedVocabulary(destination, "txt")
                    candidates = listOf(text.displayName)
                }
                val preview = Preview(
                    id = id,
                    itemID = UUID.randomUUID(),
                    title = (text ?: audio!!).nameWithoutExtension,
                    sourceLanguage = DEFAULT_LANGUAGE,
                    tracks = tracks,
                    transcriptCandidates = candidates,
                    selectedTranscript = candidates.firstOrNull(),
                    isManifestPackage = false,
                    ignoredFileCount = 0,
                )
                done = true
                preview
            } finally {
                if (!done) root.deleteRecursively()
            }
        }
    }

    @Throws(BookImportException::class)
    suspend fun previewArchive(source: ImportSource): Preview = lock.withLock {
        withContext(Dispatchers.IO) {
            val size = source.size
            if (size != null && (size <= 0 || size > limits.maximumArchiveBytes)) {
                throw BookImportException("ZIP must be nonempty and no larger than 4 GiB.")
            }
            val transactionID = UUID.randomUUID()
            val root = paths.staging(transactionID)
            val archiveFile = File(root, ARCHIVE_NAME)
            LibraryFileTransactionService.createDirectory(root)
            var done = false
            try {
                copyStreamed(source, archiveFile, limits.maximumArchiveBytes)
                if (archiveFile.length() == 0L) {
                    throw BookImportException("ZIP must be nonempty and no larger than 4 GiB.")
                }
                val preview = openArchive(archiveFile).use { archive ->
                    val entries = archive.entries.toList()
                    if (entries.size > limits.maximumEntries) {
                        throw BookImportException("ZIP contains more than 1,000 entries.")
                    }
                    validateEntries(entries)
                    checkCapacity(entries, root)
                    val manifestEntry = entries.firstOrNull { it.name == BookManifest.FILE_NAME && it.isFile }
                    if (manifestEntry != null) {
                        previewManifest(archive, entries, manifestEntry, transactionID, root)
                    } else {
                        previewRaw(archive, entries, transactionID, root, source.nameWithoutExtension)
                    }
                }
                done = true
                preview
            } finally {
                if (!done) root.deleteRecursively()
            }
        }
    }

    /** Read-only analysis serialized with staging cleanup, as on iOS. */
    @Throws(BookImportException::class)
    suspend fun vocabularyPreview(
        preview: Preview,
        transcriptPath: String?,
        externalTranscript: File?,
    ): VocabularyImportPreview =
        lock.withLock {
            withContext(Dispatchers.IO) {
                val root = paths.staging(preview.id)
                val file = externalTranscript
                    ?: (transcriptPath ?: preview.selectedTranscript)?.let { File(File(root, CANDIDATES_DIRECTORY), candidateName(it)) }
                    ?: return@withContext VocabularyImportPreview.combined(emptyList())
                val book = File(root, BOOK_DIRECTORY)
                val values = mutableListOf(cachedVocabulary(file, "txt"))
                for (track in preview.tracks) {
                    track.subtitleFilename?.let { values += cachedVocabulary(File(book, it)) }
                }
                VocabularyImportPreview.combined(values)
            }
        }

    @Throws(BookImportException::class)
    suspend fun vocabularyPreview(prepared: Prepared): VocabularyImportPreview = lock.withLock {
        withContext(Dispatchers.IO) {
            val values = mutableListOf<VocabularyImportPreview>()
            if (prepared.transcriptFilename.isNotEmpty()) {
                values += cachedVocabulary(File(prepared.stagedBookDirectory, prepared.transcriptFilename), "txt")
            }
            for (track in prepared.tracks) {
                track.subtitleFilename?.let { values += cachedVocabulary(File(prepared.stagedBookDirectory, it)) }
            }
            VocabularyImportPreview.combined(values)
        }
    }

    private fun cachedVocabulary(file: File, fileExtension: String? = null): VocabularyImportPreview {
        val source = ReadingTextSource(null, file, fileExtension ?: file.extension)
        val key = source.cacheKey(tokenizer.version)
        vocabularyCache[key]?.let { return it }
        val value = VocabularyImportPreview.file(
            file,
            source.fileExtension,
            limits.maximumTranscriptBytes,
            parser,
            tokenizer,
        )
        if (source.cacheKey(tokenizer.version) != key) throw ReadingVocabularyException.Changed()
        vocabularyCache[key] = value
        return value
    }

    private fun supportedManifestLanguage(language: String): String {
        if (!SourceLanguage.isSupported(language)) {
            throw BookImportException(
                "This new package uses an unsupported source language ($language). Supported: en, fr, es, de, it, pl.",
            )
        }
        return SourceLanguage.canonical(language)
    }

    @Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod", "ThrowsCount")
    @Throws(BookImportException::class)
    suspend fun prepare(
        preview: Preview,
        title: String,
        sourceLanguage: String? = null,
        orderedTracks: List<PreviewTrack>,
        transcriptPath: String?,
        externalTranscript: ImportSource?,
        coverData: ByteArray? = null,
        useArchiveCover: Boolean = true,
    ): Prepared = lock.withLock {
        withContext(Dispatchers.IO) {
            val cleanTitle = title.trim()
            if (cleanTitle.isEmpty() || cleanTitle.codePointCount(0, cleanTitle.length) > BookImportLimits.MAXIMUM_TITLE_SCALARS) {
                throw BookImportException("Book title must contain 1–500 Unicode scalars.")
            }
            val language = SourceLanguage.canonical(sourceLanguage ?: preview.sourceLanguage)
            if (!SourceLanguage.isSupported(language)) {
                throw BookImportException(
                    "Choose English, French, Spanish, German, Italian or Polish as the source language.",
                )
            }
            val languageBytes = language.toByteArray().size
            if (!BookManifestValidator.language.matches(language) || languageBytes > BookImportLimits.MAXIMUM_LANGUAGE_BYTES) {
                throw BookImportException("Source language must be an ASCII language tag.")
            }
            val orderedIDs = orderedTracks.map { it.id }
            if (orderedIDs.toSet() != preview.tracks.map { it.id }.toSet() || orderedIDs.size != preview.tracks.size) {
                throw BookImportException("Track order contains missing or duplicate tracks.")
            }
            if (preview.isManifestPackage && orderedTracks.map { it.id } != preview.tracks.map { it.id }) {
                throw BookImportException("Manifest track order cannot be changed because it may carry text mappings.")
            }
            if (preview.isManifestPackage && orderedTracks.map { it.title } != preview.tracks.map { it.title }) {
                throw BookImportException("Manifest track titles cannot be edited during import.")
            }
            val root = paths.staging(preview.id)
            val book = File(root, BOOK_DIRECTORY)
            val cover = File(book, BookCoverService.FILE_NAME)
            val archiveCover = File(root, ARCHIVE_COVER_NAME)
            when {
                coverData != null -> JournalFiles.writeAtomically(cover, BookCoverService.jpeg(coverData))
                useArchiveCover && archiveCover.exists() -> JournalFiles.writeAtomically(
                    cover,
                    archiveCover.readBytes(),
                )
                !useArchiveCover && cover.exists() -> cover.delete()
            }
            val transcriptDestination = File(book, TRANSCRIPT_NAME)
            if (transcriptDestination.exists()) transcriptDestination.delete()
            val candidates = File(root, CANDIDATES_DIRECTORY)
            when {
                externalTranscript != null ->
                    copyStreamed(externalTranscript, transcriptDestination, limits.maximumTranscriptBytes.toLong())
                transcriptPath != null -> {
                    val candidate = File(candidates, candidateName(transcriptPath))
                    if (!candidate.exists()) {
                        throw BookImportException("Choose a transcript from the ZIP or a separate TXT file.")
                    }
                    candidate.copyTo(transcriptDestination)
                }
                preview.selectedTranscript != null ->
                    File(candidates, candidateName(preview.selectedTranscript)).copyTo(transcriptDestination)
            }
            val hasTranscript = transcriptDestination.exists()
            if (!hasTranscript && orderedTracks.isEmpty()) throw BookImportException("Choose text or audio to start.")
            val transcriptData = if (hasTranscript) transcriptDestination.readBytes() else ByteArray(0)
            if (hasTranscript) {
                val text = transcriptData.takeIf { it.isNotEmpty() && it.size <= limits.maximumTranscriptBytes }
                    ?.let(BookManifestValidator::utf8OrNull)
                if (text == null || text.isBlank()) {
                    throw BookImportException("Transcript must be nonempty UTF-8 under 10 MB.")
                }
            }
            val manifest = manifests[preview.id]
            if (manifest != null) {
                BookManifestValidator.validate(manifest, transcriptData, limits)
                writeManifest(
                    manifest.copy(title = cleanTitle, sourceLanguage = language),
                    File(book, BookManifest.FILE_NAME),
                )
            } else if (hasTranscript && orderedTracks.isNotEmpty()) {
                val tracks = orderedTracks.map {
                    BookManifest.Track(
                        id = it.id,
                        title = it.title,
                        audio = it.mediaFilename,
                        alignmentStatus = BookManifest.AlignmentStatus.UNTIMED,
                    )
                }
                writeManifest(
                    BookManifest(
                        format = BookManifest.FORMAT_IDENTIFIER,
                        schemaVersion = BookManifest.SCHEMA_VERSION,
                        title = cleanTitle,
                        sourceLanguage = language,
                        transcript = TRANSCRIPT_NAME,
                        tracks = tracks,
                    ),
                    File(book, BookManifest.FILE_NAME),
                )
            }
            val learningTracks = orderedTracks.map {
                LearningTrack(
                    id = it.id,
                    title = it.title,
                    mediaFilename = it.mediaFilename,
                    subtitleFilename = it.subtitleFilename,
                    wordTimingsFilename = it.wordTimingsFilename,
                    duration = it.duration,
                    alignmentStatus = it.alignmentStatus,
                )
            }
            val duration = learningTracks.sumOf { it.duration }
            if (!duration.isFinite()) throw BookImportException("Combined duration is invalid.")
            Prepared(
                transactionID = preview.id,
                itemID = preview.itemID,
                title = cleanTitle,
                sourceLanguage = language,
                tracks = learningTracks,
                transcriptFilename = if (hasTranscript) TRANSCRIPT_NAME else "",
                duration = duration,
                stagedBookDirectory = book,
                coverFilename = if (cover.exists()) BookCoverService.FILE_NAME else null,
            )
        }
    }

    /** Writes the `prepared` journal, then moves `book/` to `Library/<item>/`; the caller inserts the record next. */
    @Throws(BookImportException::class)
    suspend fun movePreparedToLibrary(prepared: Prepared) = lock.withLock {
        withContext(Dispatchers.IO) {
            coroutineContext.ensureActive()
            val final = paths.bookDirectory(prepared.itemID)
            if (final.exists()) throw BookImportException("Import destination already exists.")
            JournalFiles.write(
                paths.importJournal(prepared.transactionID),
                ImportJournal(prepared.transactionID, prepared.itemID, ImportJournal.State.PREPARED),
            )
            LibraryFileTransactionService.move(prepared.stagedBookDirectory, final)
        }
    }

    suspend fun complete(prepared: Prepared) = lock.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                JournalFiles.write(
                    paths.importJournal(prepared.transactionID),
                    ImportJournal(prepared.transactionID, prepared.itemID, ImportJournal.State.COMMITTED),
                )
            }
            cleanup(prepared.transactionID, removeFinal = false, itemID = prepared.itemID)
        }
    }

    suspend fun rollback(prepared: Prepared) = lock.withLock {
        withContext(Dispatchers.IO) { cleanup(prepared.transactionID, removeFinal = true, itemID = prepared.itemID) }
    }

    suspend fun cancel(preview: Preview) = lock.withLock {
        withContext(Dispatchers.IO) { cleanup(preview.id, removeFinal = false, itemID = preview.itemID) }
    }

    private fun cleanup(transactionID: UUID, removeFinal: Boolean, itemID: UUID) {
        if (removeFinal) paths.bookDirectory(itemID).deleteRecursively()
        paths.staging(transactionID).deleteRecursively()
        paths.importJournal(transactionID).delete()
        manifests.remove(transactionID)
        vocabularyCache.clear()
    }

    @Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod", "ThrowsCount")
    private suspend fun previewManifest(
        archive: ZipFile,
        entries: List<ZipArchiveEntry>,
        manifestEntry: ZipArchiveEntry,
        transactionID: UUID,
        root: File,
    ): Preview {
        val manifestData = extractData(archive, manifestEntry, limits.maximumManifestBytes.toLong())
        val manifest = BookManifestValidator.decode(manifestData, limits = limits)
        val byPath = entries.associateBy { it.name }
        val allowed = setOf(BookManifest.FILE_NAME, manifest.transcript) +
            manifest.tracks.flatMap { listOfNotNull(it.audio, it.subtitle, it.wordTimings) } +
            BookPackageSupplement.entries.map { it.fileName }
        val unknown = entries.firstOrNull {
            it.isFile && it.name !in allowed && !BookCoverService.isCoverPath(it.name) && !isSystemMetadata(it.name)
        }
        if (unknown != null) throw BookImportException("Strict package contains unreferenced file: ${unknown.name}")
        for (supplement in BookPackageSupplement.entries) {
            val entry = byPath[supplement.fileName] ?: continue
            if (!entry.isFile || entry.size > supplement.maximumBytes) {
                throw BookImportException(
                    "Package resource ${supplement.fileName} exceeds its ${supplement.maximumBytes}-byte limit or is not a file.",
                )
            }
        }
        val transcriptEntry = byPath[manifest.transcript]?.takeIf { it.isFile }
            ?: throw BookImportException("Manifest transcript is missing.")
        val transcript = extractData(archive, transcriptEntry, limits.maximumTranscriptBytes.toLong())
        BookManifestValidator.validate(manifest, transcript, limits)
        val candidates = File(root, CANDIDATES_DIRECTORY)
        LibraryFileTransactionService.createDirectory(candidates)
        JournalFiles.writeAtomically(File(candidates, candidateName(manifest.transcript)), transcript)
        val book = File(root, BOOK_DIRECTORY)
        LibraryFileTransactionService.createDirectory(File(book, "audio"))
        LibraryFileTransactionService.createDirectory(File(book, "subtitles"))
        var subtitleTotal = 0L
        var wordTimingTotal = 0L
        val previewTracks = mutableListOf<PreviewTrack>()
        for (track in manifest.tracks) {
            coroutineContext.ensureActive()
            val audioEntry = byPath[track.audio]?.takeIf { it.isFile }
                ?: throw BookImportException("Missing audio for track ${track.id}.")
            if (audioEntry.size > limits.maximumAudioBytes) {
                throw BookImportException("Track ${track.id} exceeds the 2 GiB audio limit.")
            }
            val mediaFilename = "audio/${track.id}.${BookPaths.extension(track.audio)}"
            val audioDestination = File(book, mediaFilename)
            extractFile(archive, audioEntry, audioDestination, limits.maximumAudioBytes)
            val duration = probeAudio(audioDestination)
            var subtitleFilename: String? = null
            track.subtitle?.let { subtitle ->
                val subtitleEntry = byPath[subtitle]?.takeIf { it.isFile }
                    ?: throw BookImportException("Missing subtitles for track ${track.id}.")
                if (subtitleEntry.size >= limits.maximumSubtitleBytes) {
                    throw BookImportException("Track ${track.id} subtitles reach the 10 MB limit.")
                }
                subtitleTotal += subtitleEntry.size
                if (subtitleTotal > limits.maximumCombinedSubtitleBytes) {
                    throw BookImportException("Combined subtitles exceed 50 MB.")
                }
                val name = "subtitles/${track.id}.${BookPaths.extension(subtitle)}"
                val destination = File(book, name)
                extractFile(archive, subtitleEntry, destination, limits.maximumSubtitleBytes - 1L)
                validateSubtitle(destination, duration)
                subtitleFilename = name
            }
            var wordTimingsFilename: String? = null
            track.wordTimings?.let { path ->
                val entry = byPath[path]?.takeIf { it.isFile && it.size <= BookImportLimits.MAXIMUM_WORD_TIMINGS_BYTES }
                val subtitles = subtitleFilename
                if (entry == null || subtitles == null) {
                    throw BookImportException("Missing or oversized word timings for track ${track.id}.")
                }
                wordTimingTotal += entry.size
                if (wordTimingTotal > BookImportLimits.MAXIMUM_COMBINED_WORD_TIMINGS_BYTES) {
                    throw BookImportException("Combined word timings exceed 50 MB.")
                }
                val name = "word-timings/${track.id}.json"
                val destination = File(book, name)
                extractFile(archive, entry, destination, BookImportLimits.MAXIMUM_WORD_TIMINGS_BYTES)
                wordTimings.validate(destination, File(book, subtitles), audioDestination, track.id, duration)
                wordTimingsFilename = name
            }
            previewTracks += PreviewTrack(
                id = track.id,
                title = track.title,
                sourcePath = track.audio,
                mediaFilename = mediaFilename,
                subtitleFilename = subtitleFilename,
                duration = duration,
                alignmentStatus = track.alignmentStatus.status,
                wordTimingsFilename = wordTimingsFilename,
            )
        }
        for (supplement in BookPackageSupplement.entries) {
            val entry = byPath[supplement.fileName] ?: continue
            extractFile(archive, entry, File(book, supplement.fileName), supplement.maximumBytes)
        }
        val cover = extractCover(archive, entries, book)
        val trimmed = manifest.copy(title = manifest.title.trim())
        manifests[transactionID] = trimmed
        return Preview(
            id = transactionID,
            itemID = UUID.randomUUID(),
            title = trimmed.title,
            sourceLanguage = supportedManifestLanguage(manifest.sourceLanguage),
            tracks = previewTracks,
            transcriptCandidates = listOf(manifest.transcript),
            selectedTranscript = manifest.transcript,
            isManifestPackage = true,
            ignoredFileCount = entries.count { isSystemMetadata(it.name) },
            coverFilename = cover,
        )
    }

    @Suppress("LongMethod")
    private suspend fun previewRaw(
        archive: ZipFile,
        entries: List<ZipArchiveEntry>,
        transactionID: UUID,
        root: File,
        suggestedTitle: String,
    ): Preview {
        val files = entries.filter { it.isFile && !isSystemMetadata(it.name) }
        val audio = files.filter { BookPaths.extension(it.name) in BookManifestValidator.AUDIO_EXTENSIONS }
            .sortedWith(naturalPathOrder)
        if (audio.size !in 1..limits.maximumTracks) {
            throw BookImportException("Raw ZIP must contain 1–100 supported audio files.")
        }
        val transcripts = files.filter { BookPaths.extension(it.name) == "txt" }.sortedWith(naturalPathOrder)
        val candidates = File(root, CANDIDATES_DIRECTORY)
        val book = File(root, BOOK_DIRECTORY)
        LibraryFileTransactionService.createDirectory(candidates)
        LibraryFileTransactionService.createDirectory(File(book, "audio"))
        for (entry in transcripts) {
            extractFile(
                archive,
                entry,
                File(candidates, candidateName(entry.name)),
                limits.maximumTranscriptBytes.toLong(),
            )
        }
        val tracks = mutableListOf<PreviewTrack>()
        for (entry in audio) {
            coroutineContext.ensureActive()
            if (entry.size > limits.maximumAudioBytes) {
                throw BookImportException("Audio file exceeds 2 GiB: ${entry.name}")
            }
            val id = UUID.randomUUID().iosString()
            val mediaFilename = "audio/$id.${BookPaths.extension(entry.name)}"
            val destination = File(book, mediaFilename)
            extractFile(archive, entry, destination, limits.maximumAudioBytes)
            val duration = probeAudio(destination)
            tracks += PreviewTrack(
                id = id,
                title = BookPaths.nameWithoutExtension(entry.name),
                sourcePath = entry.name,
                mediaFilename = mediaFilename,
                subtitleFilename = null,
                duration = duration,
                alignmentStatus = TrackAlignmentStatus.UNTIMED,
            )
        }
        val cover = extractCover(archive, entries, book)
        val known = (audio + transcripts).map {
            it.name
        }.toSet() + files.filter { BookCoverService.isCoverPath(it.name) }.map { it.name }
        return Preview(
            id = transactionID,
            itemID = UUID.randomUUID(),
            title = suggestedTitle,
            sourceLanguage = DEFAULT_LANGUAGE,
            tracks = tracks,
            transcriptCandidates = transcripts.map { it.name },
            selectedTranscript = transcripts.singleOrNull()?.name,
            isManifestPackage = false,
            ignoredFileCount = files.count { it.name !in known },
            coverFilename = cover,
        )
    }

    /** Prefer a root cover, then deterministic lexical order for nested covers. */
    private fun extractCover(archive: ZipFile, entries: List<ZipArchiveEntry>, book: File): String? {
        val entry = entries.filter { it.isFile && !isSystemMetadata(it.name) && BookCoverService.isCoverPath(it.name) }
            .sortedWith(compareBy<ZipArchiveEntry> { it.name.count { c -> c == '/' } }.thenBy { it.name })
            .firstOrNull() ?: return null
        val normalized = BookCoverService.jpeg(extractData(archive, entry, BookCoverService.MAXIMUM_BYTES.toLong()))
        JournalFiles.writeAtomically(File(book, BookCoverService.FILE_NAME), normalized)
        // Keep the archive original available when a failed/reviewed import changes cover choices.
        JournalFiles.writeAtomically(File(book.parentFile, ARCHIVE_COVER_NAME), normalized)
        return BookCoverService.FILE_NAME
    }

    @Suppress("ThrowsCount", "CyclomaticComplexMethod")
    private fun validateEntries(entries: List<ZipArchiveEntry>) {
        val keys = mutableSetOf<String>()
        val fileKeys = mutableSetOf<String>()
        val directoryKeys = mutableSetOf<String>()
        var total = 0L
        for (entry in entries) {
            val checkedPath = if (entry.isDirectory && entry.name.endsWith("/")) entry.name.dropLast(1) else entry.name
            BookPaths.validate(checkedPath)
            if (entry.isUnixSymlink) throw BookImportException("Symbolic links are not allowed in book archives.")
            if (entry.size < 0) throw BookImportException("Archive entry has an unknown size: ${entry.name}")
            val key = BookPaths.collisionKey(checkedPath)
            if (!keys.add(key)) throw BookImportException("Archive contains duplicate or case/NFC-colliding paths.")
            total = Math.addExact(total, entry.size)
            if (total > limits.maximumExtractedBytes) throw BookImportException("Extracted ZIP content exceeds 8 GiB.")
            if (entry.isDirectory) directoryKeys += key else fileKeys += key
        }
        if (fileKeys.any { it in directoryKeys }) {
            throw BookImportException("Archive path is both a file and directory.")
        }
        for (file in fileKeys) {
            val parts = file.split("/")
            for (end in 1 until parts.size) {
                if (parts.take(end).joinToString("/") in fileKeys) {
                    throw BookImportException("Archive file/directory paths collide.")
                }
            }
        }
    }

    private fun checkCapacity(entries: List<ZipArchiveEntry>, root: File) {
        val required = entries.sumOf { it.size }
        if (availableBytes(root) < required + limits.reservedCapacityBytes) {
            throw BookImportException("Not enough free storage for this book plus the 256 MiB safety reserve.")
        }
    }

    private fun extractData(archive: ZipFile, entry: ZipArchiveEntry, maximumBytes: Long): ByteArray {
        if (!entry.isFile || entry.size > maximumBytes) {
            throw BookImportException("Archive entry exceeds its size limit: ${entry.name}")
        }
        val output = java.io.ByteArrayOutputStream()
        val checksum = CRC32()
        archive.getInputStream(
            entry,
        ).use { input -> copyChecked(input, entry, maximumBytes, checksum) { output.write(it, 0, it.size) } }
        if (checksum.value != entry.crc) throw BookImportException("CRC mismatch for ${entry.name}.")
        return output.toByteArray()
    }

    private fun extractFile(archive: ZipFile, entry: ZipArchiveEntry, destination: File, maximumBytes: Long) {
        if (!entry.isFile || entry.size > maximumBytes) {
            throw BookImportException("Archive entry exceeds its size limit: ${entry.name}")
        }
        destination.parentFile?.let(LibraryFileTransactionService::createDirectory)
        if (destination.exists()) throw BookImportException("Refusing to overwrite an extracted file.")
        val checksum = CRC32()
        var count = 0L
        var done = false
        try {
            destination.outputStream().use { output ->
                archive.getInputStream(entry).use { input ->
                    count = copyChecked(input, entry, maximumBytes, checksum) { output.write(it, 0, it.size) }
                }
            }
            if (checksum.value != entry.crc || count != entry.size) {
                throw BookImportException("CRC or decoded size mismatch for ${entry.name}.")
            }
            done = true
        } finally {
            if (!done) destination.delete()
        }
    }

    /** Streams an entry through [sink] in 64 KiB chunks, counting and checksumming; stops past [maximumBytes]. */
    private inline fun copyChecked(
        input: InputStream,
        entry: ZipArchiveEntry,
        maximumBytes: Long,
        checksum: CRC32,
        sink: (ByteArray) -> Unit,
    ): Long {
        val buffer = ByteArray(BUFFER_SIZE)
        var count = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            count += read
            if (count > maximumBytes) throw BookImportException("Decoded entry exceeds its size limit: ${entry.name}")
            checksum.update(buffer, 0, read)
            sink(if (read == buffer.size) buffer else buffer.copyOf(read))
        }
        return count
    }

    private suspend fun probeAudio(file: File): Double {
        val info = probe.probe(file)
        if (!info.hasAudio) throw BookImportException("File has no audio track: ${file.name}")
        return info.duration
    }

    private fun validateSubtitle(file: File, duration: Double) {
        val text = BookManifestValidator.utf8OrNull(file.readBytes()) ?: throw BookImportException("Subtitles must be UTF-8.")
        val document = parser.parse(text, file.extension)
        for (cue in document.segments) {
            val start = cue.start
            val end = cue.end
            if (start == null || end == null || !start.isFinite() || !end.isFinite() ||
                start < 0 || start >= end || end > duration + SUBTITLE_TOLERANCE
            ) {
                throw BookImportException("Subtitle cue exceeds track duration in ${file.name}.")
            }
        }
    }

    private fun writeManifest(manifest: BookManifest, file: File) {
        JournalFiles.writeAtomically(file, BookManifestValidator.encode(manifest).toByteArray())
    }

    private suspend fun copyStreamed(source: ImportSource, destination: File, maximumBytes: Long) {
        destination.parentFile?.let(LibraryFileTransactionService::createDirectory)
        val size = source.size
        if (size != null && size > maximumBytes) throw BookImportException("Selected file exceeds its size limit.")
        var count = 0L
        val buffer = ByteArray(BUFFER_SIZE)
        source.open().use { input ->
            destination.outputStream().use { output ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    count += read
                    if (count > maximumBytes) throw BookImportException("Selected file exceeds its size limit.")
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    private fun openArchive(file: File): ZipFile = try {
        ZipFile.builder().setFile(file).get()
    } catch (error: java.io.IOException) {
        throw BookImportException("The file is not a ZIP archive.", error)
    }

    companion object {
        const val BOOK_DIRECTORY = "book"
        const val CANDIDATES_DIRECTORY = "transcript-candidates"
        const val ARCHIVE_NAME = "source.zip"
        const val ARCHIVE_COVER_NAME = "archive-cover.jpg"
        const val TRANSCRIPT_NAME = "transcript.txt"
        const val DEFAULT_LANGUAGE = "pl"
        private const val SUBTITLE_TOLERANCE = 0.100

        /** A regular file entry: neither a directory nor a symbolic link. */
        private val ZipArchiveEntry.isFile: Boolean get() = !isDirectory && !isUnixSymlink

        /** The transcript candidate file of an archive path: URL-safe base64 of the path plus `.txt`. */
        fun candidateName(path: String): String =
            Base64.getEncoder().encodeToString(path.toByteArray()).replace('/', '_') + ".txt"

        fun isSystemMetadata(path: String): Boolean {
            val parts = path.split("/")
            return parts.contains("__MACOSX") || parts.any { it == ".DS_Store" || it.startsWith(".") }
        }

        /** Finder-like order (`localizedStandardCompare`): case-insensitive with numeric runs compared as numbers. */
        val naturalPathOrder: Comparator<ZipArchiveEntry> = Comparator { left, right ->
            val order = naturalCompare(left.name, right.name)
            if (order != 0) {
                order
            } else {
                left.name.toByteArray().toUByteList().compareTo(right.name.toByteArray().toUByteList())
            }
        }

        private fun ByteArray.toUByteList(): List<UByte> = map { it.toUByte() }

        private fun List<UByte>.compareTo(other: List<UByte>): Int {
            for (index in 0 until minOf(size, other.size)) {
                val order = this[index].compareTo(other[index])
                if (order != 0) return order
            }
            return size.compareTo(other.size)
        }

        private val chunk = Regex("\\d+|\\D+")

        @Suppress("ReturnCount")
        fun naturalCompare(left: String, right: String): Int {
            val lefts = chunk.findAll(left).map { it.value }.toList()
            val rights = chunk.findAll(right).map { it.value }.toList()
            for (index in 0 until minOf(lefts.size, rights.size)) {
                val l = lefts[index]
                val r = rights[index]
                val order = if (l[0].isDigit() && r[0].isDigit()) {
                    l.toBigInteger().compareTo(r.toBigInteger()).takeIf { it != 0 } ?: l.length.compareTo(r.length)
                } else {
                    l.lowercase().compareTo(r.lowercase())
                }
                if (order != 0) return order
            }
            return lefts.size.compareTo(rights.size)
        }
    }
}
