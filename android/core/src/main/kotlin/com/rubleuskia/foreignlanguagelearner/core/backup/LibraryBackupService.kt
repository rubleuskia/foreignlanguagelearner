package com.rubleuskia.foreignlanguagelearner.core.backup

import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.core.audio.DecodedDuration
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestValidator
import com.rubleuskia.foreignlanguagelearner.core.book.BookTextNormalization
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecord
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryEntryRecord
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportMode
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportPlan
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferDocument
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferService
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.json.roundedToMilliseconds
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundCheckpoint
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundState
import com.rubleuskia.foreignlanguagelearner.core.library.BookCovers
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPart
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.settings.AppLanguage
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.PreferenceStore
import com.rubleuskia.foreignlanguagelearner.core.util.Sha256
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

class LibraryBackupException(override val text: LocalizableMessage, cause: Throwable? = null) :
    Exception(text.toString(), cause),
    LocalizableFailure {
    constructor(key: String, cause: Throwable? = null) : this(LocalizableMessage(key), cause)
}

/** What identifies a book across reimports: its text form and the ordered audio layout, never its title or id. */
data class BookIdentity(
    val title: String,
    val hasText: Boolean,
    val mediaFilename: String,
    val segmentTexts: List<String>,
    val tracks: List<LearningTrack>,
)

/** The files of one book the fingerprint may need; the data layer resolves paths and reads them. */
interface BookFiles {
    fun audioHash(filename: String): String

    /** The size of an audio file in bytes; a missing file is an [java.io.IOException]. */
    fun audioBytes(filename: String): Long

    fun transcriptText(): String
}

/** A book of the local library as the preview matches it. */
data class LocalBook(
    val id: UUID,
    val fingerprint: String?,
    val sourceLanguage: String,
    val duration: Double,
    val tracks: List<LearningTrack>,
)

/** The progress fields of a book that a restore overwrites. */
data class BookProgress(
    val title: String,
    val createdAt: Instant,
    val sourceLanguageCode: String,
    val lastPosition: Double,
    val lastTrackID: String?,
    val isBookCompleted: Boolean,
    val readingVocabularyMigrationVersion: Int,
    val parts: List<LearningPart>,
    val tracks: List<LearningTrack>,
    val readingCharacterOffset: Int,
    val sourceLanguageLockedByHistory: Boolean,
    val lastPlayedAt: Instant?,
    val bundledCoverName: String?,
    val builtinLibraryID: String?,
)

data class LibraryBackupPreview(
    val document: LibraryBackupDocument,
    val dictionary: DictionaryTransferDocument,
    val matches: Map<UUID, UUID>,
    val issues: List<LocalizableMessage>,
) {
    val canRestore: Boolean get() = issues.isEmpty()
}

data class LibraryExport(
    val books: List<LibraryBackupDocument.Book>,
    val entries: List<DictionaryEntryRecord>,
    val readingWords: List<DictionaryTransferDocument.ReadingVocabulary.Word>,
    val activity: List<ActivityRecord>,
    val wordExplanations: List<WordExplanationRecord>,
    val preferences: PreferenceStore,
    /** `DictionaryTransferDocument.diagnostics`: which build wrote the backup ("1.2 (34)", "Android 15"). */
    val appVersion: String = "unknown",
    val operatingSystem: String = "unknown",
    val now: Instant = Instant.now(),
)

/** The local state a restore reads: every book, entry, reading word, activity row and checkpoint. */
data class LibraryState(
    val books: List<LocalBook>,
    val entries: List<DictionaryEntryRecord>,
    val localWords: Map<String, Instant> = emptyMap(),
    val persistedWordKeys: Set<String> = emptySet(),
    val activity: List<ActivityRecord> = emptyList(),
    val rounds: Map<String, LearningRoundState> = emptyMap(),
)

/**
 * Everything a restore writes, computed before any write: the data layer applies it in one
 * transaction (books, dictionary, words, activity, explanation cache) and then `applyPreferences`.
 */
