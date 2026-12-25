package com.rubleuskia.foreignlanguagelearner.data.learning

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningLevel
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewAction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundSelection
import com.rubleuskia.foreignlanguagelearner.core.learning.ListeningMisses
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityHistoryRepository
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.NoOpLevelChangeSink
import com.rubleuskia.foreignlanguagelearner.data.settings.PreferenceSnapshot
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.translation.TestDatabases
import com.rubleuskia.foreignlanguagelearner.data.translation.TestEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.random.Random

/** The round over Room and the profile DataStore: the persistence half of `LearningUXTests.swift`. */
@RunWith(RobolectricTestRunner::class)
class LearningSessionStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val now = Instant.parse("2026-10-28T12:00:00Z")
    private var clock = now
    private lateinit var database: ProfileDatabase
    private lateinit var settings: ProfileSettings
    private lateinit var history: ActivityHistoryRepository
    private val item = TestEntries.item()

    @Before
    fun open() {
        database = TestDatabases.inline()
        settings = ProfileSettings(
            PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "ProfileDefaults.preferences_pb") },
        )
        history = ActivityHistoryRepository(database)
        runBlocking { database.learningItems().upsert(item) }
    }

    @After
    fun close() {
        scope.cancel()
        database.close()
    }

    /** A fresh store over the same files: what a relaunch of the app sees. */
    private fun store(seed: Int = 1): LearningSessionStore = LearningSessionStore(
        database,
        DictionaryStore(database, settings, NoOpLevelChangeSink, scope),
        settings,
        history,
        clock = { clock },
        random = Random(seed),
    )

    private fun entry(
        text: String,
        level: Int,
        changed: Instant? = now.minus(
            Duration.ofHours(200),
        ),
    ): DictionaryEntryEntity =
        TestEntries.entry(text, item).copy(
            translationText = "перевод $text",
            translationStatusRaw = TranslationStatus.READY.rawValue,
            learningLevel = level,
            levelChangedAt = changed,
        )

    private suspend fun insert(vararg entries: DictionaryEntryEntity) = database.dictionaryEntries().upsert(
        entries.toList(),
    )

    @Test
    fun poolPutsListeningMissesFirstThenReviewsThenNewAndSplitsThePreview() = runBlocking {
        val missed = entry("miss", level = 2)
        val review = entry("review", level = 3)
        val resting = entry("resting", level = 2, changed = now)
        val fresh = entry("fresh", level = 1)
        val untranslated = entry("raw", level = 1).copy(translationText = null)
        insert(missed, review, resting, fresh, untranslated)
        val preferences = PreferenceSnapshot.of(settings.store)
        ListeningMisses.add(missed.id, preferences)
        preferences.commit(settings.store)
        val store = store()

        val summary = store.summary("pl", LearningRoundSelection.TEN, includeResting = false)
        assertEquals(3, summary.readyCount)
        assertEquals(1, summary.restingCount)
        assertEquals(3, summary.roundCount)
        assertEquals(1, summary.newCount)
        assertNull(summary.unfinished)

        val setup = store.startRound("pl", LearningRoundSelection.TEN, ignoreCooldown = false)
        assertEquals(listOf(missed.id, review.id), setup.directIDs)
        assertEquals(listOf(fresh.id), setup.preview.selectedIDs)
        assertEquals(mapOf(missed.id to 2, review.id to 3, fresh.id to 1), setup.initialLevels)
        val withResting = store.startRound("pl", LearningRoundSelection.ALL, ignoreCooldown = true)
        assertEquals(setOf(missed.id, review.id, resting.id), withResting.directIDs.toSet())
    }

    /** The screen may answer with the row as it was before an undo or before the translation came. */
    @Test
    fun anAnswerIsWrittenOverTheStoredRowNotOverTheCopyOnTheScreen() = runBlocking {
        val onScreen = entry("review", level = 3)
        insert(onScreen.copy(learningLevel = 2, translationText = "новый перевод"))
        val store = store()
        val setup = store.startRound("pl", LearningRoundSelection.TEN, ignoreCooldown = false)
        val round = setup.round(setup.preview)

        val outcome = store.answer(onScreen, round, round.currentPresentationID, right = false)!!

        val saved = database.dictionaryEntries().get(onScreen.id)!!
        assertEquals(1, saved.learningLevel)
        assertEquals("новый перевод", saved.translationText)
        assertEquals(saved, outcome.entry)
        assertEquals(2, outcome.undo.previousLevel)
    }

    @Test
    fun aPhraseDeletedMeanwhileIsNotBroughtBackByItsAnswer() = runBlocking {
        val review = entry("review", level = 3)
        insert(review)
        val store = store()
        val setup = store.startRound("pl", LearningRoundSelection.TEN, ignoreCooldown = false)
        val round = setup.round(setup.preview)
        database.dictionaryEntries().deleteById(review.id)

        assertNull(store.answer(review, round, round.currentPresentationID, right = true))
        assertNull(database.dictionaryEntries().get(review.id))
    }

    @Test
    fun previewLearnsOrPromotesAndTheRoundKeepsThePoolOrder() = runBlocking {
        val review = entry("review", level = 2)
        val fresh = entry("fresh", level = 1)
        val known = entry("known", level = 1)
        insert(review, fresh, known)
        val store = store()
        val setup = store.startRound("pl", LearningRoundSelection.TEN, ignoreCooldown = false)
        var preview = setup.preview
        val first = database.dictionaryEntries().get(preview.currentID!!)!!
        preview = store.applyPreview(first, preview, preview.currentPresentationID, LearningPreviewAction.START_LEARNING)!!
        val second = database.dictionaryEntries().get(preview.currentID!!)!!
        preview = store.applyPreview(second, preview, preview.currentPresentationID, LearningPreviewAction.MARK_AS_KNOWN)!!
        assertTrue(preview.isComplete)
        assertEquals(LearningLevel.LEARNT, database.dictionaryEntries().get(second.id)!!.learningLevel)
        assertEquals(LearningLevel.NEW, database.dictionaryEntries().get(first.id)!!.learningLevel)
        assertEquals(1, history.all().count { it.origin == "preview" && it.entryID == second.id })

        val round = setup.round(preview)
        assertEquals(listOf(review.id, first.id), round.selectedIDs)
        assertEquals(setup.initialLevels, round.initialLevels)
        assertEquals("pl", round.sourceLanguage)
    }

    @Test
    fun answerWritesTheLevelAndTheActivityEventTogetherAndClearsTheListeningMiss() = runBlocking {
        val first = entry("first", level = 2)
        val second = entry("second", level = 3)
        insert(first, second)
        var preferences = PreferenceSnapshot.of(settings.store)
        ListeningMisses.add(first.id, preferences)
        preferences.commit(settings.store)
        val store = store()
        val setup = store.startRound("pl", LearningRoundSelection.TEN, ignoreCooldown = false)
        val round = setup.round(setup.preview)
        val current = database.dictionaryEntries().get(round.currentID!!)!!

        assertNull(store.answer(current, round, UUID.randomUUID(), right = true))
        val outcome = store.answer(current, round, round.currentPresentationID, right = true)!!
        val saved = database.dictionaryEntries().get(current.id)!!
        assertEquals(current.learningLevel + 1, saved.learningLevel)
        assertEquals(now, saved.levelChangedAt)
        assertEquals(saved.learningLevel, outcome.entry.learningLevel)
        val events = history.all()
        assertEquals(1, events.size)
        assertEquals(ActivityRecord.KIND_LEVEL, events[0].kind)
        assertEquals(current.learningLevel, events[0].fromLevel)
        assertEquals(saved.learningLevel, events[0].toLevel)
        assertEquals("practice", events[0].origin)
        assertEquals(now, events[0].date)
        preferences = PreferenceSnapshot.of(settings.store)
        assertFalse(current.id in ListeningMisses.ids(preferences))
        assertEquals(outcome.round, store.unfinishedRound("pl"))
        assertEquals(1, outcome.round.rightAttemptCount)
        assertEquals(now.plusMillis(LearningSessionStore.UNDO_WINDOW_MILLIS), outcome.undo.expiresAt)
    }

    @Test
    fun unfinishedRoundResumesInAFreshStoreAndClearsOnCompletion() = runBlocking {
        val first = entry("first", level = 2)
        val second = entry("second", level = 2)
        insert(first, second)
        val store = store()
        val setup = store.startRound("pl", LearningRoundSelection.TEN, ignoreCooldown = false)
        val round = setup.round(setup.preview)
        val current = database.dictionaryEntries().get(round.currentID!!)!!
        val outcome = store.answer(current, round, round.currentPresentationID, right = false)!!

        val restarted = store(seed = 7)
        assertEquals(outcome.round, restarted.unfinishedRound("pl"))
        val launched = restarted.launch("pl", LearningLaunch.Resume)
        assertEquals(LaunchOutcome.Resumed(outcome.round), launched)

        var resumed = outcome.round
        while (!resumed.isComplete) {
            val entry = database.dictionaryEntries().get(resumed.currentID!!)!!
            resumed = restarted.answer(entry, resumed, resumed.currentPresentationID, right = true)!!.round
        }
        assertNull(restarted.unfinishedRound("pl"))
        assertEquals(LaunchOutcome.Empty(null), store(seed = 3).launch("pl", LearningLaunch.Resume))
    }

    @Test
    fun newLaunchClearsTheCheckpointBackfillsDatesAndReportsTheNextWait() = runBlocking {
        val ready = entry("ready", level = 3)
        val dateless = entry("dateless", level = 2, changed = null)
        insert(ready, dateless)
        val store = store()
        val setup = store.startRound("pl", LearningRoundSelection.TEN, ignoreCooldown = false)
        val round = setup.round(setup.preview)
        assertEquals(listOf(ready.id), round.selectedIDs)
        store.answer(ready, round, round.currentPresentationID, right = false)
        assertNotNull(store.unfinishedRound("pl"))

        val launched = store.launch("pl", LearningLaunch.New(LearningRoundSelection.FIVE, includeResting = true))
        assertTrue(launched is LaunchOutcome.Started)
        assertEquals(setOf(ready.id, dateless.id), (launched as LaunchOutcome.Started).setup.directIDs.toSet())
        assertNull(store.unfinishedRound("pl"))
        assertEquals(now, database.dictionaryEntries().get(dateless.id)!!.levelChangedAt)
        assertEquals(NextReview.In(LEVEL_TWO_COOLDOWN_SECONDS), store.nextReview("pl"))
        assertEquals(
            LaunchOutcome.Empty(null),
            store.launch("pl", LearningLaunch.New(LearningRoundSelection.FIVE, includeResting = false)),
        )
    }

    @Test
    fun undoRestoresTheLevelMarksTheEventRevertedAndExpiresAfterThreeSeconds() = runBlocking {
        val first = entry("first", level = 2)
        val second = entry("second", level = 2)
        insert(first, second)
        val store = store()
        val setup = store.startRound("pl", LearningRoundSelection.TEN, ignoreCooldown = false)
        val round = setup.round(setup.preview)
        val current = database.dictionaryEntries().get(round.currentID!!)!!
        val outcome = store.answer(current, round, round.currentPresentationID, right = true)!!

        clock = now.plusMillis(LearningSessionStore.UNDO_WINDOW_MILLIS - 1)
        val restored = store.undo(outcome.undo, outcome.round)!!
        assertEquals(round.selectedIDs, restored.selectedIDs)
        assertEquals(round.pendingIDs, restored.pendingIDs)
        assertEquals(0, restored.rightAttemptCount)
        val reverted = database.dictionaryEntries().get(current.id)!!
        assertEquals(2, reverted.learningLevel)
        assertEquals(current.levelChangedAt, reverted.levelChangedAt)
        assertTrue(history.all().single().reverted)
        assertNull(store.unfinishedRound("pl"))

        val again = store.answer(reverted, restored, restored.currentPresentationID, right = false)!!
        clock = now.plusMillis(LearningSessionStore.UNDO_WINDOW_MILLIS * 2)
        assertNull(store.undo(again.undo, again.round))
        assertEquals(1, database.dictionaryEntries().get(current.id)!!.learningLevel)
        assertEquals(again.round, store.unfinishedRound("pl"))
    }

    /** Room keeps epoch milliseconds: an answer stamped at a finer instant must still undo against the stored row. */
    @Test
    fun undoWorksWhenTheClockIsFinerThanTheMillisecondsRoomStores() = runBlocking {
        insert(entry("first", level = 2), entry("second", level = 2))
        val store = store()
        clock = now.plusNanos(123_456)
        val setup = store.startRound("pl", LearningRoundSelection.TEN, ignoreCooldown = false)
        val round = setup.round(setup.preview)
        val current = database.dictionaryEntries().get(round.currentID!!)!!
        val outcome = store.answer(current, round, round.currentPresentationID, right = true)!!
        assertEquals(now, outcome.entry.levelChangedAt)
        assertEquals(now, outcome.undo.savedLevelChangedAt)

        clock = now.plusMillis(1).plusNanos(999_999)
        assertNotNull(store.undo(outcome.undo, outcome.round))
        val reverted = database.dictionaryEntries().get(current.id)!!
        assertEquals(2, reverted.learningLevel)
        assertEquals(current.levelChangedAt, reverted.levelChangedAt)
        assertTrue(history.all().single().reverted)
    }

    private companion object {
        const val LEVEL_TWO_COOLDOWN_SECONDS = 72.0 * 3600
    }
}
