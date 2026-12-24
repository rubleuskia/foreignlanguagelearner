package com.rubleuskia.foreignlanguagelearner.data.backup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupException
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecord
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecords
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportMode
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferDocument
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferService
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPart
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.settings.AppLanguage
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.ReadVocabularyWordEntity
import com.rubleuskia.foreignlanguagelearner.data.db.UserActivityEventEntity
import com.rubleuskia.foreignlanguagelearner.data.db.toRecord
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingKnowledge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.random.Random
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupService as CoreBackup

/** The data-layer half of the backup: records and files in, the `core` document out, and the plan applied to Room. */
@RunWith(RobolectricTestRunner::class)
class LibraryBackupServiceTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val storage by lazy {
        ProfileStorage(
            ProfileStorage.Roots(folder.newFolder("files"), folder.newFolder("caches")),
        )
    }
    private val profiles = mutableListOf<Profile>()

    /** One profile: its database, folders and both preference stores, as the module wires them. */
    private inner class Profile(name: String) {
        val database: ProfileDatabase = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
        val paths = LibraryPaths(storage, name)
        val settings = ProfileSettings(
            PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "$name.preferences_pb") },
        )
        val device = DeviceSettings(
            PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "$name-device.preferences_pb") },
        )
        val explanations = File(folder.root, "$name-${WordExplanationRecords.FILE_NAME}")
        val service = ProfileLibraryBackupService(
            database,
            paths,
            settings,
            device,
            explanations,
            BackupClient("1.2 (34)", "Android 15"),
        )

        suspend fun book(title: String, text: String, lastPosition: Double): LearningItemEntity {
            val id = UUID.randomUUID()
            val directory = paths.bookDirectory(id).apply { mkdirs() }
            File(directory, "audio").mkdirs()
            File(directory, "audio/one.mp3").writeBytes(ByteArray(64) { it.toByte() })
            File(directory, "transcript.txt").writeText(text)
            val item = LearningItemEntity(
                id = id,
                title = title,
                mediaKind = "audio",
                mediaFilename = "",
                transcriptFilename = "transcript.txt",
                duration = 20.0,
                lastPosition = lastPosition,
                tracks = listOf(
                    LearningTrack("one", "One", "audio/one.mp3", duration = 20.0, lastPosition = lastPosition),
                ),
                lastTrackID = "one",
                parts = listOf(
                    LearningPart(start = 0.0, end = 20.0, isCompleted = lastPosition > 0, lastPosition = lastPosition),
                ),
            )
            database.learningItems().upsert(item)
            return item
        }
    }

    private fun profile(name: String): Profile = Profile(name).also { profiles += it }

    @After fun tearDown() {
        profiles.forEach { it.database.close() }
        scope.cancel()
    }

    @Test fun exportRestoresIntoAnotherProfileHoldingTheSameBook() = runBlocking {
        val source = profile("source")
        val book = source.book("Antek", "Kot śpi na macie.", lastPosition = 7.0)
        source.database.dictionaryEntries().upsert(
            listOf(
                DictionaryEntryEntity(
                    id = UUID.randomUUID(),
                    text = "kot",
                    sourceItemID = book.id,
                    sourceTitle = "Antek",
                    segmentIndex = 0,
                ),
            ),
        )
        source.database.readingVocabulary().insertWords(
            listOf(ReadVocabularyWordEntity("pl", "kot", Instant.ofEpochSecond(1_700_000_000))),
        )
        source.settings.store.updateData {
            it.toMutablePreferences().apply { this[stringPreferencesKey(SourceLanguage.ACTIVE_KEY)] = "pl" }
        }
        source.device.setInterfaceLanguage("pl")

        val bytes = source.service.export()

        val target = profile("target")
        val copy = target.book("Antek copy", "Kot śpi na macie.", lastPosition = 0.0)
        val preview = target.service.preview(bytes, DictionaryImportMode.MERGE) as BackupImportPreview.Library
        assertEquals(1, preview.preview.bookCount)
        assertEquals(1, preview.preview.matchedBooks)
        assertEquals(1, preview.preview.dictionaryEntries)
        assertEquals(1, preview.preview.studiedWords)
        assertTrue(preview.preview.issues.joinToString(), preview.preview.canRestore)

        target.service.restore(preview)

        val restored = target.database.learningItems().get(copy.id)!!
        assertEquals("Antek", restored.title)
        assertEquals(7.0, restored.lastPosition, 0.0)
        assertTrue(restored.parts.single().isCompleted)
        val entry = target.database.dictionaryEntries().all().single()
        assertEquals("kot", entry.text)
        assertEquals(copy.id, entry.sourceItemID)
        assertEquals(
            listOf("kot"),
            ReadingKnowledge.words(target.database.readingVocabulary()).map { it.normalizedForm },
        )
        assertEquals("pl", target.device.interfaceLanguage.first())
        assertEquals("pl", target.settings.store.data.first()[stringPreferencesKey(SourceLanguage.ACTIVE_KEY)])
        assertNull(target.settings.store.data.first()[stringPreferencesKey(AppLanguage.KEY)])
    }

    /** R3-PAR-02: the steps of the defect, the audio stays and only the page is turned after the backup. */
    @Test fun restoreReturnsTheTextOfAChapterToItsSavedPlace() = runBlocking {
        val profile = profile("source")
        val book = profile.book("Antek", "Kot śpi na macie.", lastPosition = 7.0)
        suspend fun turnTo(place: Int?) = profile.database.learningItems().get(book.id)!!.let { item ->
            val tracks = item.tracks.map { it.copy(readingCharacterOffset = place) }
            profile.database.learningItems().upsert(item.copy(tracks = tracks))
        }
        for (place in listOf(4, null)) {
            turnTo(place)
            val bytes = profile.service.export()
            turnTo(11)
            profile.restore(bytes)
            val track = profile.database.learningItems().get(book.id)!!.tracks.single()
            assertEquals(place, track.readingCharacterOffset)
            assertEquals(7.0, track.lastPosition, 0.0)
        }
    }

    @Test fun olderDictionaryJsonIsPreviewedAndMergedAsADictionary() = runBlocking {
        val source = profile("source")
        val book = source.book("Antek", "Pies biega.", lastPosition = 1.0)
        source.database.dictionaryEntries().upsert(
            listOf(
                DictionaryEntryEntity(
                    id = UUID.randomUUID(),
                    text = "pies",
                    sourceItemID = book.id,
                    sourceTitle = "Antek",
                    segmentIndex = 0,
                ),
            ),
        )
        val json = DictionaryTransferService.export(
            source.database.dictionaryEntries().all().map { it.toRecord() },
            includeContext = false,
            readingWords = listOf(
                DictionaryTransferDocument.ReadingVocabulary.Word("pl", "pies", Instant.ofEpochSecond(1_700_000_000)),
            ),
        )

        val target = profile("target")
        val preview = target.service.preview(json, DictionaryImportMode.MERGE) as BackupImportPreview.Dictionary
        assertEquals(1, preview.preview.entries)
        assertEquals(1, preview.preview.studiedWords)
        target.service.restore(preview)
        assertEquals("pies", target.database.dictionaryEntries().all().single().text)
        assertEquals(
            listOf("pies"),
            ReadingKnowledge.words(target.database.readingVocabulary()).map { it.normalizedForm },
        )
    }

    @Test fun aChangedLibraryChangesThePreviewOfTheReviewedFile() = runBlocking {
        val profile = profile("source")
        val book = profile.book("Antek", "Pies biega.", lastPosition = 1.0)
        val backup = profile.service.preview(profile.service.export(), DictionaryImportMode.RESTORE)
        assertNull(backup.change(profile.service.refresh(backup)))
        profile.database.learningItems().delete(book)
        val current = profile.service.refresh(backup) as BackupImportPreview.Library
        assertEquals(
            LocalizableMessage("Library changed. Review the updated matches before restoring."),
            backup.change(current),
        )
        assertEquals(0, current.preview.matchedBooks)
        assertEquals(1, current.preview.issues.size)
        val json = DictionaryTransferService.export(
            emptyList(),
            includeContext = false,
            readingWords = listOf(DictionaryTransferDocument.ReadingVocabulary.Word("pl", "pies", Instant.EPOCH)),
        )
        val dictionary = profile.service.preview(json, DictionaryImportMode.MERGE)
        assertNull(dictionary.change(profile.service.refresh(dictionary)))
        profile.service.restore(dictionary)
        val updated = profile.service.refresh(dictionary) as BackupImportPreview.Dictionary
        assertEquals(
            LocalizableMessage("The text or known words changed. Review the completion again."),
            dictionary.change(updated),
        )
        assertEquals(1, updated.plan.vocabularyDuplicates)
    }

    @Test fun garbageIsRejectedBeforeDecoding() = runBlocking {
        val target = profile("target")
        try {
            target.service.preview("nope".toByteArray(), DictionaryImportMode.MERGE)
            fail("expected a backup error")
        } catch (error: LibraryBackupException) {
            assertTrue(error.message, error.message!!.contains("format"))
        }
    }

    /**
     * Room stores dates as epoch milliseconds and the backup as a Double of seconds; the file is read at millisecond
     * precision, which keeps a second restore of the same backup idempotent.
     */
    @Test fun theSameBackupRestoresTwice() = runBlocking {
        val source = profile("source")
        val book = source.book("Antek", "Kot śpi na macie.", lastPosition = 7.0)
        val entry = DictionaryEntryEntity(
            id = UUID.randomUUID(),
            text = "kot",
            sourceItemID = book.id,
            sourceTitle = "Antek",
            segmentIndex = 0,
        )
        source.database.dictionaryEntries().upsert(listOf(entry))
        source.database.userActivityEvents().upsert(
            listOf(
                UserActivityEventEntity(
                    language = "pl",
                    date = Instant.ofEpochMilli(1_700_000_000_123),
                    kind = ActivityRecord.KIND_LEVEL,
                    entryID = entry.id,
                    phrase = "kot",
                    fromLevel = 1,
                    toLevel = 2,
                    origin = "round",
                ),
            ),
        )
        val bytes = source.service.export()

        val target = profile("target")
        target.book("Antek", "Kot śpi na macie.", lastPosition = 0.0)
        val first = target.service.preview(bytes, DictionaryImportMode.RESTORE) as BackupImportPreview.Library
        target.service.restore(first)
        assertEquals(1, target.database.userActivityEvents().all().size)

        val second = target.service.preview(bytes, DictionaryImportMode.RESTORE) as BackupImportPreview.Library
        assertTrue(second.preview.issues.joinToString(), second.preview.canRestore)
        target.service.restore(second)
        val events = target.database.userActivityEvents().all()
        assertEquals(1, events.size)
        assertEquals(Instant.ofEpochMilli(1_700_000_000_123), events.single().date)
    }

    /**
     * Hundreds of dates at every millisecond of the second: the file carries them as a `Double` of seconds since 2001,
     * which is a hair below or above the millisecond. Exporting, restoring on the same device and on a clean one, and
     * exporting again must give the same history, phrases, words and book.
     */
    @Test fun ownBackupRestoresOnTheSameAndOnACleanDeviceWithoutMovingADate() = runBlocking {
        val random = Random(20_261_224)
        fun date(): Instant = Instant.ofEpochMilli(random.nextLong(1_500_000_000_000, 1_900_000_000_000))
        val source = profile("source")
        val book = source.book("Antek", "Kot śpi na macie.", lastPosition = 7.0)
            .copy(createdAt = date(), lastPlayedAt = date())
        source.database.learningItems().upsert(book)
        val entries = List(DATES) { index ->
            DictionaryEntryEntity(
                id = UUID.randomUUID(),
                text = "kot $index",
                sourceItemID = book.id,
                sourceTitle = "Antek",
                segmentIndex = 0,
                createdAt = date(),
                levelChangedAt = date(),
                learningLevel = 2,
                translationText = "кот",
                translationOriginRaw = "manual",
                translationStatusRaw = "ready",
                translationUpdatedAt = date(),
            )
        }
        source.database.dictionaryEntries().upsert(entries)
        source.database.userActivityEvents().upsert(
            entries.map {
                UserActivityEventEntity(
                    language = "pl",
                    date = checkNotNull(it.levelChangedAt),
                    kind = ActivityRecord.KIND_LEVEL,
                    entryID = it.id,
                    phrase = it.text,
                    fromLevel = 1,
                    toLevel = 2,
                    origin = "practice",
                )
            },
        )
        source.database.readingVocabulary().insertWords(
            List(DATES) { ReadVocabularyWordEntity("pl", "słowo" + "a".repeat(it + 1), date()) },
        )

        val exported = source.service.export()
        val history = source.history()
        source.restore(exported)
        assertEquals(history, source.history())

        val clean = profile("clean")
        clean.book("Antek", "Kot śpi na macie.", lastPosition = 0.0)
        repeat(2) {
            clean.restore(exported)
            assertEquals(history, clean.history())
        }
        source.restore(clean.service.export())
        assertEquals(history, source.history())
    }

    private suspend fun Profile.restore(bytes: ByteArray) {
        val preview = service.preview(bytes, DictionaryImportMode.RESTORE) as BackupImportPreview.Library
        assertTrue(preview.preview.issues.joinToString(), preview.preview.canRestore)
        service.restore(preview)
    }

    /** Every stored date of the profile under a name that does not depend on local ids or row order. */
    private suspend fun Profile.history(): Map<String, Instant?> = buildMap {
        for (event in database.userActivityEvents().all()) put("event ${event.id}", event.date)
        for (entry in database.dictionaryEntries().all()) {
            put("created ${entry.id}", entry.createdAt)
            put("level ${entry.id}", entry.levelChangedAt)
            put("translated ${entry.id}", entry.translationUpdatedAt)
        }
        for (word in ReadingKnowledge.words(database.readingVocabulary())) put("word ${word.key}", word.firstLearnedAt)
        for (item in database.learningItems().all()) {
            put("book created", item.createdAt)
            put("book played", item.lastPlayedAt)
        }
    }

    @Test fun aBackupNeverGivesConsentToCloudAnalysis() = runBlocking {
        val source = profile("source")
        source.device.setCloudAnalysisEnabled(true)
        val bytes = source.service.export()

        val target = profile("target")
        assertFalse(target.device.isCloudAnalysisEnabled.first())
        target.service.restore(target.service.preview(bytes, DictionaryImportMode.RESTORE))
        assertFalse(target.device.isCloudAnalysisEnabled.first())
    }

    @Test fun wordExplanationsRoundTripThroughTheCacheFile() = runBlocking {
        val source = profile("source")
        val record = WordExplanationRecord(
            "a".repeat(64),
            WordExplanation(
                "Кот — домашнее животное.",
                "Здесь это кот.",
                listOf(WordExplanation.Example("Kot śpi.", "Кот спит.")),
            ),
        )
        WordExplanationRecords.restoreRecords(listOf(record), source.explanations)
        val bytes = source.service.export()

        val target = profile("target")
        val preview = target.service.preview(bytes, DictionaryImportMode.RESTORE) as BackupImportPreview.Library
        assertEquals(1, preview.preview.wordExplanations)
        target.service.restore(preview)
        assertEquals(listOf(record), WordExplanationRecords.backupRecords(target.explanations))
    }

    @Test fun restoreReturnsTheEntriesStillWaitingForATranslation() = runBlocking {
        val source = profile("source")
        val book = source.book("Antek", "Pies biega.", lastPosition = 1.0)
        val pending = DictionaryEntryEntity(
            id = UUID.randomUUID(),
            text = "pies",
            sourceItemID = book.id,
            sourceTitle = "Antek",
            segmentIndex = 0,
        )
        val translated = pending.copy(
            id = UUID.randomUUID(),
            text = "biega",
            translationText = "бегает",
            translationStatusRaw = "ready",
        )
        source.database.dictionaryEntries().upsert(listOf(pending, translated))
        val bytes = source.service.export()

        val target = profile("target")
        target.book("Antek", "Pies biega.", lastPosition = 0.0)
        val ids = target.service.restore(target.service.preview(bytes, DictionaryImportMode.RESTORE))
        assertEquals(listOf(pending.id), ids)
    }

    @Test fun theDictionaryDocumentRecordsTheExportingBuild() = runBlocking {
        val bytes = profile("source").service.export()
        val dictionary = DictionaryTransferService.decode(CoreBackup.decode(bytes).dictionary)
        assertEquals("1.2 (34)", dictionary.diagnostics?.appVersion)
        assertEquals("Android 15", dictionary.diagnostics?.operatingSystem)
    }

    private companion object {
        const val DATES = 400
    }
}
