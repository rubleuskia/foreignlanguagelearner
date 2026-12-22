package com.rubleuskia.foreignlanguagelearner.data.vocabulary

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPart
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.ReadVocabularyWordEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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
class ReadingVocabularyStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val store = ReadingVocabularyStore(database, { File(folder.root, it.toString()) }, VocabularyIndex(null))

    @After fun close() = database.close()

    private fun letters(number: Int): String {
        var value = number
        val word = StringBuilder("w")
        do {
            word.append('a' + value % 26)
            value /= 26
        } while (value > 0)
        return word.toString()
    }

    @Test fun migrationLearnsCompletedPartsOnceAndCompletionAddsNewWords() = runTest {
        database.readingVocabulary().insertWords(
            listOf(ReadVocabularyWordEntity("pl", "kot", Instant.ofEpochSecond(10))),
        )
        val item = LearningItemEntity(
            id = UUID.randomUUID(),
            title = "Existing",
            mediaKind = "audio",
            mediaFilename = "media.wav",
            transcriptFilename = "text.srt",
            duration = 10.0,
            segments = listOf(TranscriptSegment(0.0, 10.0, "Kot śpi")),
            parts = listOf(LearningPart(start = 0.0, end = 10.0, isCompleted = true, lastPosition = 3.0)),
        )
        database.learningItems().upsert(item)
        store.start()
        assertTrue(store.state.value.errorMessage, store.ready)
        assertEquals(setOf("kot", "śpi"), store.forms("pl"))
        assertEquals(1, database.learningItems().get(item.id)?.readingVocabularyMigrationVersion)
        assertEquals(1, database.readingVocabulary().batchCount())

        val large = LearningItemEntity(
            id = UUID.randomUUID(),
            title = "Large",
            mediaKind = "text",
            mediaFilename = "",
            transcriptFilename = "text.txt",
            duration = 0.0,
            segments = listOf(TranscriptSegment(text = (0 until 5000).joinToString(" ") { letters(it) })),
            readingVocabularyMigrationVersion = 1,
        )
        database.learningItems().upsert(large)
        store.refreshLibrary(listOf(item, large))
        assertEquals(BookVocabularySummary(5000, 5000), store.state.value.bookSummaries[large.id])
        val proposal = store.prepare(large, ReadingScope.Book)
        assertEquals(5000, proposal.added)
        store.complete(proposal)
        store.refreshLibrary(listOf(item, large))
        assertEquals(BookVocabularySummary(5000, 0), store.state.value.bookSummaries[large.id])
        assertEquals(5002, store.forms("pl").size)
        assertEquals(1 + 3, database.readingVocabulary().batchCount())
        assertTrue(database.learningItems().get(large.id)!!.isBookCompleted)
        assertEquals(5002, ReadingKnowledge.words(database.readingVocabulary()).size)
        // A proposal built from text that no longer matches the stored book is rejected.
        val stale = runCatching {
            store.prepare(large.copy(segments = listOf(TranscriptSegment(text = "nowe słowo"))), ReadingScope.Book)
        }
        assertEquals(ReadingVocabularyError.CHANGED, (stale.exceptionOrNull() as? ReadingVocabularyException)?.error)
    }
}
