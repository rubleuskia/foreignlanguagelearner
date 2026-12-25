package com.rubleuskia.foreignlanguagelearner.core.backup

import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecord
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecords
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryEntryRecord
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferDocument
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferService
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation.obj
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation.with
import com.rubleuskia.foreignlanguagelearner.core.dictionary.ReadingVocabularyKey
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftDate
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningCooldown
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundCheckpoint
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundSelection
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundState
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPart
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.ReadingProgress
import com.rubleuskia.foreignlanguagelearner.core.settings.AppLanguage
import com.rubleuskia.foreignlanguagelearner.core.settings.ContextAnalysisSettings
import com.rubleuskia.foreignlanguagelearner.core.util.InMemoryPreferenceStore
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Instant
import java.util.UUID

/** The decoded duration of every test book, and the bytes of the audio files the test books are said to have. */
private const val DURATION = 100.0
private val AUDIO_BYTES = mapOf("one.m4a" to 40L, "two.m4a" to 60L, "media.m4a" to 100L)

/** The portable half of the iOS `LibraryBackupTests`; the SwiftData transaction, rollback and background export live in the data layer. */
class LibraryBackupTests {
    /** A `LearningItem` as the tests need it: identity, files and progress, with an in-memory transcript. */
    private class TestBook(
        val title: String,
        val text: String,
        tracks: List<LearningTrack>,
        legacy: Boolean = false,
        segments: List<String> = emptyList(),
    ) {
        val id: UUID = UUID.randomUUID()
        var identity = BookIdentity(
            title = title,
            hasText = true,
            mediaFilename = if (legacy) "media.m4a" else "",
            segmentTexts = segments,
            tracks = tracks,
        )
        var progress = BookProgress(
            title = title,
            createdAt = Instant.EPOCH,
            sourceLanguageCode = "pl",
            lastPosition = 0.0,
            lastTrackID = null,
            isBookCompleted = false,
            readingVocabularyMigrationVersion = 0,
            parts = emptyList(),
            tracks = tracks,
            readingCharacterOffset = 0,
            sourceLanguageLockedByHistory = false,
            lastPlayedAt = null,
            bundledCoverName = null,
            builtinLibraryID = null,
        )
        var files: BookFiles = object : BookFiles {
            override fun audioHash(filename: String): String = error("no audio")
            override fun audioBytes(filename: String): Long = AUDIO_BYTES.getValue(filename)
            override fun transcriptText(): String = text
        }

        fun fingerprint(): String = LibraryBackupService.fingerprint(identity, files)

        fun local(): LocalBook = LocalBook(
            id,
            runCatching {
                fingerprint()
            }.getOrNull(),
            progress.sourceLanguageCode,
            DURATION,
            progress.tracks,
        )

        fun exported(): LibraryBackupDocument.Book = LibraryBackupDocument.Book(
            id = id,
            fingerprint = fingerprint(),
            title = progress.title,
            createdAt = progress.createdAt,
            sourceLanguage = progress.sourceLanguageCode,
            lastPosition = progress.lastPosition,
            lastTrackID = progress.lastTrackID,
            isCompleted = progress.isBookCompleted,
            migrationVersion = progress.readingVocabularyMigrationVersion,
            parts = progress.parts,
            tracks = progress.tracks.map {
                LibraryBackupDocument.Track(it.id, it.lastPosition, it.isCompleted, it.readingCharacterOffset)
            },
            readingCharacterOffset = progress.readingCharacterOffset,
            sourceLanguageLockedByHistory = progress.sourceLanguageLockedByHistory,
            lastPlayedAt = progress.lastPlayedAt,
            bundledCoverName = progress.bundledCoverName,
            builtinLibraryID = progress.builtinLibraryID,
        )
    }

    private fun book(title: String = "Original title", text: String = "To jest tekst książki."): TestBook = TestBook(
        title,
        text,
        listOf(
            LearningTrack(
                id = "one",
                title = "One",
                mediaFilename = "one.m4a",
                subtitleFilename = "one.srt",
                wordTimingsFilename = "one.words.json",
                duration = 40.0,
            ),
            LearningTrack(
                id = "two",
                title = "Two",
                mediaFilename = "two.m4a",
                subtitleFilename = "two.srt",
                duration = 60.0,
            ),
        ),
    )