data class LibraryRestorePlan(
    val dictionary: DictionaryImportPlan,
    /** Local book id to the saved progress to apply with [LibraryBackupService.applied]. */
    val books: Map<UUID, LibraryBackupDocument.Book>,
    val activityUpdates: List<ActivityRecord>,
    val activityInsertions: List<ActivityRecord>,
    val rounds: Map<String, LearningRoundState>,
    val discardedCheckpoint: Boolean,
    val settings: LibraryBackupDocument.Settings,
    val wordExplanations: List<WordExplanationRecord>,
) {
    val pendingIDs: List<UUID> get() = dictionary.pendingIDs

    fun applyPreferences(preferences: PreferenceStore) {
        settings.apply(preferences)
        LearningRoundCheckpoint.replace(rounds, preferences)
        if (discardedCheckpoint) {
            preferences.set(
                LearningRoundCheckpoint.RECOVERY_KEY,
                LibraryBackupService.MESSAGE_DISCARDED_CHECKPOINT,
            )
        }
    }
}

object LibraryBackupService {
    const val MAXIMUM_BYTES = 128 * 1_024 * 1_024
    const val MAXIMUM_BOOKS = 10_000
    const val MAXIMUM_ACTIVITY = 500_000
    const val MAXIMUM_EXPLANATIONS = 200
    const val MAXIMUM_ROUNDS = 256
    const val MESSAGE_DISCARDED_CHECKPOINT = "An imported unfinished round could not be resumed because its phrases are missing " +
        "or use different source languages. Restored learning levels are preserved."
    private const val HASH_LENGTH = 64
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val backupFormat = SwiftJson.Format(prettyPrinted = true, sortedKeys = true)

    @Serializable
    private data class Identity(val text: String, val audioBytes: List<Long>, val trackIDs: List<String>)

    /**
     * `sha256hex` of the sorted-keys JSON of the normalised text, the byte size of each audio file and the track ids.
     * Decoded durations take no part: `MediaMetadataRetriever` estimates an MP3 without a Xing header from its bitrate
     * and AVFoundation counts its frames, so the same file has different durations on the two platforms.
     */
    fun fingerprint(text: String, audioBytes: List<Long>, trackIDs: List<String>): String {
        val identity = Identity(BookTextNormalization.normalize(text), audioBytes, trackIDs)
        return Sha256.hex(SwiftJson.encode(Identity.serializer(), identity, SwiftJson.Format(sortedKeys = true)))
    }

    fun fingerprint(book: BookIdentity, files: BookFiles): String {
        val text = when {
            !book.hasText -> {
                val names = if (book.tracks.isEmpty()) {
                    listOf(
                        book.mediaFilename,
                    )
                } else {
                    book.tracks.map { it.mediaFilename }
                }
                "audio-only:" + names.joinToString(":") { name ->
                    BookManifestValidator.validatePath(name)
                    files.audioHash(name)
                }
            }
            book.tracks.isEmpty() -> book.segmentTexts.joinToString(" ")
            else -> files.transcriptText()
        }
        val audioFiles = when {
            book.tracks.isNotEmpty() -> book.tracks.map { it.mediaFilename }
            book.mediaFilename.isNotEmpty() -> listOf(book.mediaFilename)
            else -> emptyList()
        }
        val audioBytes = audioFiles.map { name ->
            BookManifestValidator.validatePath(name)
            files.audioBytes(name)
        }
        return fingerprint(text, audioBytes, book.tracks.map { it.id })
    }

