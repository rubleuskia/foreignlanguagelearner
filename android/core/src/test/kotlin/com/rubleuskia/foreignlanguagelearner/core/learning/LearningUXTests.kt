package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSourceResolver
import com.rubleuskia.foreignlanguagelearner.core.audio.TestAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.audio.entry
import com.rubleuskia.foreignlanguagelearner.core.audio.legacyItem
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftDate
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.util.InMemoryPreferenceStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.UUID

class LearningUXTests {
    private class SaveFailure : IOException("fileWriteUnknown")

    private fun answer(
        entry: LearningEntry,
        round: LearningRoundState,
        right: Boolean,
        presentationID: UUID = round.currentPresentationID,
        expectedEntryID: UUID = entry.id,
        now: Instant = Instant.now(),
        save: () -> Unit = {},
    ): LearningRoundState? = LearningAnswerTransaction.apply(
        entry,
        round,
        expectedEntryID,
        presentationID,
        right,
        now,
        save = save,
    )

    private fun roundTrip(round: LearningRoundState): LearningRoundState =
        SwiftJson.decode(
            LearningRoundState.serializer(),
            SwiftJson.encode(LearningRoundState.serializer(), round, SwiftJson.Format.compact),
        )

    @Test
    fun testFourFailuresBlockPromotionUntilNextRoundAndSurviveCheckpoint() {
        val entry = trainingEntry(level = 1)
        var round = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(entry.id))
        repeat(4) {
            round = checkNotNull(answer(entry, round, right = false))
            assertEquals(entry.id, round.currentID)
        }
        round = roundTrip(round)
        assertEquals(4, round.wrongAttemptsByEntry?.get(entry.id))
        round = checkNotNull(answer(entry, round, right = true))
        assertTrue(round.isComplete)
        assertEquals(1, entry.learningLevel)
        val next = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(entry.id))
        assertNotNull(answer(entry, next, right = true))
        assertEquals(2, entry.learningLevel)
    }

    @Test
    fun testThreeFailuresStillAllowPromotionAndFailedSaveDoesNotCount() {
        val entry = trainingEntry(level = 1)
        var round = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(entry.id))
        repeat(3) { round = checkNotNull(answer(entry, round, right = false)) }
        val before = round
        assertThrows(SaveFailure::class.java) { answer(entry, round, right = false, save = { throw SaveFailure() }) }
        assertEquals(before, round)
        assertEquals(3, round.wrongAttemptsByEntry?.get(entry.id))
        assertNotNull(answer(entry, round, right = true))
        assertEquals(2, entry.learningLevel)
    }

    @Test
    fun testRoundLevelsSurviveCheckpointAndLegacyDecoding() {
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        var round = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(first, second))
            .copy(initialLevels = mapOf(first to 2, second to 3))
        round = checkNotNull(round.recordAnswer(first, round.currentPresentationID, right = true))
        val preferences = InMemoryPreferenceStore()
        LearningRoundCheckpoint.save(round, preferences = preferences)
        assertEquals(round.initialLevels, LearningRoundCheckpoint.load(preferences)?.initialLevels)

        val data = SwiftJson.encode(LearningRoundState.serializer(), round, SwiftJson.Format.compact)
        val legacy =
            JsonObject(
                Json.parseToJsonElement(data).jsonObject.filterKeys {
                    it != "initialLevels" && it != "wrongAttemptsByEntry"
                },
            )
        val restored = SwiftJson.decode(LearningRoundState.serializer(), legacy.toString())
        assertNull(restored.initialLevels)
        assertTrue(restored.canResume)
        LearningRoundCheckpoint.save(null, preferences = preferences)
        assertNull(LearningRoundCheckpoint.load(preferences))
    }

    @Test
    fun testReviewReadinessExcludesLearntAndUntranslatedWords() {
        val entry = trainingEntry(level = 2)
        entry.levelChangedAt = SwiftDate.DISTANT_PAST
        assertTrue(entry.isReadyForReview())
        entry.learningLevel = 4
        assertFalse(entry.isReadyForReview())
        entry.learningLevel = 2
        entry.translationText = null
        assertFalse(entry.isReadyForReview())
        entry.translationText = "замок"
        entry.levelChangedAt = SwiftDate.DISTANT_FUTURE
        assertFalse(entry.isReadyForReview())
        entry.levelChangedAt = null
        assertFalse(entry.isReadyForReview())
    }

    @Test
    fun testCooldownRemainingTimeUsesSavedDateAndCurrentSettings() {
        val preferences = InMemoryPreferenceStore()
        val now = Instant.ofEpochSecond(1_800_000_000)
        val entry = trainingEntry(level = 2)
        entry.levelChangedAt = now
        assertEquals(72.0 * 3600, LearningCooldown.remainingTime(entry, now, preferences))
        assertEquals("3d 0h 0m", LearningCooldown.remainingDescription(72.0 * 3600))
        assertEquals("1d 1h 2m", LearningCooldown.remainingDescription(90_061.0))
        assertEquals("0d 0h 1m", LearningCooldown.remainingDescription(1.0))
        assertEquals(0.0, LearningCooldown.remainingTime(entry, now.plusSeconds(72 * 3600), preferences))
        preferences.set("learning.cooldown.level.2", 1.0)
        assertEquals(1800.0, LearningCooldown.remainingTime(entry, now.plusSeconds(1800), preferences))
        entry.levelChangedAt = null
        assertNull(LearningCooldown.remainingTime(entry, now, preferences))
    }

    @Test
    fun testCooldownBoundariesOverridesAndLegacyBackfill() {
        val preferences = InMemoryPreferenceStore()
        val now = Instant.ofEpochSecond(1_800_000_000)
        for ((level, hours) in listOf(1 to 24L, 2 to 72L, 3 to 96L)) {
            val entry = trainingEntry(level = level)
            entry.levelChangedAt = now
            assertFalse(LearningCooldown.isReady(entry, now.plusSeconds(hours * 3600 - 1), preferences))
            assertTrue(LearningCooldown.isReady(entry, now.plusSeconds(hours * 3600), preferences))
            assertTrue(LearningRoundPool.entries(listOf(entry), now = now, preferences = preferences).isEmpty())
            assertEquals(
                1,
                LearningRoundPool.entries(
                    listOf(entry),
                    ignoreCooldown = true,
                    now = now,
                    preferences = preferences,
                ).size,
            )
        }
        val legacy = trainingEntry(level = 2)
        legacy.levelChangedAt = null
        LearningCooldown.backfill(listOf(legacy), now) {}
        LearningCooldown.backfill(listOf(legacy), now.plusSeconds(100)) {}
        assertEquals(now, legacy.levelChangedAt)
        preferences.set("learning.cooldown.level.2", 0.0)
        assertTrue(LearningCooldown.isReady(legacy, now, preferences))
    }

    @Test
    fun testCooldownAnswerRollbackAndUndo() {
        val entry = trainingEntry(level = 1)
        val originalDate = entry.levelChangedAt
        var round = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(entry.id))
        val before = round
        assertThrows(SaveFailure::class.java) { answer(entry, round, right = true, save = { throw SaveFailure() }) }
        assertEquals(1, entry.learningLevel)
        assertEquals(originalDate, entry.levelChangedAt)
        round = checkNotNull(answer(entry, round, right = true))
        assertFalse(LearningCooldown.isReady(entry))
        val undo = LearningAnswerUndo(
            entryID = entry.id,
            previousLevel = 1,
            savedLevel = 2,
            previousRound = before,
            answeredRound = round,
            expiresAt = Instant.now().plusSeconds(3),
            previousLevelChangedAt = originalDate,
            savedLevelChangedAt = entry.levelChangedAt,
        )
        assertNotNull(undo.restore(entry, round) {})
        assertEquals(originalDate, entry.levelChangedAt)
    }

    @Test
    fun testPoolFillsRoundFromLowestLevelsFirst() {
        val first = trainingEntry(level = 1)
        val second = trainingEntry(level = 1)
        val higher = trainingEntry(level = 2)
        val highest = trainingEntry(level = 3)
        val known = trainingEntry(level = 4)
        val untranslated = trainingEntry(level = 1)
        untranslated.translationText = null
        known.levelChangedAt = Instant.now()
        val entries = listOf(highest, first, higher, second, known, untranslated, first)
        val expected = setOf(first.id, second.id, higher.id, highest.id)
        assertEquals(expected, LearningRoundPool.entries(entries, limit = 30).map { it.id }.toSet())
        assertEquals(2, LearningRoundPool.entries(entries, limit = 2).size)
        first.learningLevel = 2
        assertEquals(expected, LearningRoundPool.entries(entries).map { it.id }.toSet())
        second.learningLevel = 2
        assertEquals(expected, LearningRoundPool.entries(entries).map { it.id }.toSet())
        first.learningLevel = 3
        second.learningLevel = 3
        higher.learningLevel = 3
        assertEquals(4, LearningRoundPool.entries(entries).size)
        assertTrue(LearningRoundPool.entries(listOf(known, untranslated)).isEmpty())
    }

    @Test
    fun testLearntPhraseReturnsForCheckAfterThirtyDays() {
        val preferences = InMemoryPreferenceStore()
        val learnt = trainingEntry(level = 4)
        val now = Instant.now()
        learnt.levelChangedAt = now.minus(Duration.ofDays(29))
        assertTrue(LearningRoundPool.entries(listOf(learnt), now = now, preferences = preferences).isEmpty())
        learnt.levelChangedAt = now.minus(Duration.ofDays(31))
        assertEquals(
            listOf(
                learnt.id,
            ),
            LearningRoundPool.entries(listOf(learnt), now = now, preferences = preferences).map {
                it.id
            },
        )

        val extra = List(3) { trainingEntry(level = 4) }
        extra.forEach { it.levelChangedAt = learnt.levelChangedAt }
        assertEquals(
            LearningRoundPool.LEARNT_PER_ROUND,
            LearningRoundPool.entries(listOf(learnt) + extra, now = now, preferences = preferences).size,
        )

        val round = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(learnt.id))
        assertNotNull(answer(learnt, round, right = true, now = now))
        assertEquals(4, learnt.learningLevel)
        assertTrue(checkNotNull(learnt.levelChangedAt) > now.minusSeconds(60))
    }

    @Test
    fun testListeningMissOpensNextRoundAndNewPhrasesShareTheRound() {
        val preferences = InMemoryPreferenceStore()
        val reviews = List(6) { trainingEntry(level = 2) }
        val new = List(6) { trainingEntry(level = 1) }
        val missed = trainingEntry(level = 3)
        missed.levelChangedAt = Instant.now()
        ListeningMisses.add(missed.id, preferences)
        val pool = LearningRoundPool.entries(reviews + new + listOf(missed), limit = 6, preferences = preferences)
        assertEquals(missed.id, pool.firstOrNull()?.id)
        assertEquals(6, pool.size)
        assertTrue(pool.count { it.learningLevel == 1 } >= 1)
        ListeningMisses.remove(missed.id, preferences)
        assertFalse(LearningRoundPool.entries(listOf(missed), preferences = preferences).any { it.id == missed.id })
    }

    @Test
    fun testOfflineListeningChoicesSkipTheAnswerAndRepeats() {
        val choices = ListeningLocalChoices.distractors("дом", listOf("Дом", "кот", "кот ", "лес", "", "море", "небо"))
        assertEquals(ListeningLocalChoices.COUNT, choices.size)
        assertFalse(choices.any { it.lowercase() == "дом" })
        assertEquals(choices.size, choices.toSet().size)
    }

    @TestFactory
    fun testUndoRestoresRightAndWrongIncludingRoundCompletion() = TestCases.of(
        "testUndoRestoresRightAndWrongIncludingRoundCompletion",
        listOf(true, false),
        label = { if (it) "right answer" else "wrong answer" },
    ) { right ->
        val entry = trainingEntry(level = 3)
        val before = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(entry.id))
        var round =
            checkNotNull(answer(entry, before, right = right, presentationID = before.currentPresentationID))
        val now = Instant.now()
        val undo = LearningAnswerUndo(
            entryID = entry.id,
            previousLevel = 3,
            savedLevel = entry.learningLevel,
            previousRound = before,
            answeredRound = round,
            expiresAt = now.plusSeconds(3),
        )
        round = checkNotNull(undo.restore(entry, round, now) {})
        assertEquals(3, entry.learningLevel)
        assertEquals(before.pendingIDs, round.pendingIDs)
        assertEquals(emptyList<UUID>(), round.completedIDs)
        assertEquals(0, round.wrongAttemptCount)
        assertFalse(round.isComplete)
        assertTrue(round.hasValidPartition)
        assertNotEquals(before.currentPresentationID, round.currentPresentationID)
        assertNull(undo.restore(entry, round, now) {})
    }

    @Test
    fun testUndoExpiryAndSaveFailurePreserveAnsweredState() {
        val entry = trainingEntry(level = 1)
        val before = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(entry.id))
        val round = checkNotNull(answer(entry, before, right = true, presentationID = before.currentPresentationID))
        val now = Instant.now()
        val undo = LearningAnswerUndo(
            entryID = entry.id,
            previousLevel = 1,
            savedLevel = 2,
            previousRound = before,
            answeredRound = round,
            expiresAt = now.plusSeconds(3),
        )
        assertThrows(SaveFailure::class.java) { undo.restore(entry, round, now) { throw SaveFailure() } }
        assertEquals(2, entry.learningLevel)
        assertNull(undo.restore(entry, round, now.plusSeconds(3)) { fail("Expired undo must not save") })
        assertEquals(2, entry.learningLevel)
    }

    @Test
    fun testUnfinishedRoundCheckpointSurvivesReopeningAndClearsOnCompletion() {
        val preferences = InMemoryPreferenceStore()
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        var round = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(a, b))
        LearningRoundCheckpoint.save(round, preferences = preferences)
        assertNull(LearningRoundCheckpoint.load(preferences))
        round = checkNotNull(round.recordAnswer(a, round.currentPresentationID, right = false))
        LearningRoundCheckpoint.save(round, preferences = preferences)
        var resumed = checkNotNull(LearningRoundCheckpoint.load(preferences))
        assertEquals(round, resumed)
        assertEquals(listOf(b, a), resumed.pendingIDs)
        resumed = checkNotNull(resumed.recordAnswer(b, resumed.currentPresentationID, right = true))
        LearningRoundCheckpoint.save(resumed, preferences = preferences)
        assertEquals(listOf(b), LearningRoundCheckpoint.load(preferences)?.completedIDs)
        resumed = checkNotNull(resumed.recordAnswer(a, resumed.currentPresentationID, right = true))
        LearningRoundCheckpoint.save(resumed, preferences = preferences)
        assertNull(LearningRoundCheckpoint.load(preferences))
    }

    @Test
    fun testCheckpointIgnoresCorruptDataAndClearsWhenRemainingEntryIsSkipped() {
        val preferences = InMemoryPreferenceStore()
        preferences.set(LearningRoundCheckpoint.KEY, "invalid".toByteArray())
        assertNull(LearningRoundCheckpoint.load(preferences))
        val id = UUID.randomUUID()
        var round = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(id))
        round = checkNotNull(round.recordAnswer(id, round.currentPresentationID, right = false))
        LearningRoundCheckpoint.save(round, preferences = preferences)
        round = checkNotNull(round.skip(id, round.currentPresentationID))
        LearningRoundCheckpoint.save(round, preferences = preferences)
        assertNull(LearningRoundCheckpoint.load(preferences))
    }

    @Test
    fun testRightAnswerPersistsLevelBeforeRoundCompletion() {
        val entry = trainingEntry(level = 2)
        var persistedLevel = entry.learningLevel
        var round = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(entry.id, UUID.randomUUID()))
        round = checkNotNull(answer(entry, round, right = true, save = { persistedLevel = entry.learningLevel }))
        assertFalse(round.isComplete)
        assertEquals(3, persistedLevel)
        val resumed = roundTrip(round)
        assertEquals(listOf(entry.id), resumed.completedIDs)
        assertFalse(resumed.pendingIDs.contains(entry.id))
    }

    @Test
    fun testRoundSelectionCountsForZeroThreeAndTwentyFiveAvailable() {
        assertEquals(0, LearningRoundSelection.FIVE.count(available = 0))
        assertEquals(3, LearningRoundSelection.FIVE.count(available = 3))
        assertEquals(10, LearningRoundSelection.TEN.count(available = 25))
        assertEquals(20, LearningRoundSelection.TWENTY.count(available = 25))
        assertEquals(25, LearningRoundSelection.ALL.count(available = 25))
    }

    @Test
    fun testRoundMaintainsFixedUniquePartitionAndRejectsDuplicatePresentation() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val firstPresentation = UUID.randomUUID()
        var round = LearningRoundState.start(
            LearningRoundSelection.FIVE,
            listOf(a, b, a),
            presentationID = firstPresentation,
        )
        assertEquals(listOf(a, b), round.selectedIDs)
        assertEquals(2, round.totalSelectedCount)

        val secondPresentation = UUID.randomUUID()
        round = checkNotNull(round.recordAnswer(a, firstPresentation, right = false, nextPresentationID = secondPresentation))
        assertEquals(listOf(b, a), round.pendingIDs)
        assertEquals(2, round.totalSelectedCount)
        assertNull(round.recordAnswer(a, firstPresentation, right = false))
        assertEquals(1, round.wrongAttemptCount)

        val thirdPresentation = UUID.randomUUID()
        round = checkNotNull(round.recordAnswer(b, secondPresentation, right = true, nextPresentationID = thirdPresentation))
        assertEquals(listOf(b), round.completedIDs)
        round = checkNotNull(round.recordAnswer(a, thirdPresentation, right = true))
        assertTrue(round.isComplete)
        assertEquals(listOf(b, a), round.completedIDs)
        assertTrue(round.hasValidPartition)
    }

    @Test
    fun testSingleWrongCreatesNewPresentationWithoutDuplicatingPendingID() {
        val id = UUID.randomUUID()
        val firstPresentation = UUID.randomUUID()
        val nextPresentation = UUID.randomUUID()
        var round = LearningRoundState.start(
            LearningRoundSelection.FIVE,
            listOf(id),
            presentationID = firstPresentation,
        )
        round = checkNotNull(round.recordAnswer(id, firstPresentation, right = false, nextPresentationID = nextPresentation))
        assertEquals(listOf(id), round.pendingIDs)
        assertEquals(nextPresentation, round.currentPresentationID)
        assertEquals(1, round.wrongAttemptCount)
        assertTrue(round.hasValidPartition)
    }

    @Test
    fun testSkipDoesNotChangeAttemptCountsOrRefillRound() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val presentation = UUID.randomUUID()
        var round = LearningRoundState.start(LearningRoundSelection.TWENTY, listOf(a, b), presentationID = presentation)
        round = checkNotNull(round.skip(a, presentation))
        assertEquals(listOf(b), round.pendingIDs)
        assertEquals(listOf(a), round.skippedIDs)
        assertEquals(0, round.rightAttemptCount)
        assertEquals(0, round.wrongAttemptCount)
        assertEquals(2, round.totalSelectedCount)
        assertTrue(round.hasValidPartition)
    }

    @Test
    fun testFailedSaveRestoresLevelAndDoesNotAdvanceRound() {
        val entry = trainingEntry(level = 2)
        val presentation = UUID.randomUUID()
        val round = LearningRoundState.start(
            LearningRoundSelection.FIVE,
            listOf(entry.id),
            presentationID = presentation,
        )
        assertThrows(SaveFailure::class.java) {
            answer(entry, round, right = true, presentationID = presentation, save = { throw SaveFailure() })
        }
        assertEquals(2, entry.learningLevel)
        assertEquals(listOf(entry.id), round.pendingIDs)
        assertEquals(0, round.rightAttemptCount)
        assertEquals(presentation, round.currentPresentationID)
    }

    @Test
    fun testGlobalLearntListIncludesPreviousLevelFourAndFiltersInvalidTranslations() {
        fun entry(text: String, level: Int, status: TranslationStatus = TranslationStatus.READY, date: Long) =
            FakeLearningEntry(
                text = text,
                translationText = "перевод",
                translationStatus = status,
                learningLevel = level,
                createdAt = Instant.ofEpochSecond(date),
            )
        val previous = entry("C", level = 4, date = 1)
        val becameLearnt = entry("B", level = 4, date = 2)
        val stillLearning = entry("A", level = 2, date = 3)
        val pending = entry("D", level = 4, status = TranslationStatus.PENDING, date = 4)
        val unsupported = entry("E", level = 4, status = TranslationStatus.UNSUPPORTED, date = 5)
        assertEquals(
            listOf("B", "C"),
            LearningCompletion.learntEntries(
                listOf(previous, becameLearnt, stillLearning, pending, unsupported),
            ).map { it.text },
        )
    }

    @Test
    fun testPhraseAudioResolverRequiresMatchingLocalFileAndValidRange() {
        val item = legacyItem(mediaFilename = "media.m4a", duration = 10.0)
        var entry = entry("zamek", item, segmentIndex = 0, audioStart = 2.0, audioEnd = 3.0)
        val missing = TestAudioEnvironment(exists = { false })
        val present = TestAudioEnvironment(exists = { true })
        assertNull(PhraseAudioSourceResolver.resolve(entry, listOf(item), missing))
        assertEquals(1.5..3.5, PhraseAudioSourceResolver.resolve(entry, listOf(item), present)?.identity?.range)
        entry = entry.copy(audioEnd = 11.0)
        assertNull(PhraseAudioSourceResolver.resolve(entry, listOf(item), present))
        entry = entry.copy(audioStart = 4.0, audioEnd = 3.0)
        assertNull(PhraseAudioSourceResolver.resolve(entry, listOf(item), present))
    }

    private fun previewEntry(level: Int = 1): FakeLearningEntry = trainingEntry(level = level)

    @Test
    fun testPreviewSkipExcludesWordWithoutMutatingOrSaving() {
        val entry = previewEntry(level = 2)
        val next = previewEntry()
        var preview = LearningPreviewState.start(LearningRoundSelection.FIVE, listOf(entry.id, next.id))
        val presentation = preview.currentPresentationID
        preview = checkNotNull(
            LearningPreviewTransaction.apply(entry, preview, presentation, LearningPreviewAction.SKIP) {
                fail("Skip must not save")
            },
        )
        assertEquals(2, entry.learningLevel)
        assertEquals(next.id, preview.currentID)
        assertTrue(preview.learningIDs.isEmpty())
        assertNull(
            LearningPreviewTransaction.apply(entry, preview, presentation, LearningPreviewAction.SKIP) {
                fail("Stale skip must not save")
            },
        )
        preview = checkNotNull(
            LearningPreviewTransaction.apply(next, preview, preview.currentPresentationID, LearningPreviewAction.SKIP) {
                fail("Skip must not save")
            },
        )
        assertTrue(preview.isComplete)
        assertTrue(preview.learningIDs.isEmpty())
    }

    @Test
    fun testPreviewCollectsOnlyStartLearningAndTransitionsToNormalRound() {
        val entries = listOf(previewEntry(), previewEntry(level = 2), previewEntry())
        var preview = LearningPreviewState.start(LearningRoundSelection.FIVE, entries.map { it.id } + entries[0].id)
        assertEquals(3, preview.selectedIDs.size)
        val actions = listOf(
            LearningPreviewAction.START_LEARNING,
            LearningPreviewAction.MOVE_TO_NEXT_LEVEL,
            LearningPreviewAction.MARK_AS_KNOWN,
        )
        for ((entry, action) in entries.zip(actions)) {
            preview = checkNotNull(LearningPreviewTransaction.apply(entry, preview, preview.currentPresentationID, action) {})
        }
        assertTrue(preview.isComplete)
        assertEquals(3, preview.reviewedCount)
        assertEquals(listOf(entries[0].id), preview.learningIDs)
        assertEquals(listOf(1, 3, 4), entries.map { it.learningLevel })
        val round = LearningRoundState.start(preview.selection, preview.learningIDs)
        assertEquals(entries[0].id, round.currentID)
        assertEquals(0, round.wrongAttemptCount)
        assertEquals(0, round.rightAttemptCount)
        assertTrue(round.hasValidPartition)
    }

    @Test
    fun testPreviewFailedSaveKeepsCardAndLevelAndRejectsStaleDoubleTap() {
        val entry = previewEntry(level = 3)
        var preview = LearningPreviewState.start(LearningRoundSelection.FIVE, listOf(entry.id))
        val original = preview
        for (action in listOf(LearningPreviewAction.MOVE_TO_NEXT_LEVEL, LearningPreviewAction.MARK_AS_KNOWN)) {
            assertThrows(SaveFailure::class.java) {
                LearningPreviewTransaction.apply(
                    entry,
                    preview,
                    preview.currentPresentationID,
                    action,
                ) { throw SaveFailure() }
            }
            assertEquals(3, entry.learningLevel)
            assertEquals(original, preview)
        }
        var saves = 0
        preview = checkNotNull(
            LearningPreviewTransaction.apply(entry, preview, original.currentPresentationID, LearningPreviewAction.MOVE_TO_NEXT_LEVEL) {
                saves += 1
            },
        )
        assertEquals(4, entry.learningLevel)
        assertEquals(1, saves)
        assertNull(
            LearningPreviewTransaction.apply(
                entry,
                preview,
                original.currentPresentationID,
                LearningPreviewAction.MOVE_TO_NEXT_LEVEL,
            ) {
                saves += 1
            },
        )
        assertEquals(1, saves)
        assertTrue(preview.learningIDs.isEmpty())
    }

    @Test
    fun testPreviewStartLearningDoesNotMutateOrSaveAndSkipHandlesMissingEntry() {
        val entry = previewEntry(level = 2)
        val missing = UUID.randomUUID()
        var preview = LearningPreviewState.start(LearningRoundSelection.FIVE, listOf(missing, entry.id))
        val stale = preview.currentPresentationID
        preview = checkNotNull(preview.advance(missing, stale, learn = false))
        assertNull(preview.advance(entry.id, stale, learn = false))
        preview = checkNotNull(
            LearningPreviewTransaction.apply(entry, preview, preview.currentPresentationID, LearningPreviewAction.START_LEARNING) {
                fail("Start learning does not change stored progress")
            },
        )
        assertEquals(2, entry.learningLevel)
        assertEquals(listOf(entry.id), preview.learningIDs)
    }
}
