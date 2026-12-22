package com.rubleuskia.foreignlanguagelearner.data.db

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPart
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Instant
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class ProfileDatabaseTest {
    @get:Rule val folder = TemporaryFolder()
    private val databases = mutableListOf<ProfileDatabase>()

    private fun open(file: File): ProfileDatabase =
        ProfileDatabase.open(ApplicationProvider.getApplicationContext(), file).also { databases += it }

    @After fun close() = databases.forEach { it.close() }

    @Test fun legacyAndBookValuesPersistAcrossReopen() = runTest {
        val file = File(folder.newFolder(), "default.db")
        val legacyID = UUID.randomUUID()
        val bookID = UUID.randomUUID()
        val dictionaryID = UUID.randomUUID()
        open(file).apply {
            learningItems().upsert(
                LearningItemEntity(
                    id = legacyID, title = "Legacy", mediaKind = "video", mediaFilename = "media.mp4", transcriptFilename = "text.srt",
                    duration = 100.0, lastPosition = 42.0, segments = listOf(TranscriptSegment(2.0, 3.0, "old")),
                    parts = listOf(LearningPart(start = 0.0, end = 100.0, isCompleted = true, lastPosition = 42.0)),
                ),
            )
            learningItems().upsert(
                LearningItemEntity(
                    id = bookID,
                    title = "Book",
                    mediaKind = "audio",
                    mediaFilename = "",
                    transcriptFilename = "transcript.txt",
                    duration = 20.0,
                    tracks = listOf(LearningTrack("one", "One", "audio/one.mp3", duration = 20.0, lastPosition = 7.0)),
                    lastTrackID = "one",
                ),
            )
            dictionaryEntries().upsert(
                listOf(
                    DictionaryEntryEntity(
                        id = dictionaryID,
                        text = "old",
                        sourceItemID = legacyID,
                        sourceTitle = "Legacy",
                        localSourceItemID = legacyID,
                    ),
                ),
            )
            close()
        }
        val reopened = open(file)
        val items = reopened.learningItems().observeAll().first()
        assertEquals(setOf(legacyID, bookID), items.mapTo(HashSet()) { it.id })
        val legacy = items.first { it.id == legacyID }
        assertEquals("video", legacy.mediaKind)
        assertEquals(42.0, legacy.parts.first().lastPosition, 0.0)
        assertTrue(legacy.tracks.isEmpty())
        assertEquals("pl", legacy.sourceLanguageCode)
        assertEquals("cover-books", legacy.bundledCoverName)
        assertEquals(0, legacy.readingVocabularyMigrationVersion)
        val book = items.first { it.id == bookID }
        assertEquals(7.0, book.tracks.first().lastPosition, 0.0)
        assertEquals(dictionaryID, reopened.dictionaryEntries().byLocalSourceItem(legacyID).single().id)
        assertEquals(1, reopened.dictionaryEntries().observeCountsByItem().first().single().count)
    }

    @Test fun computedPropertiesFollowTheIosRules() {
        val text = LearningItemEntity(
            id = UUID.randomUUID(),
            title = "T",
            mediaKind = "text",
            mediaFilename = "",
            transcriptFilename = "t.txt",
            duration = 0.0,
        )
        assertFalse(text.hasAudio)
        assertTrue(text.hasText)
        assertEquals("Text only", text.resourceStatus)
        val book = text.copy(
            tracks = listOf(
                LearningTrack("1", "Short", "1.m4a", duration = 10.0, isCompleted = true),
                LearningTrack("2", "Long", "2.m4a", duration = 90.0),
            ),
        )
        assertEquals(0.1, book.readingProgress, 0.0001)
        assertEquals("Without synchronization", book.resourceStatus)
        assertEquals(1.0, book.copy(isBookCompleted = true).readingProgress, 0.0)
        val parts = text.copy(
            parts = listOf(
                LearningPart(start = 0.0, end = 25.0, isCompleted = true),
                LearningPart(start = 25.0, end = 100.0),
            ),
        )
        assertEquals(0.25, parts.readingProgress, 0.0)
        assertEquals(1, parts.partIndex(30.0))
    }

    @Test fun keysMatchTheIosHashes() {
        assertEquals("[\"pl\",\"kot\"]", ReadVocabularyWordEntity.key("pl", "kot"))
        assertEquals(64, SentenceTranslationEntity.key("Kot", "pl", "ru").length)
        val word = ReadVocabularyWordEntity("pl", "kot", Instant.ofEpochSecond(10))
        assertEquals("[\"pl\",\"kot\"]", word.key)
    }
}