    fun export(input: LibraryExport): ByteArray {
        val dictionary = DictionaryTransferService.export(
            input.entries,
            includeContext = true,
            readingWords = input.readingWords,
            appVersion = input.appVersion,
            operatingSystem = input.operatingSystem,
            now = input.now,
        )
        val languages = input.entries.associate { it.id to it.sourceLanguageCode }

        // Without its deleted phrases a round may have no answers left, and such a round is not saved anywhere.
        fun resumable(round: LearningRoundState): LearningRoundState? =
            LearningRoundCheckpoint.validated(round, languages)?.takeIf { it.canResume }
        val legacy = LearningRoundCheckpoint.load(input.preferences)?.let(::resumable)
        val rounds = LinkedHashMap<String, LearningRoundState>()
        for ((code, round) in LearningRoundCheckpoint.all(input.preferences)) {
            resumable(round)?.let { rounds[code] = it }
        }
        legacy?.sourceLanguage?.let { rounds[it] = legacy }
        val document = LibraryBackupDocument(
            format = LibraryBackupDocument.FORMAT,
            schemaVersion = LibraryBackupDocument.SCHEMA_VERSION,
            exportedAt = input.now,
            dictionary = dictionary,
            books = input.books,
            settings = LibraryBackupDocument.Settings.from(input.preferences),
            round = legacy,
            rounds = rounds,
            activity = input.activity,
            wordExplanations = input.wordExplanations,
        )
        val data = SwiftJson.encodeToBytes(LibraryBackupDocument.serializer(), document, backupFormat)
        decode(data)
        return data
    }

    fun encode(document: LibraryBackupDocument): ByteArray = SwiftJson.encodeToBytes(
        LibraryBackupDocument.serializer(),
        document,
        backupFormat,
    )

    fun decode(data: ByteArray): LibraryBackupDocument {
        if (data.size > MAXIMUM_BYTES) throw LibraryBackupException("Library backup exceeds 128 MiB.")
        val document = try {
            SwiftJson.decode(LibraryBackupDocument.serializer(), data)
        } catch (error: SerializationException) {
            throw LibraryBackupException("Unreadable library backup.", error)
        } catch (error: IllegalArgumentException) {
            throw LibraryBackupException("Unreadable library backup.", error)
        }
        if (document.format != LibraryBackupDocument.FORMAT || document.schemaVersion != LibraryBackupDocument.SCHEMA_VERSION) {
            throw LibraryBackupException("Unsupported library backup format or version.")
        }
        DictionaryTransferService.decode(document.dictionary)
        val settings = document.settings
        val identities = document.books.size <= MAXIMUM_BOOKS && document.books.map {
            it.id
        }.toSet().size == document.books.size &&
            settings.cooldowns.size == LibraryBackupDocument.Settings.COOLDOWN_LEVELS &&
            settings.cooldowns.all { it.isFinite() && it >= 0 } &&
            document.wordExplanations.size <= MAXIMUM_EXPLANATIONS &&
            document.wordExplanations.map { it.key }.toSet().size == document.wordExplanations.size
        if (!identities) throw LibraryBackupException("Invalid library backup settings or identities.")
        settings.activeSourceLanguage?.let {
            if (runCatching {
                    VocabularyTokenizer.language(it)
                }.isFailure
            ) {
                throw LibraryBackupException("Invalid active source language preference.")
            }
        }
        settings.interfaceLanguage?.let {
            if (it !in AppLanguage.supported) throw LibraryBackupException("Invalid interface language preference.")
        }
        settings.newBookSourceLanguage?.let {
            if (!SourceLanguage.isSupported(
                    it,
                )
            ) {
                throw LibraryBackupException("Invalid new-book source language preference.")
            }
        }
        document.activity?.let { activity ->
            val valid = activity.size <= MAXIMUM_ACTIVITY && activity.map { it.id }.toSet().size == activity.size &&
                activity.all { it.isValid && SourceLanguage.canonical(it.language) == it.language }
            if (!valid) throw LibraryBackupException("Invalid activity history.")
        }
        for (record in document.wordExplanations) {
            if (!validHash(record.key)) throw LibraryBackupException("Invalid word explanation in the backup.")
            try {
                record.value.validated()
            } catch (error: ContextAnalysisException) {
                throw LibraryBackupException("Invalid word explanation in the backup.", error)
            }
        }
        // Checkpoints are disposable; invalid or mixed-language legacy rounds are dropped on restore.
        if ((document.rounds?.size ?: 0) > MAXIMUM_ROUNDS) {
            throw LibraryBackupException(
                "Too many language training checkpoints.",
            )
        }
        for (book in document.books) {
            if (!validBook(book)) {
                throw LibraryBackupException(LocalizableMessage("Invalid book progress: %@", book.title))
            }
        }
        return document
    }

