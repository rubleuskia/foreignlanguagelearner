package com.rubleuskia.foreignlanguagelearner.fixtures

import android.content.Intent
import androidx.datastore.preferences.core.edit
import com.rubleuskia.foreignlanguagelearner.BuildConfig
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationOrigin
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.premium.PremiumSnapshot
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileEntryPoint
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.UUID

/**
 * Repeatable data for Compose UI tests, the counterpart of the iOS launch arguments (`--uitesting`,
 * `--progressive-books-fixture`, …). Debug builds only: the launching intent carries
 * [EXTRA_UI_TESTING] and the fixture names in [EXTRA_FIXTURES]. The guest profile is wiped first.
 */
object UiTestFixtures {
    const val EXTRA_UI_TESTING = "com.rubleuskia.foreignlanguagelearner.uitesting"
    const val EXTRA_FIXTURES = "com.rubleuskia.foreignlanguagelearner.fixtures"
    const val PROGRESSIVE_BOOKS = "progressive-books"
    const val TUTORIAL_BOOK = "tutorial-book"
    const val BUILTIN_LIBRARY = "builtin-library"
    const val LEARNING_UX = "learning-ux"

    /** `--book-limit-fixture`: every free own book is used and Premium is not on sale (Debug source set). */
    const val BOOK_LIMIT = "book-limit"

    /** `--premium-fixture`: the same account with a stand-in Google Play that sells Premium. */
    const val PREMIUM = "premium"

    /**
     * `--premium-ended-fixture`: with [BOOK_LIMIT] or [PREMIUM] and [PROGRESSIVE_BOOKS], Premium has ended and a book
     * of the library is the catalog book [PREMIUM_ENDED_BOOK] that came with it: it holds no free place, so it stays
     * closed until Premium is bought or the book takes a free place.
     */
    const val PREMIUM_ENDED = "premium-ended"
    const val PREMIUM_ENDED_BOOK = "lalka"

    /** `--onboarding-fixture`: tips and the tour are allowed and start afresh. Without it UI tests see no tips. */
    const val ONBOARDING = "onboarding"

    /** `--test-russian-ui`: the interface starts in Russian instead of the English the other UI tests run in. */
    const val RUSSIAN_UI = "russian-ui"

    /**
     * `--cover-import-fixture`: the book wizard opens on a prepared example text and checks it at once, so a test
     * starts on the review step without the system file picker. A text replacement opens on the same example.
     */
    const val COVER_IMPORT = "cover-import"
    const val COVER_IMPORT_FILE = "cover-import-example.txt"
    const val TUTORIAL_BOOK_ID = "carroll-alicja-w-krainie-czarow"

    /** The built-in library fixture: three catalog entries, none of them downloadable. */
    data class FixtureBook(val id: String, val title: String, val bytes: Long)

    val builtinBooks = listOf(
        FixtureBook("lalka", "Lalka", 600_000_000),
        FixtureBook("robinson-crusoe", "Robinson Crusoe", 60_000_000),
        FixtureBook(TUTORIAL_BOOK_ID, "Alicja w Krainie Czarów", 70_000_000),
    )

    @Volatile
    var active: Set<String> = emptySet()
        private set

    val isUiTesting: Boolean get() = BuildConfig.DEBUG && uiTesting

    @Volatile
    private var uiTesting = false

    fun requested(intent: Intent?): Boolean = BuildConfig.DEBUG && intent?.getBooleanExtra(EXTRA_UI_TESTING, false) == true

    /** Tips and the tour show in a UI test only with the [ONBOARDING] fixture, as `--onboarding-fixture` on iOS. */
    val allowsOnboarding: Boolean get() = !isUiTesting || ONBOARDING in active

    /** The example text of the [COVER_IMPORT] fixture, written to the cache when the fixture is active. */
    fun coverImportExample(): ImportSource? {
        if (!isUiTesting || COVER_IMPORT !in active) return null
        val file = File(System.getProperty("java.io.tmpdir"), COVER_IMPORT_FILE)
        file.writeText("A small story about reading books.")
        return ImportSource.of(file)
    }

