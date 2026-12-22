package com.rubleuskia.foreignlanguagelearner.data.backup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupException
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportMode
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferDocument
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferService
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPart
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.settings.AppLanguage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.ReadVocabularyWordEntity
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
        val service = ProfileLibraryBackupService(database, paths, settings, device)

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

    @Test fun garbageIsRejectedBeforeDecoding() = runBlocking {
        val target = profile("target")
        try {
            target.service.preview("nope".toByteArray(), DictionaryImportMode.MERGE)
            fail("expected a backup error")
        } catch (error: LibraryBackupException) {
            assertTrue(error.message, error.message!!.contains("format"))
        }
    }
}