    private fun validBook(book: LibraryBackupDocument.Book): Boolean =
        validHash(book.fingerprint) && book.title.isNotEmpty() && book.sourceLanguage.isNotEmpty() &&
            book.lastPosition.isFinite() && book.lastPosition >= 0 &&
            (book.readingCharacterOffset ?: 0) >= 0 &&
            (book.bundledCoverName?.let { it in BookCovers.bundled } ?: true) &&
            book.migrationVersion in 0..1 &&
            book.tracks.map { it.id }.toSet().size == book.tracks.size &&
            (book.lastTrackID == null || book.tracks.any { it.id == book.lastTrackID }) &&
            book.tracks.all {
                it.id.isNotEmpty() && it.lastPosition.isFinite() && it.lastPosition >= 0 &&
                    (it.readingCharacterOffset ?: 0) >= 0
            } &&
            book.parts.map { it.id }.toSet().size == book.parts.size &&
            book.parts.all {
                it.start.isFinite() && it.end.isFinite() && it.start >= 0 && it.end > it.start &&
                    it.lastPosition.isFinite() && it.lastPosition >= it.start && it.lastPosition <= it.end
            }

    private fun validHash(value: String): Boolean = value.length == HASH_LENGTH && hashPattern.matches(value)

    fun preview(document: LibraryBackupDocument, books: List<LocalBook>, entries: List<DictionaryEntryRecord>): LibraryBackupPreview {
        val indexed = books.filter { it.fingerprint != null }.groupBy { it.fingerprint!! }
        val matches = LinkedHashMap<UUID, UUID>()
        val issues = ArrayList<LocalizableMessage>()
        val used = HashSet<UUID>()
        for (book in document.books) {
            val candidates = (indexed[book.fingerprint] ?: emptyList()).filter {
                SourceLanguage.canonical(it.sourceLanguage) == SourceLanguage.canonical(book.sourceLanguage)
            }
            val match = candidates.firstOrNull { it.id == book.id } ?: candidates.singleOrNull()
            if (match == null || !used.add(match.id)) {
                val key = if (candidates.isEmpty()) {
                    "%@: import this book first"
                } else {
                    "%@: multiple copies; keep one matching copy"
                }
                issues.add(LocalizableMessage(key, book.title))
                continue
            }
            if (aligned(book, match) == null) {
                issues.add(LocalizableMessage("%@: saved positions do not match this edition", book.title))
                continue
            }
            matches[book.id] = match.id
        }
        val dictionary = DictionaryTransferService.decode(document.dictionary)
        val local = entries.groupBy { it.id }
        for (entry in dictionary.entries) {
            val candidates = local[entry.id] ?: continue
            val conflict = candidates.size != 1 || candidates.any {
                it.text != entry.text || it.sourceLanguageCode != entry.sourceLanguage || it.targetLanguageCode != entry.targetLanguage
            }
            if (conflict) issues.add(LocalizableMessage("Conflicting dictionary identity: %@", entry.text))
        }
        return LibraryBackupPreview(document, dictionary, matches, issues)
    }