    private fun entry(item: TestBook, text: String = "zamek"): DictionaryEntryRecord = DictionaryEntryRecord.new(
        text = text,
        sourceItemID = item.id,
        sourceTitle = item.title,
        sourceLanguageCode = item.progress.sourceLanguageCode,
        segmentIndex = 0,
        contextText = "Stary $text stoi na wzgórzu.",
        contextSelectionLocation = 6,
        contextSelectionLength = text.length,
        audioStart = 2.0,
        audioEnd = 4.0,
        sourceTrackID = "two",
    ).copy(
        translationText = "замок",
        translationStatus = TranslationStatus.READY,
        learningLevel = 3,
        levelChangedAt = Instant.ofEpochSecond(1234),
        userNote = "Personal note",
        selectedSenseText = "крепость",
        contextTranslationText = "zamek — zamek — замок",
        contextSelectedTranslationText = "старый замок",
        manualAudioStart = 1.5,
        manualAudioEnd = 4.5,
        phraseAudioStart = 1.0,
        phraseAudioEnd = 8.0,
    )

    private fun export(
        books: List<TestBook> = emptyList(),
        entries: List<DictionaryEntryRecord> = emptyList(),
        words: List<DictionaryTransferDocument.ReadingVocabulary.Word> = emptyList(),
        preferences: InMemoryPreferenceStore = InMemoryPreferenceStore(),
        explanations: List<WordExplanationRecord> = emptyList(),
    ): ByteArray = LibraryBackupService.export(
        LibraryExport(books.map { it.exported() }, entries, words, emptyList(), explanations, preferences),
    )

    private fun word(form: String, date: Instant = Instant.now()) = DictionaryTransferDocument.ReadingVocabulary.Word(
        "pl",
        form,
        date,
    )

    private val explanation = WordExplanation(
        definition = "Определение.",
        meaningInContext = "Здесь это крепость.",
        examples = listOf(
            WordExplanation.Example(
                "Nowy zamek przyciąga wielu turystów każdego lata.",
                "Новый замок привлекает много туристов каждое лето.",
            ),
        ),
    )

    /** A backup is a file the learner can edit: it names the catalog book of an unmarked book, and of no other. */
    @Test
    fun aBackupDoesNotMoveABookToAnotherCatalogBook() {
        val local = book()
        val saved = local.exported().copy(builtinLibraryID = "free-for-everyone")
        assertEquals("free-for-everyone", LibraryBackupService.applied(saved, local.progress).builtinLibraryID)
        val added = local.progress.copy(builtinLibraryID = "lalka")
        assertEquals("lalka", LibraryBackupService.applied(saved, added).builtinLibraryID)
        assertEquals("lalka", LibraryBackupService.applied(saved.copy(builtinLibraryID = null), added).builtinLibraryID)
    }