    /** The interface language a UI-test launch starts in. */
    fun interfaceLanguage(intent: Intent?): String =
        if (intent?.getStringArrayExtra(EXTRA_FIXTURES)?.contains(RUSSIAN_UI) == true) "ru" else "en"

    /** Wipes the profile and seeds the requested fixtures; returns false when the intent asks for nothing. */
    suspend fun apply(intent: Intent?, entry: ProfileEntryPoint): Boolean {
        if (!requested(intent)) return false
        uiTesting = true
        active = intent?.getStringArrayExtra(EXTRA_FIXTURES)?.toSet().orEmpty()
        val database = entry.database()
        val paths = entry.libraryPaths()
        wipe(entry)
        if (PROGRESSIVE_BOOKS in active) seedProgressiveBooks(database, paths, TUTORIAL_BOOK in active)
        if (LEARNING_UX in active) seedLearningUx(database)
        if (ONBOARDING in active) {
            entry.settings().resetOnboarding()
            entry.settings().setOnboardingEnabled(true)
        }
        if (PREMIUM_ENDED in active) seedEndedPremium(entry)
        if (BUILTIN_LIBRARY in active) {
            database.learningItems().all().firstOrNull()?.let {
                database.learningItems().setBuiltinLibraryID(
                    it.id,
                    "lalka",
                )
            }
        }
        return true
    }

    /** Everything goes, not only what the books lead to: a phrase may have no local book. */
    internal suspend fun wipe(entry: ProfileEntryPoint) {
        val paths = entry.libraryPaths()
        withContext(Dispatchers.IO) { entry.database().clearAllTables() }
        entry.settings().store.edit { it.clear() }
        paths.library.deleteRecursively()
        paths.importStaging.deleteRecursively()
        paths.vocabularyIndex.deleteRecursively()
    }

    private suspend fun seedProgressiveBooks(database: ProfileDatabase, paths: LibraryPaths, tutorial: Boolean) {
        val seconds = SILENCE_SECONDS.toDouble()
        for (kind in listOf("Text", "Audio", "Combined")) {
            val id = UUID.randomUUID()
            val directory = paths.bookDirectory(id)
            directory.mkdirs()
            val text = "A new day begins. " + "Anna reads a short story and saves a new word.\n\n".repeat(STORY_REPEATS)
            if (kind != "Audio") File(directory, "text.txt").writeText(text)
            var tracks = emptyList<LearningTrack>()
            if (kind != "Text") {
                File(directory, "audio.wav").writeBytes(silentWav())
                tracks = listOf(LearningTrack(id = "fixture", title = "Chapter", mediaFilename = "audio.wav", duration = seconds))
            }
            val item = LearningItemEntity(
                id = id,
                title = "$kind example",
                mediaKind = if (kind == "Text") "text" else "audio",
                mediaFilename = "",
                transcriptFilename = if (kind == "Audio") "" else "text.txt",
                duration = if (kind == "Text") 0.0 else seconds,
                segments = if (kind == "Text") listOf(TranscriptSegment(text = text)) else emptyList(),
                sourceLanguageCode = "en",
                tracks = tracks,
                readingVocabularyMigrationVersion = 1,
                // Stands in for the downloaded Alicja w Krainie Czarów, so the first-run tour runs on it.
                builtinLibraryID = if (kind == "Combined" && tutorial) TUTORIAL_BOOK_ID else null,
            )
            database.learningItems().upsert(item)
        }
    }