    /**
     * The saved positions in terms of the durations this device decoded ([DecodedDuration]), or null when they belong
     * to other audio. A position past the end becomes the end, and a finished chapter stays finished: its position is
     * the end of the file here, whichever platform measured the longer file.
     */
    fun aligned(book: LibraryBackupDocument.Book, local: LocalBook): LibraryBackupDocument.Book? {
        if (book.tracks.map { it.id } != local.tracks.map { it.id }) return null
        val tracks = book.tracks.zip(local.tracks) { saved, track ->
            saved.copy(lastPosition = alignedPosition(saved, track.duration) ?: return null)
        }
        return book.copy(
            lastPosition = alignedPosition(book, tracks, local) ?: return null,
            tracks = tracks,
            parts = book.parts.mapIndexed { index, part ->
                aligned(part, isLast = index == book.parts.lastIndex, duration = local.duration) ?: return null
            },
        )
    }

    private fun alignedPosition(saved: LibraryBackupDocument.Track, duration: Double): Double? {
        val finished = saved.isCompleted && saved.lastPosition >= duration - DecodedDuration.TOLERANCE_SECONDS
        val position = DecodedDuration.clamped(saved.lastPosition, duration)
        return if (finished && position != null) duration else position
    }

    /**
     * The position on the timeline of the whole book: the position in the last track after the tracks before it. Both
     * the sum and its error grow with every track, so it is added up again from the durations here; a position that is
     * not such a sum is kept.
     */
    private fun alignedPosition(
        book: LibraryBackupDocument.Book,
        tracks: List<LibraryBackupDocument.Track>,
        local: LocalBook,
    ): Double? {
        val tolerance = DecodedDuration.TOLERANCE_SECONDS * maxOf(1, tracks.size)
        val position = DecodedDuration.clamped(book.lastPosition, local.duration, tolerance) ?: return null
        val index = tracks.indexOfFirst { it.id == book.lastTrackID }
        if (index < 0) return position
        val sum = local.tracks.take(index).fold(0.0) { offset, track -> offset + track.duration } + tracks[index].lastPosition
        return if (abs(sum - book.lastPosition) <= tolerance) minOf(sum, local.duration) else position
    }

    /** The last part ends where the file ends; the boundaries between parts are cue times and stay. */
    private fun aligned(part: LearningPart, isLast: Boolean, duration: Double): LearningPart? {
        val clamped = DecodedDuration.clamped(part.end, duration) ?: return null
        val end = if (isLast && part.end >= duration - DecodedDuration.TOLERANCE_SECONDS) duration else clamped
        if (end <= part.start) return part
        val position = if (part.lastPosition == part.end) end else minOf(part.lastPosition, end)
        return part.copy(end = end, lastPosition = position)
    }

    /**
     * What makes an activity event the same event: everything but `reverted` and, for time events, the seconds.
     * The date counts at the precision of the file and of the Room column.
     */
    private fun activityIdentity(record: ActivityRecord): ActivityRecord = record.copy(
        reverted = false,
        date = record.date.roundedToMilliseconds(),
        seconds = if (record.kind == ActivityRecord.KIND_TIME) 0.0 else record.seconds,
    )