    @Test
    fun testNewPhoneRoundTripPersistsProgressSettingsKnowledgeAndRelinksPhraseAudio() {
        val sourcePreferences = InMemoryPreferenceStore()
        val targetPreferences = InMemoryPreferenceStore()
        val original = book(text = "Private source text never embedded in backup.")
        val replacement = book("Different title", text = "Private source text never embedded in backup.")
        original.progress = original.progress.copy(
            createdAt = Instant.ofEpochSecond(100),
            bundledCoverName = "cover-ornate",
            builtinLibraryID = "lalka",
            isBookCompleted = true,
            readingVocabularyMigrationVersion = 1,
            lastTrackID = "two",
            lastPosition = 52.0,
            lastPlayedAt = Instant.ofEpochSecond(1234),
            tracks = listOf(
                original.progress.tracks[0].copy(isCompleted = true, lastPosition = 40.0),
                original.progress.tracks[1].copy(lastPosition = 12.0),
            ),
        )
        val first = entry(original)
        val second = entry(original, "dom")
        ContextAnalysisSettings.setCloudAnalysisEnabled(true, sourcePreferences)
        sourcePreferences.set(AppLanguage.KEY, "en")
        targetPreferences.set(AppLanguage.KEY, "ru")
        sourcePreferences.set("learning.cooldown.level.1", 12.5)
        val started = LearningRoundState.start(
            LearningRoundSelection.FIVE,
            listOf(first.id, second.id),
            sourceLanguage = "pl",
        )
        val round = checkNotNull(started.recordAnswer(first.id, started.currentPresentationID, right = false))
        LearningRoundCheckpoint.save(round, preferences = sourcePreferences)
        val record = WordExplanationRecord("a".repeat(64), explanation)
        val data = export(
            books = listOf(original),
            entries = listOf(first, second),
            words = listOf(word("zamek", SwiftDate.DISTANT_PAST), word("dom")),
            preferences = sourcePreferences,
            explanations = listOf(record),
        )
        assertFalse(data.toString(Charsets.UTF_8).contains("Private source text"))
        val document = LibraryBackupService.decode(data)
        assertEquals(1, document.books.size)
        assertEquals(original.fingerprint(), document.books.first().fingerprint)
        assertEquals(explanation, document.wordExplanations.first().value)

        val unrelated = entry(replacement, "inne")
        val preview = LibraryBackupService.preview(document, listOf(replacement.local()), listOf(unrelated))
        assertTrue(preview.canRestore, preview.issues.toString())
        assertEquals(replacement.id, preview.matches[original.id])
        var state = LibraryState(listOf(replacement.local()), listOf(unrelated))
        val plan = LibraryBackupService.restore(preview, state)

        val restoredBook = LibraryBackupService.applied(checkNotNull(plan.books[replacement.id]), replacement.progress)
        assertEquals(original.title, restoredBook.title)
        assertEquals(original.progress.createdAt, restoredBook.createdAt)
        assertTrue(restoredBook.isBookCompleted)
        assertEquals(1, restoredBook.readingVocabularyMigrationVersion)
        assertEquals(52.0, restoredBook.lastPosition)
        assertEquals("two", restoredBook.lastTrackID)
        assertEquals(original.progress.lastPlayedAt, restoredBook.lastPlayedAt)
        assertEquals("cover-ornate", restoredBook.bundledCoverName)
        assertEquals("lalka", restoredBook.builtinLibraryID)
        assertTrue(restoredBook.tracks[0].isCompleted)
        assertEquals(12.0, restoredBook.tracks[1].lastPosition)
        assertEquals("one.words.json", restoredBook.tracks[0].wordTimingsFilename)

        assertTrue(plan.dictionary.updated.isEmpty())
        assertEquals(2, plan.dictionary.inserted.size)
        val restoredEntry = plan.dictionary.inserted.single { it.id == first.id }
        assertEquals(replacement.id, restoredEntry.localSourceItemID)
        assertEquals(replacement.id, restoredEntry.sourceItemID)
        assertEquals("two", restoredEntry.sourceTrackID)
        assertEquals(1.5, restoredEntry.manualAudioStart)
        assertEquals(8.0, restoredEntry.phraseAudioEnd)
        assertEquals(3, restoredEntry.learningLevel)
        assertEquals(first.levelChangedAt, restoredEntry.levelChangedAt)
        assertEquals(first.userNote, restoredEntry.userNote)
        assertEquals(first.contextTranslationText, restoredEntry.contextTranslationText)
        assertEquals(setOf("zamek", "dom"), plan.dictionary.wordAdditions.values.flatten().toSet())
        assertEquals(round, plan.rounds["pl"])
        assertEquals(document.wordExplanations, plan.wordExplanations)

        plan.applyPreferences(targetPreferences)
        assertEquals(round, LearningRoundCheckpoint.load(targetPreferences))
        // Consent does not travel in a backup.
        assertFalse(ContextAnalysisSettings.isCloudAnalysisEnabled(targetPreferences))
        assertEquals("en", targetPreferences.string(AppLanguage.KEY))
        assertEquals(12.5, LearningCooldown.hours(1, targetPreferences))

        // Repeat import must remain idempotent with old source UUIDs in the portable file.
        val words = plan.dictionary.wordAdditions.flatMap { (group, forms) ->
            forms.map {
                ReadingVocabularyKey.of(group.language, it) to group.date
            }
        }.toMap()
        state = state.copy(entries = state.entries + plan.dictionary.inserted, localWords = words, rounds = plan.rounds)
        val again = LibraryBackupService.restore(
            LibraryBackupService.preview(document, state.books, state.entries),
            state,
        )
        assertTrue(again.dictionary.inserted.isEmpty())
        assertEquals(2, again.dictionary.updated.size)
        assertTrue(again.dictionary.wordAdditions.isEmpty())
        assertEquals(3, (state.entries + again.dictionary.inserted).size)
    }

