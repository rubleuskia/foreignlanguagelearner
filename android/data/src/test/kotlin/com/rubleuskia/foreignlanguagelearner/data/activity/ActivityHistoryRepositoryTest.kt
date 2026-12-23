package com.rubleuskia.foreignlanguagelearner.data.activity

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityInterval
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityTimeRecorder
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningAnswerTransaction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningAnswerUndo
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundSelection
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundState
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.ReadVocabularyBatchEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ReadVocabularyWordEntity
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingKnowledge
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** The Room counterpart of `UserActivityTests.swift`: the history rows written by the core transactions. */
@RunWith(RobolectricTestRunner::class)
class ActivityHistoryRepositoryTest {
    private class SaveFailure : IOException("fileWriteUnknown")

    private lateinit var database: ProfileDatabase
    private lateinit var repository: ActivityHistoryRepository
    private var writes = 0
    private val calendar = ActivityCalendar(ZoneId.of("Europe/Warsaw"))

    @Before
    fun open() {
        database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
        repository = ActivityHistoryRepository(database) { writes += 1 }
    }

    @After
    fun close() = database.close()

    @Test
    fun answerUndoAndFailedSaveAreAtomic() = runTest {
        val entry = TestLearningEntry()
        val store = repository.store
        var round = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(entry.id))
        val previousRound = round
        assertThrows(SaveFailure::class.java) {
            LearningAnswerTransaction.apply(
                entry,
                round,
                entry.id,
                round.currentPresentationID,
                right = true,
                activity = store,
            ) {
                throw SaveFailure()
            }
        }
        assertEquals(0, repository.all().size)
        assertEquals(2, entry.learningLevel)
        round = checkNotNull(
            LearningAnswerTransaction.apply(entry, round, entry.id, round.currentPresentationID, right = true, activity = store) {},
        )
        val event = repository.all().single()
        assertEquals(2, event.fromLevel)
        assertEquals(3, event.toLevel)
        assertEquals(event, repository.event(entry.id, entry.levelChangedAt))
        val undo = LearningAnswerUndo(
            entryID = entry.id,
            previousLevel = 2,
            savedLevel = 3,
            previousRound = previousRound,
            answeredRound = round,
            expiresAt = Instant.now().plusSeconds(30),
            savedLevelChangedAt = entry.levelChangedAt,
        )
        assertThrows(SaveFailure::class.java) { undo.restore(entry, round, activity = store) { throw SaveFailure() } }
        assertFalse(checkNotNull(repository.get(event.id)).reverted)
        assertNotNull(undo.restore(entry, round, activity = store) {})
        assertTrue(checkNotNull(repository.get(event.id)).reverted)
        assertNull(repository.event(entry.id, event.date))
        assertTrue("every write invalidates the statistics", writes >= 3)
    }

    @Test
    fun levelChangeRecordsTheEntryAndSkipsUnchangedLevels() = runTest {
        val entry = TestLearningEntry(learningLevel = 3)
        entry.levelChangedAt = Instant.parse("2026-10-28T10:00:00Z")
        assertNull(repository.levelChange(entry, from = 3, origin = "manual"))
        val record = checkNotNull(repository.levelChange(entry, from = 2, origin = "manual"))
        assertEquals("dzień dobry", record.phrase)
        assertEquals("добрый день", record.translation)
        assertEquals(entry.levelChangedAt, record.date)
        assertEquals("manual", record.origin)
        assertEquals(listOf(record), repository.all())
        repository.setReverted(record.id, true)
        assertTrue(checkNotNull(repository.get(record.id)).reverted)
    }

    @Test
    fun insertKeepsTheIosValidation() = runTest {
        val time = ActivityRecord(language = "pl", date = Instant.now(), kind = "time", seconds = 90.0)
        repository.insert(time)
        assertThrows(IllegalArgumentException::class.java) {
            repository.store.insert(time.copy(id = UUID.randomUUID(), kind = "unknown"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            repository.store.insert(time.copy(id = UUID.randomUUID(), seconds = -1.0))
        }
        assertEquals(1, repository.all().size)
    }

    @Test
    fun eventsOfAPeriodAreHalfOpenAndFilteredByLanguage() = runTest {
        val start = Instant.parse("2026-10-26T00:00:00Z")
        repository.insert(ActivityRecord(language = "pl", date = start, kind = "time", seconds = 10.0))
        repository.insert(
            ActivityRecord(language = "pl", date = start.plusSeconds(3600), kind = "time", seconds = 20.0),
        )
        repository.insert(
            ActivityRecord(language = "en-GB", date = start.plusSeconds(60), kind = "time", seconds = 30.0),
        )
        val interval = ActivityInterval(start, start.plusSeconds(3600))
        assertEquals(listOf(10.0, 30.0), repository.events(interval).map { it.seconds })
        assertEquals(listOf(30.0), repository.events(interval, "en").map { it.seconds })
        assertEquals(3, repository.events(ActivityInterval(start, start.plusSeconds(7200))).size)
    }

    @Test
    fun timeRecorderExcludesSuspensionPausesSplitsMidnightAndGrowsOneRow() = runTest {
        val recorder = ActivityTimeRecorder()
        val start = Instant.parse("2026-10-27T22:59:59Z") // 23:59:59 Warsaw
        recorder.tick(eligible = true, now = start, uptime = 10.0, calendar = calendar)
        recorder.tick(eligible = true, now = start.plusSeconds(2), uptime = 12.0, calendar = calendar)
        recorder.tick(eligible = false, now = start.plusSeconds(3), uptime = 13.0, calendar = calendar)
        recorder.tick(eligible = true, now = start.plusSeconds(100), uptime = 110.0, calendar = calendar)
        recorder.tick(eligible = true, now = start.plusSeconds(200), uptime = 210.0, calendar = calendar)
        recorder.flush("pl", repository.store, force = true) {}
        val events = repository.all()
        assertEquals(2, events.size)
        assertEquals(2.0, events.sumOf { it.seconds }, 0.01)
        assertEquals(2, events.map { calendar.startOfDay(it.date) }.toSet().size)
        assertTrue(events.all { it.kind == "time" && it.isValid })
        recorder.tick(eligible = true, now = start.plusSeconds(202), uptime = 212.0, calendar = calendar)
        recorder.flush("pl", repository.store, force = true) {}
        val grown = repository.all()
        assertEquals(2, grown.size)
        assertEquals(4.0, grown.sumOf { it.seconds }, 0.01)
        assertEquals(events.map { it.id }.toSet(), grown.map { it.id }.toSet())
    }

    @Test
    fun historySurvivesSourceDeletionAndSnapshotDeduplicatesReadingWords() = runTest {
        val item = UUID.randomUUID()
        val entity =
            DictionaryEntryEntity(
                text = "dzień dobry",
                sourceItemID = item,
                sourceTitle = "Story",
                localSourceItemID = item,
            )
        database.dictionaryEntries().upsert(listOf(entity))
        val entry = TestLearningEntry(id = entity.id, learningLevel = 3, levelChangedAt = Instant.now())
        repository.levelChange(entry, from = 2, origin = "manual")
        val vocabulary = database.readingVocabulary()
        vocabulary.insertWords(listOf(ReadVocabularyWordEntity("pl", "kot", Instant.parse("2026-10-20T12:00:00Z"))))
        vocabulary.insertBatches(
            listOf(
                ReadVocabularyBatchEntity(
                    languageCode = "pl",
                    formsData = ReadingKnowledge.encode(setOf("kot", "pies")).single(),
                    firstLearnedAt = Instant.parse("2026-10-21T12:00:00Z"),
                ),
            ),
        )
        database.dictionaryEntries().deleteByLocalSourceItem(item)
        val snapshot = ActivitySnapshotLoader.load(database)
        assertEquals(2, snapshot.words.size)
        assertEquals(1, snapshot.events.size)
        assertEquals(1, snapshot.words.count { it.date == Instant.parse("2026-10-20T12:00:00Z") })
        assertEquals(listOf("pl"), snapshot.languageCodes)
    }
}
