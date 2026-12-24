package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationOrigin
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundCheckpoint
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundSelection
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundState
import com.rubleuskia.foreignlanguagelearner.core.util.InMemoryPreferenceStore
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryFilter
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DueLabel
import com.rubleuskia.foreignlanguagelearner.data.dictionary.NextReady
import com.rubleuskia.foreignlanguagelearner.data.dictionary.PendingDeletion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** The derivation behind the Dictionary tab: language groups, filters, counters, the round entry. */
class DictionaryUiStateTest {
    private val polish = LearningItemEntity(
        id = UUID.randomUUID(),
        title = "Lalka",
        mediaKind = "text",
        mediaFilename = "",
        transcriptFilename = "text.txt",
        duration = 0.0,
        sourceLanguageCode = "pl",
    )
    private val english = polish.copy(id = UUID.randomUUID(), title = "Alice", sourceLanguageCode = "en")
    private val ready = DictionaryEntryEntity(
        text = "dzień dobry",
        sourceItemID = polish.id,
        sourceTitle = polish.title,
        translationText = "добрый день",
        translationOriginRaw = TranslationOrigin.MANUAL.rawValue,
        translationStatusRaw = TranslationStatus.READY.rawValue,
        levelChangedAt = Instant.EPOCH,
    )
    private val pending = DictionaryEntryEntity(text = "pies", sourceItemID = polish.id, sourceTitle = polish.title)
    private val learnt = ready.copy(
        id = UUID.randomUUID(),
        text = "do widzenia",
        learningLevel = 4,
        levelChangedAt = Instant.now(),
    )
    private val foreign = ready.copy(
        id = UUID.randomUUID(),
        text = "cat",
        sourceItemID = english.id,
        sourceTitle = english.title,
        sourceLanguageCode = "en",
    )
    private val entries = listOf(ready, pending, learnt, foreign)
    private val items = listOf(polish, english)

    @Test fun activeLanguageFiltersEntriesAndCountsLevels() {
        val state = DictionaryUiState.build(
            entries,
            items,
            storedLanguage = "pl-PL",
            controls = DictionaryControls(),
            preferences = InMemoryPreferenceStore(),
        )
        assertEquals(listOf("en", "pl"), state.languages.map { it.code })
        assertEquals("pl", state.activeLanguage)
        assertEquals(3, state.total)
        assertEquals(listOf("dzień dobry", "pies", "do widzenia"), state.visible.map { it.text })
        assertEquals(mapOf(1 to 2, 2 to 0, 3 to 0, 4 to 1), state.levelCounts)
        assertEquals(2, state.filterCounts[DictionaryFilter.LEARNING])
        assertEquals(1, state.filterCounts[DictionaryFilter.READY])
        assertEquals(1, state.filterCounts[DictionaryFilter.LEARNT])
        assertEquals(DueLabel.ToRepeat, state.dueLabels[ready.id])
        assertEquals(DueLabel.New, state.dueLabels[pending.id])
        assertEquals(1, state.roundAvailable)
        assertNull(state.unfinishedRound)
        assertEquals(listOf("Lalka" to 3), state.groups.map { it.title to it.entries.size })
    }

    @Test fun unknownStoredLanguageFallsBackToTheFirstGroupAndSearchFilters() {
        val english = DictionaryUiState.build(
            entries,
            items,
            storedLanguage = "de",
            controls = DictionaryControls(search = "CAT"),
            preferences = InMemoryPreferenceStore(),
        )
        assertEquals("en", english.activeLanguage)
        assertEquals(listOf("cat"), english.visible.map { it.text })
        val state = DictionaryUiState.build(
            entries,
            items,
            "en",
            DictionaryControls(search = "cat"),
            InMemoryPreferenceStore(),
        )
        assertEquals(listOf("cat"), state.visible.map { it.text })
        val polishOnly = DictionaryUiState.build(
            entries,
            items,
            "pl",
            DictionaryControls(search = "cat"),
            InMemoryPreferenceStore(),
        )
        assertTrue(polishOnly.visible.isEmpty())
    }

    @Test fun pendingDeletionHidesRowsAndUnfinishedRoundIsReported() {
        val preferences = InMemoryPreferenceStore()
        val round = LearningRoundState(
            sourceLanguage = "pl",
            selection = LearningRoundSelection.FIVE,
            selectedIDs = listOf(ready.id, pending.id),
            pendingIDs = listOf(pending.id),
            completedIDs = listOf(ready.id),
            skippedIDs = emptyList(),
            wrongAttemptCount = 0,
            currentPresentationID = UUID.randomUUID(),
        )
        LearningRoundCheckpoint.save(round, "pl", preferences)
        val state = DictionaryUiState.build(
            entries,
            items,
            "pl",
            DictionaryControls(filter = DictionaryFilter.ALL),
            preferences,
            pendingDeletion = PendingDeletion(ids = setOf(learnt.id), title = learnt.text),
        )
        assertEquals(listOf("dzień dobry", "pies"), state.visible.map { it.text })
        assertEquals(RoundProgress(answered = 1, total = 2), state.unfinishedRound)
        // R3-AND2-05: the deleted phrase leaves the round, which goes on with the other one.
        val withoutAnswered = DictionaryUiState.build(
            entries,
            items,
            "pl",
            DictionaryControls(filter = DictionaryFilter.ALL),
            preferences,
            pendingDeletion = PendingDeletion(ids = setOf(ready.id), title = ready.text),
        )
        assertEquals(RoundProgress(answered = 0, total = 1), withoutAnswered.unfinishedRound)
        val empty = DictionaryUiState.build(
            listOf(pending),
            items,
            "pl",
            DictionaryControls(),
            InMemoryPreferenceStore(),
        )
        assertEquals(0, empty.roundAvailable)
        assertEquals(NextReady.WaitingForTranslation, empty.nextReady)
    }
}