    @Test
    fun testMissingDifferentEditionAndAmbiguousBooksBlockRestore() {
        val original = book()
        val wrongEdition = book(text = "Different text with same title.")
        val copy1 = book()
        val copy2 = book()
        val document = LibraryBackupService.decode(export(books = listOf(original)))
        assertFalse(LibraryBackupService.preview(document, emptyList(), emptyList()).canRestore)
        assertFalse(LibraryBackupService.preview(document, listOf(wrongEdition.local()), emptyList()).canRestore)
        val ambiguous = LibraryBackupService.preview(
            document,
            listOf(wrongEdition.local(), copy1.local(), copy2.local()),
            emptyList(),
        )
        assertFalse(ambiguous.canRestore)
        assertThrows(LibraryBackupException::class.java) {
            LibraryBackupService.restore(
                ambiguous,
                LibraryState(listOf(wrongEdition.local(), copy1.local(), copy2.local()), emptyList()),
            )
        }
        val preview = LibraryBackupService.preview(document, listOf(wrongEdition.local(), copy1.local()), emptyList())
        assertTrue(preview.canRestore)
        // A changed transcript between preview and Apply must not receive the saved progress.
        val changed = book(text = "Changed again").local().copy(id = copy1.id)
        assertThrows(LibraryBackupException::class.java) {
            LibraryBackupService.restore(preview, LibraryState(listOf(wrongEdition.local(), changed), emptyList()))
        }
        LibraryBackupService.restore(preview, LibraryState(listOf(wrongEdition.local(), copy1.local()), emptyList()))
    }

    @Test
    fun testLegacyPartsAndEmptyLibraryRoundTrip() {
        val parts = listOf(
            LearningPart(start = 0.0, end = 50.0, isCompleted = true, lastPosition = 50.0),
            LearningPart(start = 50.0, end = 100.0, lastPosition = 75.0),
        )
        val original = TestBook("Legacy", text = "", tracks = emptyList(), legacy = true, segments = listOf("Tekst"))
        original.progress = original.progress.copy(parts = parts, lastPosition = 75.0)
        val replacement =
            TestBook("Renamed", text = "", tracks = emptyList(), legacy = true, segments = listOf("Tekst"))
        val document = LibraryBackupService.decode(export(books = listOf(original)))
        val preview = LibraryBackupService.preview(document, listOf(replacement.local()), emptyList())
        assertTrue(preview.canRestore, preview.issues.toString())
        val plan = LibraryBackupService.restore(preview, LibraryState(listOf(replacement.local()), emptyList()))
        val restored = LibraryBackupService.applied(checkNotNull(plan.books[replacement.id]), replacement.progress)
        assertEquals(parts, restored.parts)
        assertEquals(0.5, ReadingProgress.of(restored.isBookCompleted, restored.tracks, restored.parts))
        val empty = LibraryBackupService.decode(export())
        assertTrue(empty.books.isEmpty())
        assertTrue(LibraryBackupService.preview(empty, emptyList(), emptyList()).canRestore)
    }

    @Test
    fun testMalformedBackupsFailValidationBeforeMutation() {
        val data = export(books = listOf(book()))
        val root = JsonMutation.parse(data)
        assertThrows(LibraryBackupException::class.java) {
            LibraryBackupService.decode(JsonMutation.bytes(root.with("schemaVersion", JsonPrimitive(999))))
        }
        var settings = root.obj("settings").with("cooldowns", JsonArray(listOf(-1, 2, 3).map(::JsonPrimitive)))
        assertThrows(LibraryBackupException::class.java) {
            LibraryBackupService.decode(JsonMutation.bytes(root.with("settings", settings)))
        }
        settings = settings
            .with("cooldowns", JsonArray(listOf(1, 2, 3).map(::JsonPrimitive)))
            .with("interfaceLanguage", JsonPrimitive("de"))
        assertThrows(LibraryBackupException::class.java) {
            LibraryBackupService.decode(JsonMutation.bytes(root.with("settings", settings)))
        }
        settings = settings.with("interfaceLanguage", null)
        LibraryBackupService.decode(JsonMutation.bytes(root.with("settings", settings)))
    }

    @Test
    fun testOlderBackupWithModelAndPromptSettingsStillDecodes() {
        val root = JsonMutation.parse(export())
        val settings = root.obj("settings")
        assertTrue(
            settings.keys.intersect(setOf("model", "reasoningEffort", "translationPrompt", "wordPrompt")).isEmpty(),
        )
        val older = settings
            .with("model", JsonPrimitive("gpt-5-mini"))
            .with("reasoningEffort", JsonPrimitive("minimal"))
            .with("translationPrompt", JsonPrimitive("Old prompt"))
            .with("wordPrompt", JsonPrimitive("Old word prompt"))
            .with("cloudEnabled", JsonPrimitive(true))
        val document = LibraryBackupService.decode(JsonMutation.bytes(root.with("settings", older)))
        assertEquals(3, document.settings.cooldowns.size)
    }

