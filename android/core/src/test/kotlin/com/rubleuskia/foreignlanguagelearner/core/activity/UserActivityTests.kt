package com.rubleuskia.foreignlanguagelearner.core.activity

import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupException
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupService
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryExport
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryState
import com.rubleuskia.foreignlanguagelearner.core.learning.FakeLearningEntry
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningAnswerTransaction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningAnswerUndo
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewAction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewState
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewTransaction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundSelection
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundState
import com.rubleuskia.foreignlanguagelearner.core.util.InMemoryPreferenceStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class UserActivityTests {
    private class SaveFailure : IOException("fileWriteUnknown")

    private val calendar = ActivityCalendar(ZoneId.of("Europe/Warsaw"), DayOfWeek.MONDAY)

    private fun date(text: String): Instant = Instant.parse(text)

    private fun entry(level: Int = 2): FakeLearningEntry =
        FakeLearningEntry(text = "dzień dobry", translationText = "добрый день", learningLevel = level)

    @Test
    fun testCountsUniquePhrasesHighestLevelAndExcludesUndoOtherLanguagesAndFuture() {
        val start = date("2026-10-26T00:00:00Z")
        val now = date("2026-10-28T12:00:00Z")
        val id = UUID.randomUUID()
        val first = ActivityRecord(
            language = "pl",
            date = start,
            kind = "level",
            entryID = id,
            fromLevel = 1,
            toLevel = 2,
        )
        val second = first.copy(id = UUID.randomUUID(), date = start.plusSeconds(10), fromLevel = 2, toLevel = 4)
        val undone = first.copy(id = UUID.randomUUID(), entryID = UUID.randomUUID(), reverted = true)
        val foreign = first.copy(id = UUID.randomUUID(), language = "en", entryID = UUID.randomUUID())
        val future = first.copy(id = UUID.randomUUID(), date = now.plusSeconds(3600), entryID = UUID.randomUUID())
        val time = ActivityRecord(language = "pl", date = start, kind = "time", seconds = 90.0)
        val snapshot = ActivitySnapshot(
            words = listOf(ActivityWord("pl", start), ActivityWord("en", start)),
            events = listOf(first, second, undone, foreign, future, time),
        )
        val summary = snapshot.summary("pl-PL", ActivityPeriod.WEEK.interval(now, calendar), now)
        assertEquals(1, summary.words)
        assertEquals(1, summary.phrases.size)
        assertEquals(4, summary.phrases.first().toLevel)
        assertEquals(2, summary.promotions)
        assertEquals(1, summary.learned)
        assertEquals(90.0, summary.seconds)
    }

    @Test
    fun testIntervalsRespectMondayMonthBoundaryAndDST() {
        val sunday = date("2026-10-25T12:00:00Z")
        assertEquals(25.0 * 3600, ActivityPeriod.DAY.interval(sunday, calendar).duration)
        val week = ActivityPeriod.WEEK.interval(sunday, calendar)
        assertEquals(DayOfWeek.MONDAY, calendar.dayOfWeek(week.start))
        assertFalse(week.contains(week.end.plusSeconds(1)))
        assertEquals(1, calendar.localDate(ActivityPeriod.MONTH.interval(sunday, calendar).start).dayOfMonth)
    }

    @Test
    fun testStreakAllowsTodayToBeUnfinishedButBreaksOnMissingDay() {
        val today = calendar.startOfDay(date("2026-10-28T12:00:00Z"))
        val yesterday = calendar.addingDays(today, -1)
        val before = calendar.addingDays(today, -2)
        val snapshot = ActivitySnapshot(words = listOf(ActivityWord("pl", yesterday), ActivityWord("pl", before)))
        assertEquals(2, snapshot.streak("pl", today, calendar))
        assertEquals(0, snapshot.streak("en", today, calendar))
        assertEquals(0, snapshot.streak("pl", calendar.addingDays(today, 1), calendar))
    }

    @Test
    fun testAnswerUndoAndFailedSaveAreAtomic() {
        val store = InMemoryActivityEventStore()
        val entry = entry()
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
        assertEquals(0, store.all.size)
        assertEquals(2, entry.learningLevel)
        assertEquals(previousRound, round)
        round = checkNotNull(
            LearningAnswerTransaction.apply(entry, round, entry.id, round.currentPresentationID, right = true, activity = store) {},
        )
        val event = checkNotNull(store.all.firstOrNull())
        assertEquals(2, event.fromLevel)
        assertEquals(3, event.toLevel)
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
        assertFalse(checkNotNull(store[event.id]).reverted)
        assertEquals(3, entry.learningLevel)
        assertNotNull(undo.restore(entry, round, activity = store) {})
        assertTrue(checkNotNull(store[event.id]).reverted)
        assertEquals(2, entry.learningLevel)
    }

    @Test
    fun testNoLevelChangeUndoDoesNotRevertAnOlderEvent() {
        val store = InMemoryActivityEventStore()
        val entry = entry(level = 1)
        entry.levelChangedAt = Instant.now()
        val prior = checkNotNull(ActivityHistory.levelChange(entry, from = 2, origin = "manual", store = store))
        var round = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(entry.id))
        val before = round
        round = checkNotNull(
            LearningAnswerTransaction.apply(entry, round, entry.id, round.currentPresentationID, right = false, activity = store) {
            },
        )
        val undo = LearningAnswerUndo(
            entryID = entry.id,
            previousLevel = 1,
            savedLevel = 1,
            previousRound = before,
            answeredRound = round,
            expiresAt = Instant.now().plusSeconds(30),
            savedLevelChangedAt = entry.levelChangedAt,
        )
        assertNotNull(undo.restore(entry, round, activity = store) {})
        assertFalse(checkNotNull(store[prior.id]).reverted)
    }

    @Test
    fun testHistorySurvivesSourceDeletionAndSnapshotDeduplicatesReadingWords() {
        val store = InMemoryActivityEventStore()
        val entry = entry()
        entry.learningLevel = 3
        entry.levelChangedAt = Instant.now()
        ActivityHistory.levelChange(entry, from = 2, origin = "manual", store = store)
        val builder = ActivityWordsBuilder()
        builder.remember("pl", "kot", date("2026-10-20T12:00:00Z"))
        for (form in listOf("kot", "pies")) builder.remember("pl", form, date("2026-10-21T12:00:00Z"))
        // The event references the entry by id only, so deleting the entry leaves history in place.
        val snapshot = ActivitySnapshot(words = builder.build(), events = store.all)
        assertEquals(2, snapshot.words.size)
        assertEquals(1, snapshot.events.size)
        assertEquals(1, snapshot.words.count { it.date == date("2026-10-20T12:00:00Z") })
    }

    @Test
    fun testTimeRecorderExcludesSuspensionPausesAndSplitsMidnight() {
        val store = InMemoryActivityEventStore()
        val recorder = ActivityTimeRecorder()
        val start = date("2026-10-27T22:59:59Z") // 23:59:59 Warsaw
        recorder.tick(eligible = true, now = start, uptime = 10.0, calendar = calendar)
        recorder.tick(eligible = true, now = start.plusSeconds(2), uptime = 12.0, calendar = calendar)
        recorder.tick(eligible = false, now = start.plusSeconds(3), uptime = 13.0, calendar = calendar)
        recorder.tick(eligible = true, now = start.plusSeconds(100), uptime = 110.0, calendar = calendar)
        recorder.tick(eligible = true, now = start.plusSeconds(200), uptime = 210.0, calendar = calendar)
        recorder.flush("pl", store, force = true) {}
        val events = store.all
        assertEquals(2, events.size)
        assertEquals(2.0, events.sumOf { it.seconds }, 0.01)
        assertEquals(2, events.map { calendar.startOfDay(it.date) }.toSet().size)
    }

    @Test
    fun testPreviewMarkKnownHistoryAndFailedSave() {
        val store = InMemoryActivityEventStore()
        val entry = entry(level = 1)
        var preview = LearningPreviewState.start(LearningRoundSelection.FIVE, listOf(entry.id))
        assertThrows(SaveFailure::class.java) {
            LearningPreviewTransaction.apply(
                entry,
                preview,
                preview.currentPresentationID,
                LearningPreviewAction.MARK_AS_KNOWN,
                activity = store,
            ) { throw SaveFailure() }
        }
        assertEquals(1, entry.learningLevel)
        assertEquals(0, store.all.size)
        preview = checkNotNull(
            LearningPreviewTransaction.apply(
                entry,
                preview,
                preview.currentPresentationID,
                LearningPreviewAction.MARK_AS_KNOWN,
                activity = store,
            ) {},
        )
        assertTrue(preview.isComplete)
        val event = checkNotNull(store.all.firstOrNull())
        assertEquals(1, event.fromLevel)
        assertEquals(4, event.toLevel)
        assertEquals("preview", event.origin)
    }

    @Test
    fun testTimeFlushUpdatesOneSessionRowAndBackupTakesMaximum() {
        val store = InMemoryActivityEventStore()
        val recorder = ActivityTimeRecorder()
        val start = date("2026-10-28T10:00:00Z")
        recorder.tick(eligible = true, now = start, uptime = 10.0, calendar = calendar)
        recorder.tick(eligible = true, now = start.plusSeconds(2), uptime = 12.0, calendar = calendar)
        recorder.flush("pl", store, force = true) {}
        val firstRows = store.all
        val first = backup(firstRows)
        recorder.tick(eligible = true, now = start.plusSeconds(4), uptime = 14.0, calendar = calendar)
        recorder.flush("pl", store, force = true) {}
        assertEquals(1, store.all.size)
        assertEquals(4.0, store.all[0].seconds)
        assertEquals(firstRows[0].id, store.all[0].id)
        val second = backup(store.all)
        var target = LibraryState(emptyList(), emptyList())
        for (file in listOf(first, second, first)) {
            val document = LibraryBackupService.decode(file)
            val plan = LibraryBackupService.restore(
                LibraryBackupService.preview(document, emptyList(), emptyList()),
                target,
            )
            target = target.copy(activity = merged(target.activity, plan.activityUpdates, plan.activityInsertions))
        }
        assertEquals(1, target.activity.size)
        assertEquals(4.0, target.activity[0].seconds)
        recorder.tick(eligible = true, now = start.plusSeconds(6), uptime = 16.0, calendar = calendar)
        recorder.flush("pl", store, force = true) { throw SaveFailure() }
        assertEquals(4.0, store.all[0].seconds)
        assertEquals("fileWriteUnknown", recorder.error)
        assertEquals(mapOf(calendar.startOfDay(start) to 2.0), recorder.pendingSeconds)
    }

    @Test
    fun testActivityRecordValidationAndPromotionFlags() {
        val id = UUID.randomUUID()
        val level = ActivityRecord(
            language = "pl",
            date = Instant.EPOCH,
            kind = "level",
            entryID = id,
            fromLevel = 1,
            toLevel = 2,
        )
        assertTrue(level.isValid)
        assertTrue(level.isPromotion)
        assertFalse(level.copy(reverted = true).isPromotion)
        assertFalse(level.copy(fromLevel = 2, toLevel = 1).isPromotion)
        assertFalse(level.copy(entryID = null).isValid)
        assertFalse(level.copy(fromLevel = 0).isValid)
        assertFalse(level.copy(toLevel = 5).isValid)
        assertFalse(level.copy(toLevel = 1).isValid)
        assertFalse(level.copy(seconds = 1.0).isValid)
        assertFalse(level.copy(language = "").isValid)
        val time = ActivityRecord(language = "pl", date = Instant.EPOCH, kind = "time", seconds = 90.0)
        assertTrue(time.isValid)
        assertFalse(time.copy(seconds = -1.0).isValid)
        assertFalse(time.copy(seconds = Double.NaN).isValid)
        assertFalse(time.copy(seconds = 172_801.0).isValid)
        assertFalse(time.copy(entryID = id).isValid)
        assertFalse(time.copy(kind = "unknown").isValid)
    }

    private fun backup(activity: List<ActivityRecord>): ByteArray =
        LibraryBackupService.export(
            LibraryExport(emptyList(), emptyList(), emptyList(), activity, emptyList(), InMemoryPreferenceStore()),
        )

    private fun merged(
        current: List<ActivityRecord>,
        updates: List<ActivityRecord>,
        insertions: List<ActivityRecord>,
    ): List<ActivityRecord> {
        val byID = updates.associateBy { it.id }
        return current.map { byID[it.id] ?: it } + insertions
    }

    @Test
    fun testBackupMergesHistoryIdempotentlyAndPreservesLocalUndo() {
        val record =
            ActivityRecord(
                language = "pl",
                date = date("2026-10-28T10:00:00.250Z"),
                kind = "level",
                entryID = UUID.randomUUID(),
                fromLevel = 1,
                toLevel = 2,
            )
        val document = LibraryBackupService.decode(backup(listOf(record)))
        assertEquals(listOf(record), document.activity)
        var destination = LibraryState(emptyList(), emptyList())
        repeat(2) {
            val plan = LibraryBackupService.restore(
                LibraryBackupService.preview(document, emptyList(), emptyList()),
                destination,
            )
            destination = destination.copy(activity = merged(destination.activity, plan.activityUpdates, plan.activityInsertions))
        }
        assertEquals(1, destination.activity.size)
        destination = destination.copy(activity = listOf(destination.activity[0].copy(reverted = true)))
        val plan = LibraryBackupService.restore(
            LibraryBackupService.preview(document, emptyList(), emptyList()),
            destination,
        )
        destination = destination.copy(activity = merged(destination.activity, plan.activityUpdates, plan.activityInsertions))
        assertTrue(destination.activity[0].reverted)
        assertTrue(plan.activityUpdates.isEmpty() && plan.activityInsertions.isEmpty())
        val invalid = document.copy(activity = listOf(record.copy(kind = "unknown")))
        assertThrows(
            LibraryBackupException::class.java,
        ) { LibraryBackupService.decode(LibraryBackupService.encode(invalid)) }
        val legacy = document.copy(activity = null)
        assertNull(LibraryBackupService.decode(LibraryBackupService.encode(legacy)).activity)
        val conflicting = destination.copy(activity = listOf(record.copy(toLevel = 3)))
        assertThrows(LibraryBackupException::class.java) {
            LibraryBackupService.restore(LibraryBackupService.preview(document, emptyList(), emptyList()), conflicting)
        }
    }
}