    /**
     * Revalidates the portable data against the current library, then plans every write. Activity records with the
     * same id must describe the same event ([activityIdentity]).
     */
    fun restore(preview: LibraryBackupPreview, state: LibraryState, now: Instant = Instant.now()): LibraryRestorePlan {
        val document = decode(encode(preview.document))
        val fresh = preview(document, state.books, state.entries)
        if (!fresh.canRestore || fresh.matches != preview.matches) {
            throw LibraryBackupException("Library changed. Import the matching books and review the backup again.")
        }
        val existingActivity = state.activity.associateBy { it.id }
        for (incoming in document.activity ?: emptyList()) {
            val existing = existingActivity[incoming.id] ?: continue
            if (activityIdentity(existing) != activityIdentity(incoming)) {
                throw LibraryBackupException("Conflicting activity identity.")
            }
        }
        val dictionaryPreview = DictionaryTransferService.preview(
            fresh.dictionary,
            DictionaryImportMode.RESTORE,
            state.entries,
            existingVocabulary = state.localWords,
        )
        val dictionaryPlan = DictionaryTransferService.plan(
            dictionaryPreview,
            state.entries,
            state.localWords,
            state.persistedWordKeys,
            now,
        )
        val relinked = dictionaryPlan.copy(
            updated = dictionaryPlan.updated.map { relinked(it, fresh.matches) },
            inserted = dictionaryPlan.inserted.map { relinked(it, fresh.matches) },
        )
        val incomingLanguages = fresh.dictionary.entries.associate { it.id to it.sourceLanguage }
        val rounds = LinkedHashMap(state.rounds)
        var discarded = false
        val incomingRounds = (document.rounds?.values?.toList() ?: emptyList()) + listOfNotNull(document.round)
        for (incoming in incomingRounds) {
            val valid = LearningRoundCheckpoint.validated(incoming, incomingLanguages)
            val code = valid?.sourceLanguage
            if (valid != null && code != null) rounds[code] = valid else discarded = true
        }
        val updates = ArrayList<ActivityRecord>()
        val insertions = ArrayList<ActivityRecord>()
        for (record in document.activity ?: emptyList()) {
            val local = existingActivity[record.id]
            if (local == null) {
                insertions.add(record)
                continue
            }
            var merged = local.copy(reverted = local.reverted || record.reverted)
            if (record.kind == ActivityRecord.KIND_TIME) merged = merged.copy(seconds = maxOf(local.seconds, record.seconds))
            if (merged != local) updates.add(merged)
        }
        val books = LinkedHashMap<UUID, LibraryBackupDocument.Book>()
        val localBooks = state.books.associateBy { it.id }
        for (book in document.books) {
            val local = localBooks[fresh.matches[book.id]] ?: continue
            books[local.id] = aligned(book, local) ?: continue
        }
        return LibraryRestorePlan(
            dictionary = relinked,
            books = books,
            activityUpdates = updates,
            activityInsertions = insertions,
            rounds = rounds,
            discardedCheckpoint = discarded,
            settings = document.settings,
            wordExplanations = document.wordExplanations,
        )
    }

    private fun relinked(entry: DictionaryEntryRecord, matches: Map<UUID, UUID>): DictionaryEntryRecord = entry.copy(
        sourceItemID = matches[entry.sourceItemID] ?: entry.sourceItemID,
        localSourceItemID = entry.localSourceItemID?.let { matches[it] ?: it },
    )

    /** The saved progress written over a matched book: optional fields of the book only when the backup carries them. */
    fun applied(book: LibraryBackupDocument.Book, current: BookProgress): BookProgress = BookProgress(
        title = book.title,
        createdAt = book.createdAt,
        sourceLanguageCode = book.sourceLanguage,
        lastPosition = book.lastPosition,
        lastTrackID = book.lastTrackID,
        isBookCompleted = book.isCompleted,
        readingVocabularyMigrationVersion = book.migrationVersion,
        parts = book.parts,
        tracks = current.tracks.map { track ->
            val saved = book.tracks.firstOrNull { it.id == track.id } ?: return@map track
            track.copy(
                lastPosition = saved.lastPosition,
                isCompleted = saved.isCompleted,
                // Together with the audio, also when the file has no place: the text followed the audio then.
                readingCharacterOffset = saved.readingCharacterOffset,
            )
        },
        readingCharacterOffset = book.readingCharacterOffset ?: current.readingCharacterOffset,
        sourceLanguageLockedByHistory = book.sourceLanguageLockedByHistory ?: current.sourceLanguageLockedByHistory,
        lastPlayedAt = book.lastPlayedAt ?: current.lastPlayedAt,
        bundledCoverName = book.bundledCoverName ?: current.bundledCoverName,
        // The book on the device keeps the catalog book it is: a backup that names another one would move a book that
        // is closed since Premium ended (`CatalogBookAccess`) onto a catalog book that is free.
        builtinLibraryID = current.builtinLibraryID ?: book.builtinLibraryID,
    )
}