    @Test
    fun testRunningCacheActorSeesImportedExplanations(@TempDir directory: File) {
        val file = File(directory, WordExplanationRecords.FILE_NAME)
        val key = "b".repeat(64)
        assertNull(WordExplanationRecords.backupRecords(file).firstOrNull { it.key == key })
        val value = WordExplanation("Meaning", "Here", listOf(WordExplanation.Example("Sentence", "Перевод")))
        WordExplanationRecords.restoreRecords(listOf(WordExplanationRecord(key, value)), file)
        assertEquals(value, WordExplanationRecords.backupRecords(file).first { it.key == key }.value)
    }

    /** R3-PAR-02: the text of a chapter stands where it stood in the backup, like its audio. */
    @Test
    fun testRestoreReturnsEveryChapterToItsSavedPlace() {
        val item = book()
        val (first, second) = item.progress.tracks
        item.progress = item.progress.copy(
            tracks = listOf(first.copy(readingCharacterOffset = 120), second.copy(lastPosition = 12.0)),
        )
        val data = export(books = listOf(item))
        val tracks = JsonMutation.parse(
            data,
        ).getValue("books").jsonArray.single().jsonObject.getValue("tracks").jsonArray
        assertEquals(JsonPrimitive(120), tracks[0].jsonObject["readingCharacterOffset"])
        assertFalse("readingCharacterOffset" in tracks[1].jsonObject, "The text followed the audio, so there is no key")
        val saved = LibraryBackupService.decode(data).books.single()

        fun restored(progress: BookProgress) = LibraryBackupService.applied(saved, progress).tracks
        assertEquals(
            item.progress.tracks,
            restored(item.progress),
            "Nothing changed since the backup, so nothing is lost",
        )
        // The person leafs through both chapters without playing; a chapter the file does not know keeps its place.
        val added = second.copy(id = "three", lastPosition = 3.0, readingCharacterOffset = 50)
        val leafed = item.progress.tracks.zip(
            listOf(700, 900),
        ) { track, place -> track.copy(readingCharacterOffset = place) }
        val result = restored(item.progress.copy(tracks = leafed + added))
        assertEquals(listOf(120, null, 50), result.map { it.readingCharacterOffset })
        assertEquals(listOf(0.0, 12.0, 3.0), result.map { it.lastPosition })
    }

    @Test
    fun testANegativePlaceInAChapterMakesTheBackupInvalid() {
        val item = book()
        val (first, second) = item.progress.tracks
        fun saved(place: Int) = item.also {
            it.progress = it.progress.copy(tracks = listOf(first.copy(readingCharacterOffset = place), second))
        }
        export(books = listOf(saved(0)))
        assertThrows(LibraryBackupException::class.java) { export(books = listOf(saved(-1))) }
    }

    /** The book as `JSONEncoder` of the iOS app writes it: sorted keys, whole numbers without a fraction. */
    @Test
    fun testAChaptersPlaceIsReadFromAnIosBackup() {
        val item = book()
        val written = """
            {
              "bundledCoverName" : "cover-yellow",
              "createdAt" : 819764645.154754,
              "fingerprint" : "${item.fingerprint()}",
              "id" : "DED2D76F-30EF-47B3-932D-33FFEEAD9F97",
              "isCompleted" : false,
              "lastPlayedAt" : 819802859.734833,
              "lastPosition" : 52,
              "lastTrackID" : "two",
              "migrationVersion" : 1,
              "parts" : [

              ],
              "readingCharacterOffset" : 0,
              "sourceLanguage" : "pl",
              "sourceLanguageLockedByHistory" : false,
              "title" : "Mały Książę",
              "tracks" : [
                {
                  "id" : "one",
                  "isCompleted" : true,
                  "lastPosition" : 0,
                  "readingCharacterOffset" : 120
                },
                {
                  "id" : "two",
                  "isCompleted" : false,
                  "lastPosition" : 12.029282952109021
                }
              ]
            }
        """
        val file = JsonMutation.parse(export()).with("books", JsonArray(listOf(Json.parseToJsonElement(written))))
        val document = LibraryBackupService.decode(JsonMutation.bytes(file))
        assertEquals(1, document.schemaVersion)
        val current = item.progress.copy(tracks = item.progress.tracks.map { it.copy(readingCharacterOffset = 700) })
        val tracks = LibraryBackupService.applied(document.books.single(), current).tracks
        assertEquals(listOf(120, null), tracks.map { it.readingCharacterOffset })
        assertEquals(listOf(0.0, 12.029282952109021), tracks.map { it.lastPosition })
        assertEquals(listOf(true, false), tracks.map { it.isCompleted })
    }