    /**
     * A book with text, the last by its title ("Text example" of [PROGRESSIVE_BOOKS]), becomes the catalog book that
     * came with Premium, as `PremiumUIFixture.seed` does on iOS. The learner was reading it, so "Continue reading"
     * offers it. The backend last said that the account has no Premium.
     */
    private suspend fun seedEndedPremium(entry: ProfileEntryPoint) {
        val items = entry.database().learningItems()
        val book = items.all().filter { it.hasText }.maxByOrNull { it.title } ?: return
        items.upsert(book.copy(builtinLibraryID = PREMIUM_ENDED_BOOK, lastPlayedAt = Instant.now()))
        val now = Instant.now().epochSecond
        val free = builtinBooks.map { it.id } - PREMIUM_ENDED_BOOK
        entry.settings().setPremiumSnapshot(
            PremiumSnapshot(premium = false, freeCatalogBooks = free, checkedAt = now, clock = now),
        )
    }

    /** Ends a UI-test launch: for the JVM tests of the fixtures, which share their process with other tests. */
    internal fun end() {
        uiTesting = false
        active = emptySet()
    }

    /** Two phrases of one book: "dzień dobry" on study, "do widzenia" learnt (`seedLearningUXFixtureIfNeeded`). */
    private suspend fun seedLearningUx(database: ProfileDatabase) {
        val item = LearningItemEntity(
            id = UUID.randomUUID(),
            title = "UI test story",
            mediaKind = "audio",
            mediaFilename = "missing.m4a",
            transcriptFilename = "story.srt",
            duration = 10.0,
            readingVocabularyMigrationVersion = 1,
        )
        database.learningItems().upsert(item)
        val practice = DictionaryEntryEntity(
            text = "dzień dobry",
            sourceItemID = item.id,
            sourceTitle = item.title,
            localSourceItemID = item.id,
            segmentIndex = 0,
            contextText = "Powiedział dzień dobry.",
            contextSelectionLocation = CONTEXT_LOCATION,
            contextSelectionLength = CONTEXT_LENGTH,
            audioStart = 1.0,
            audioEnd = 2.0,
            translationText = "добрый день",
            translationOriginRaw = TranslationOrigin.MANUAL.rawValue,
            translationStatusRaw = TranslationStatus.READY.rawValue,
        )
        val learnt = DictionaryEntryEntity(
            text = "do widzenia",
            sourceItemID = item.id,
            sourceTitle = item.title,
            localSourceItemID = item.id,
            translationText = "до свидания",
            translationOriginRaw = TranslationOrigin.MANUAL.rawValue,
            translationStatusRaw = TranslationStatus.READY.rawValue,
            learningLevel = LEARNT_LEVEL,
            levelChangedAt = Instant.now(),
            createdAt = Instant.ofEpochSecond(1),
        )
        database.dictionaryEntries().upsert(listOf(practice, learnt))
    }

    /**
     * 8 kHz mono 16-bit silence, so the media probe reports a duration. It outlasts any pause of a test on a loaded
     * machine: a recording of two seconds was over before the test looked whether it played.
     */
    private fun silentWav(): ByteArray {
        val samples = SAMPLE_RATE * SILENCE_SECONDS
        val dataBytes = samples * 2
        val output = ByteArrayOutputStream(WAV_HEADER + dataBytes)
        val header = ByteBuffer.allocate(WAV_HEADER).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(WAV_RIFF_EXTRA + dataBytes).put("WAVE".toByteArray())
        header.put("fmt ".toByteArray()).putInt(PCM_CHUNK_SIZE).putShort(1).putShort(1)
        header.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(BITS_PER_SAMPLE)
        header.put("data".toByteArray()).putInt(dataBytes)
        output.write(header.array())
        output.write(ByteArray(dataBytes))
        return output.toByteArray()
    }

    private const val STORY_REPEATS = 80
    private const val CONTEXT_LOCATION = 11
    private const val CONTEXT_LENGTH = 11
    private const val LEARNT_LEVEL = 4
    private const val SAMPLE_RATE = 8_000
    private const val SILENCE_SECONDS = 60
    private const val WAV_HEADER = 44
    private const val WAV_RIFF_EXTRA = 36
    private const val PCM_CHUNK_SIZE = 16
    private const val BITS_PER_SAMPLE: Short = 16
}