    /** R3-AND2-05: a round whose only answered phrase was deleted goes on here, but there is nothing in it to carry. */
    @Test
    fun testARoundLeftWithoutAnswersIsNotExported() {
        val item = book()
        val entries = listOf("raz", "dwa", "trzy").map { entry(item, it) }
        val preferences = InMemoryPreferenceStore()
        val started = LearningRoundState.start(
            LearningRoundSelection.FIVE,
            entries.map { it.id },
            sourceLanguage = "pl",
        )
        val round = checkNotNull(started.recordAnswer(entries[0].id, started.currentPresentationID, right = true))
        LearningRoundCheckpoint.save(round, preferences = preferences)

        fun rounds(kept: List<DictionaryEntryRecord>) =
            LibraryBackupService.decode(export(listOf(item), kept, preferences = preferences)).rounds.orEmpty()
        assertEquals(
            listOf(entries[0].id, entries[2].id),
            rounds(listOf(entries[0], entries[2])).getValue("pl").selectedIDs,
        )
        assertTrue(rounds(entries.drop(1)).isEmpty())
    }

    @Test
    fun testMultilingualOrphanEntriesCheckpointsAndPreferencesRoundTripTogether() {
        val sourcePreferences = InMemoryPreferenceStore()
        val targetPreferences = InMemoryPreferenceStore()
        val deleted = UUID.randomUUID()
        val expected = HashMap<String, LearningRoundState>()
        val entries = ArrayList<DictionaryEntryRecord>()
        for (language in listOf("en-US", "pl")) {
            val entry = DictionaryEntryRecord.new("same", deleted, "Deleted source", language)
                .copy(translationText = "перевод", translationStatus = TranslationStatus.READY)
            entries.add(entry)
            val code = SourceLanguage.canonical(language)
            val started = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(entry.id), sourceLanguage = code)
            val round = checkNotNull(started.recordAnswer(entry.id, started.currentPresentationID, right = false))
            expected[code] = round
            LearningRoundCheckpoint.save(round, preferences = sourcePreferences)
        }
        sourcePreferences.set(SourceLanguage.ACTIVE_KEY, "en")
        sourcePreferences.set(SourceLanguage.IMPORT_KEY, "it")
        val document = LibraryBackupService.decode(export(entries = entries, preferences = sourcePreferences))
        assertEquals(2, document.rounds?.size)
        val preview = LibraryBackupService.preview(document, emptyList(), emptyList())
        assertTrue(preview.canRestore)
        val plan = LibraryBackupService.restore(preview, LibraryState(emptyList(), emptyList()))
        assertEquals(setOf("en-US", "pl"), plan.dictionary.inserted.map { it.sourceLanguageCode }.toSet())
        plan.applyPreferences(targetPreferences)
        for (code in listOf("en", "pl")) {
            assertEquals(expected[code], LearningRoundCheckpoint.all(targetPreferences)[code])
        }
        assertFalse(plan.discardedCheckpoint)
        assertEquals("en", targetPreferences.string(SourceLanguage.ACTIVE_KEY))
        assertEquals("it", targetPreferences.string(SourceLanguage.IMPORT_KEY))
    }

    @Test
    fun testFingerprintIgnoresTitlesIdsAndDurationsButNotTextOrAudioLayout() {
        val base = LibraryBackupService.fingerprint("Tekst  książki", listOf(40L, 60L), listOf("one", "two"))
        assertEquals(base, LibraryBackupService.fingerprint("Tekst książki", listOf(40L, 60L), listOf("one", "two")))
        assertTrue(
            base != LibraryBackupService.fingerprint("Tekst książki", listOf(41L, 60L), listOf("one", "two")),
        )
        assertTrue(
            base != LibraryBackupService.fingerprint("Tekst książki", listOf(40L, 60L), listOf("one", "three")),
        )
        assertTrue(base != LibraryBackupService.fingerprint("Inny tekst", listOf(40L, 60L), listOf("one", "two")))
        assertTrue(Regex("[0-9a-f]{64}").matches(base))
        val item = book()
        assertEquals(item.fingerprint(), item.exported().fingerprint)
        // The duration a decoder reports differs between platforms for the same file; only the bytes count.
        val slower = book().also { slow ->
            slow.identity = slow.identity.copy(tracks = slow.identity.tracks.map { it.copy(duration = it.duration + 0.026) })
        }
        assertEquals(item.fingerprint(), slower.fingerprint())
        val legacy = TestBook("Legacy", text = "", tracks = emptyList(), legacy = true, segments = listOf("A", "B"))
        assertEquals(LibraryBackupService.fingerprint("A B", listOf(100L), emptyList()), legacy.fingerprint())
        val audioOnly = book().also {
            it.files = object : BookFiles {
                override fun audioHash(filename: String): String = filename.hashCode().toString()
                override fun audioBytes(filename: String): Long = AUDIO_BYTES.getValue(filename)
                override fun transcriptText(): String = error("unused")
            }
        }
        val audioIdentity = audioOnly.identity.copy(hasText = false)
        val expected = LibraryBackupService.fingerprint(
            "audio-only:" + "one.m4a".hashCode() + ":" + "two.m4a".hashCode(),
            listOf(40L, 60L),
            listOf("one", "two"),
        )
        assertEquals(expected, LibraryBackupService.fingerprint(audioIdentity, audioOnly.files))
    }

    @Test
    fun testBackupRejectsCorruptBooksActivityAndExplanations() {
        val item = book()
        val base = LibraryBackupService.decode(export(books = listOf(item)))
        val book = base.books.first()
        val bad = listOf(
            base.copy(books = listOf(book.copy(fingerprint = "xyz"))),
            base.copy(books = listOf(book.copy(title = ""))),
            base.copy(books = listOf(book.copy(lastTrackID = "missing"))),
            base.copy(books = listOf(book.copy(bundledCoverName = "cover-unknown"))),
            base.copy(books = listOf(book.copy(migrationVersion = 2))),
            base.copy(books = listOf(book.copy(tracks = book.tracks + book.tracks))),
            base.copy(books = listOf(book, book)),
            base.copy(wordExplanations = listOf(WordExplanationRecord("short", explanation))),
            base.copy(
                wordExplanations = listOf(
                    WordExplanationRecord("c".repeat(64), explanation.copy(examples = emptyList())),
                ),
            ),
            base.copy(settings = base.settings.copy(activeSourceLanguage = "not a language")),
            base.copy(settings = base.settings.copy(newBookSourceLanguage = "xx")),
            base.copy(format = "other"),
        )
        for ((index, document) in bad.withIndex()) {
            assertThrows(LibraryBackupException::class.java, {
                LibraryBackupService.decode(LibraryBackupService.encode(document))
            }, "case $index")
        }
        assertThrows(LibraryBackupException::class.java) {
            LibraryBackupService.decode(ByteArray(LibraryBackupService.MAXIMUM_BYTES + 1))
        }
        assertEquals(base, LibraryBackupService.decode(LibraryBackupService.encode(base)))
        val dictionary = DictionaryTransferService.decode(base.dictionary)
        assertEquals(3, dictionary.schemaVersion)
    }

    /** The file and Room keep whole milliseconds; the event the backup came from must still count as the same event. */
    @Test
    fun activityIdentityIsComparedAtMillisecondPrecision() {
        val item = book()
        val saved = entry(item)
        val level = ActivityRecord(
            language = "pl",
            date = Instant.ofEpochSecond(1_700_000_000, 123_567_890),
            kind = ActivityRecord.KIND_LEVEL,
            entryID = saved.id,
            phrase = saved.text,
            translation = "замок",
            fromLevel = 1,
            toLevel = 2,
            origin = "round",
        )
        val data = LibraryBackupService.export(
            LibraryExport(
                listOf(item.exported()),
                listOf(saved),
                emptyList(),
                listOf(level),
                emptyList(),
                InMemoryPreferenceStore(),
            ),
        )
        val document = LibraryBackupService.decode(data)
        val preview = LibraryBackupService.preview(document, listOf(item.local()), emptyList())
        val first = LibraryBackupService.restore(preview, LibraryState(listOf(item.local()), emptyList()))
        assertEquals(listOf(level.id), first.activityInsertions.map { it.id })

        val stored = first.activityInsertions
        assertEquals(listOf(Instant.ofEpochSecond(1_700_000_000, 124_000_000)), stored.map { it.date })
        val source = LibraryBackupService.restore(
            preview,
            LibraryState(listOf(item.local()), first.dictionary.inserted, activity = listOf(level)),
        )
        assertTrue(source.activityInsertions.isEmpty())
        val second = LibraryBackupService.restore(
            preview,
            LibraryState(listOf(item.local()), first.dictionary.inserted, activity = stored),
        )
        assertTrue(second.activityInsertions.isEmpty())
        assertTrue(second.activityUpdates.isEmpty())

        val changed = stored.map { it.copy(toLevel = 3) }
        assertThrows(LibraryBackupException::class.java) {
            LibraryBackupService.restore(
                preview,
                LibraryState(listOf(item.local()), first.dictionary.inserted, activity = changed),
            )
        }
    }

    private fun finished(durations: List<Double>): TestBook = book().also { item ->
        val tracks = item.progress.tracks.zip(durations) { track, duration ->
            track.copy(duration = duration, lastPosition = duration, isCompleted = true)
        }
        item.progress = item.progress.copy(
            tracks = tracks,
            isBookCompleted = true,
            lastTrackID = "two",
            lastPosition = durations.sum(),
        )
    }

    private fun LibraryBackupDocument.Book.on(local: LocalBook) =
        checkNotNull(LibraryBackupService.aligned(this, local))

    /** AVFoundation measures some files longer and `MediaMetadataRetriever` others; the chapter is finished on both. */
    @Test
    fun finishedChaptersStayFinishedWhereTheFileMeasuresShorterOrLonger() {
        val here = book().local()
        for (longer in listOf(0.000_49, -0.000_49, 0.072, -0.072)) {
            val saved = finished(listOf(40.0 + longer, 60.0 + longer))
            val document = LibraryBackupService.decode(export(books = listOf(saved)))
            val preview = LibraryBackupService.preview(document, listOf(here), emptyList())
            assertTrue(preview.canRestore, "$longer: ${preview.issues}")
            val restored = LibraryBackupService.restore(preview, LibraryState(listOf(here), emptyList()))
                .books.getValue(here.id)
            assertEquals(listOf(40.0, 60.0), restored.tracks.map { it.lastPosition }, "$longer")
            assertEquals(100.0, restored.lastPosition, "$longer")
            assertTrue(restored.isCompleted && restored.tracks.all { it.isCompleted })
            // Back on the phone it came from, the positions are the ones that were exported.
            val there = here.copy(
                duration = 100.0 + 2 * longer,
                tracks = here.tracks.map { it.copy(duration = it.duration + longer) },
            )
            assertEquals(document.books.single(), restored.on(there), "$longer")
        }
    }

    @Test
    fun unfinishedPositionsAreKeptAndForeignPositionsAreRejected() {
        val here = book().local()
        val item = book()
        item.progress = item.progress.copy(
            tracks = listOf(
                item.progress.tracks[0].copy(lastPosition = 39.95),
                item.progress.tracks[1].copy(lastPosition = 12.0, isCompleted = true),
            ),
            lastTrackID = "two",
            lastPosition = 52.0,
        )
        val saved = item.exported()
        assertEquals(saved, saved.on(here))
        val past = saved.tracks[0].copy(lastPosition = 40.000_4)
        assertEquals(40.0, saved.copy(tracks = listOf(past, saved.tracks[1])).on(here).tracks[0].lastPosition)
        val foreign = listOf(
            saved.copy(tracks = listOf(saved.tracks[0].copy(lastPosition = 41.0), saved.tracks[1])),
            saved.copy(lastPosition = 101.0),
            saved.copy(tracks = saved.tracks.reversed()),
            saved.copy(parts = listOf(LearningPart(start = 0.0, end = 100.2))),
        )
        for ((index, book) in foreign.withIndex()) assertNull(LibraryBackupService.aligned(book, here), "case $index")
        val document = LibraryBackupService.decode(export(books = listOf(item)))
        val preview = LibraryBackupService.preview(document.copy(books = foreign.take(1)), listOf(here), emptyList())
        assertEquals(
            listOf(LocalizableMessage("%@: saved positions do not match this edition", item.title)),
            preview.issues,
        )
    }

    @Test
    fun theLastPartOfABookWithoutTracksEndsWhereTheFileEndsHere() {
        val here = TestBook("Legacy", text = "", tracks = emptyList(), legacy = true, segments = listOf("Tekst"))
        here.progress = here.progress.copy(lastPosition = 100.000_4, isBookCompleted = true)
        val first = LearningPart(start = 0.0, end = 50.0, isCompleted = true, lastPosition = 50.0)
        val last = LearningPart(start = 50.0, end = 100.000_4, isCompleted = true, lastPosition = 100.000_4)
        val restored = here.exported().copy(parts = listOf(first, last)).on(here.local())
        assertEquals(listOf(first, last.copy(end = 100.0, lastPosition = 100.0)), restored.parts)
        assertEquals(100.0, restored.lastPosition)
    }
}
