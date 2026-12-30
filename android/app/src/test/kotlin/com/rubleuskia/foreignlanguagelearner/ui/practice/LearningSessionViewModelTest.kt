package com.rubleuskia.foreignlanguagelearner.ui.practice

import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewAction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundSelection
import com.rubleuskia.foreignlanguagelearner.data.learning.LearningLaunch
import com.rubleuskia.foreignlanguagelearner.data.learning.NextReview
import com.rubleuskia.foreignlanguagelearner.ui.common.WordExplanationState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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
import java.time.Instant

/** The session view model over an in-memory profile: start, preview, answers, undo, completion, resume. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LearningSessionViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private val start = Instant.parse("2026-10-28T12:00:00Z")
    private var now = start
    private lateinit var services: PracticeTestServices
    private lateinit var audio: RecordingPracticeAudio

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        services = PracticeTestServices(folder.root, now = { now })
        audio = RecordingPracticeAudio()
    }

    @After
    fun tearDown() {
        services.close()
        Dispatchers.resetMain()
    }

    private fun viewModel(launch: LearningLaunch? = null) = LearningSessionViewModel(
        services,
        audio,
        launch,
        now = { now },
    )

    private suspend fun LearningSessionViewModel.await(what: String = "state", predicate: (LearningSessionUiState) -> Boolean) =
        withTimeout(TIMEOUT_MILLIS) { state.first(predicate) }.also { check(predicate(it)) { what } }

    @Test
    fun startSheetCountsTheDueAndRestingPhrasesAndStartsARound() = runBlocking {
        services.insert(
            services.phrase("dzień dobry", "добрый день"),
            services.phrase("do widzenia", "до свидания", level = 3),
            services.phrase("proszę", "пожалуйста", changed = now),
        )
        val viewModel = viewModel()
        val sheet = viewModel.await { (it.phase as? LearningPhase.Start)?.summary != null }
        val summary = (sheet.phase as LearningPhase.Start).summary!!
        assertEquals(2, summary.readyCount)
        assertEquals(1, summary.restingCount)
        assertEquals(2, summary.roundCount)

        viewModel.setIncludeResting(true)
        viewModel.await { (it.phase as? LearningPhase.Start)?.summary?.roundCount == 3 }
        viewModel.setSelection(LearningRoundSelection.FIVE)
        viewModel.start()
        val round = viewModel.await { it.phase is LearningPhase.Round }
        assertEquals(3, round.round!!.totalSelectedCount)
        assertNotNull(round.current)
        assertFalse(round.revealed)
        assertTrue(round.interceptsBack)
    }

    /** R4-IOS1-04: the alert has the reason in the interface language, not the text of SQLite. */
    @Test
    fun anAnswerThatCouldNotBeSavedSaysWhyInTheInterfaceLanguage() = runBlocking {
        services.insert(services.phrase("dzień dobry", "добрый день"), services.phrase("do widzenia", "до свидания"))
        val viewModel = viewModel()
        viewModel.await { (it.phase as? LearningPhase.Start)?.summary != null }
        viewModel.start()
        viewModel.await { it.phase is LearningPhase.Round }
        viewModel.reveal()
        viewModel.await { it.revealed }
        services.database.openHelper.writableDatabase.execSQL("DROP TABLE user_activity_events")
        viewModel.answer(true)
        val error = viewModel.await { it.error != null }.error!!
        assertEquals("Something went wrong. Please try again. (%@)", error.key)
        assertEquals(listOf("SQLiteException"), error.arguments)
    }

    /** LIVE-07 */
    @Test
    fun aWordOfTheCardIsExplained() = runBlocking {
        val explanation = WordExplanation("Часть суток", "Приветствие", emptyList())
        services.close()
        services = PracticeTestServices(folder.newFolder(), now = { now }, words = { explanation })
        val phrase = services.phrase("dzień dobry", "добрый день")
        services.insert(phrase.copy(contextTranslationText = "dzień — dzień — день\ndobry — dobry — добрый"))
        val viewModel = viewModel()
        viewModel.await { (it.phase as? LearningPhase.Start)?.summary != null }
        viewModel.start()
        val rows = viewModel.await { it.phase is LearningPhase.Round }.wordRows
        assertEquals(listOf("dzień", "dobry"), rows.map { it.sourceWord })
        viewModel.words.toggle(rows[1])
        val words = viewModel.await { it.words.opened != null && it.words[rows[1]] is WordExplanationState.Ready }.words
        assertTrue(words.isOpen(rows[1]))
        assertEquals(WordExplanationState.Ready(explanation), words[rows[1]])
    }

    @Test
    fun newPhrasesArePreviewedBeforeTheRound() = runBlocking {
        services.insert(services.phrase("nowy", "новый", level = 1), services.phrase("stary", "старый", level = 2))
        val viewModel = viewModel()
        viewModel.await { (it.phase as? LearningPhase.Start)?.summary != null }
        viewModel.start()
        val preview = viewModel.await { it.phase is LearningPhase.Preview }
        assertEquals("nowy", preview.current!!.text)
        viewModel.previewAction(LearningPreviewAction.START_LEARNING)
        val round = viewModel.await { it.phase is LearningPhase.Round }
        assertEquals(2, round.round!!.totalSelectedCount)
        assertEquals("stary", round.current!!.text)
    }

    @Test
    fun answersAdvanceTheRoundUndoRestoresItAndCompletionSummarisesIt() = runBlocking {
        val first = services.phrase("dzień dobry", "добрый день", level = 2)
        val second = services.phrase("do widzenia", "до свидания", level = 3)
        services.insert(first, second)
        val viewModel = viewModel()
        viewModel.await { (it.phase as? LearningPhase.Start)?.summary != null }
        viewModel.start()
        val opened = viewModel.await { it.phase is LearningPhase.Round }
        val firstShown = opened.current!!

        viewModel.answer(true)
        assertEquals(opened.revealed, false)
        viewModel.reveal()
        assertTrue(viewModel.await { it.revealed }.revealed)
        viewModel.answer(true)
        val afterRight = viewModel.await { it.pendingUndo != null }
        assertEquals(firstShown.learningLevel + 1, afterRight.pendingUndo!!.savedLevel)
        assertTrue(afterRight.pendingUndo!!.right)
        assertEquals(1, afterRight.round!!.rightAttemptCount)
        assertFalse(afterRight.revealed)

        viewModel.undo()
        // The round is back at once, the level of the phrase with the next answer of the database.
        val restored = viewModel.await("the level is back") {
            it.pendingUndo == null && it.current?.learningLevel == firstShown.learningLevel
        }
        assertEquals(0, restored.round!!.rightAttemptCount)
        assertEquals(firstShown.id, restored.current!!.id)

        now = now.plusSeconds(90)
        viewModel.reveal()
        viewModel.answer(false)
        val afterWrong = viewModel.await { it.pendingUndo?.right == false }
        assertEquals(firstShown.learningLevel - 1, afterWrong.pendingUndo!!.savedLevel)
        assertEquals(2, afterWrong.round!!.pendingIDs.size)

        var state = afterWrong
        var guard = 0
        while (state.phase is LearningPhase.Round && guard++ < 6) {
            viewModel.reveal()
            viewModel.await { it.revealed }
            viewModel.answer(true)
            state = viewModel.await { !it.revealed }
        }
        val complete = viewModel.await { it.phase is LearningPhase.Complete }
        val summary = complete.completion!!
        assertEquals(2, summary.total)
        assertEquals(1, summary.firstTry)
        assertEquals(1, summary.again.size)
        assertEquals(first.id, summary.again.single().entry.id)
        assertEquals(1, summary.progressed.size)
        assertEquals(second.id, summary.progressed.single().entry.id)
        assertEquals(2, summary.minutes)
        assertTrue(summary.nextReview is NextReview.In)
        assertFalse(complete.interceptsBack)
        assertNull(services.learning.unfinishedRound("pl"))
        // One wrong and two right answers; the undone one is reverted and the last card is not answered twice.
        assertEquals(3, services.history.all().count { !it.reverted })
    }

    /** R2-AND2-02: a swiped card has its answer from the moment it leaves; a button pressed meanwhile adds nothing. */
    @Test
    fun theFirstAnswerIsFinalWhileTheSwipedCardFliesAway() = runBlocking {
        services.insert(services.phrase("jeden", "один"), services.phrase("dwa", "два"))
        val viewModel = viewModel()
        viewModel.await { (it.phase as? LearningPhase.Start)?.summary != null }
        viewModel.start()
        val shown = viewModel.await { it.phase is LearningPhase.Round }
        assertFalse("A hidden card takes no answer", viewModel.commitAnswer(true))
        viewModel.reveal()
        viewModel.await { it.revealed }

        assertTrue(viewModel.commitAnswer(true))
        viewModel.answer(false)
        assertFalse(viewModel.commitAnswer(false))
        viewModel.toggleRevealed()
        assertTrue("The leaving card is not turned over", viewModel.await { true }.revealed)
        assertNull(viewModel.await { true }.pendingUndo)
        viewModel.recordAnswer()
        viewModel.recordAnswer()
        viewModel.answer(false)
        val answered = viewModel.await { it.pendingUndo != null }
        assertTrue(answered.pendingUndo!!.right)
        assertEquals(1, services.history.all().size)
        assertEquals(1, answered.round!!.rightAttemptCount)
        assertFalse(answered.current!!.id == shown.current!!.id)

        viewModel.undo()
        val restored = viewModel.await { it.pendingUndo == null }
        assertEquals(shown.current!!.id, restored.current!!.id)
        viewModel.answer(false)
        assertFalse(viewModel.await { it.pendingUndo != null }.pendingUndo!!.right)
    }

    @Test
    fun undoWhileTheNextCardFliesAwayKeepsThatCardInTheRound() = runBlocking {
        services.insert(services.phrase("jeden", "один"), services.phrase("dwa", "два"))
        val viewModel = viewModel()
        viewModel.await { (it.phase as? LearningPhase.Start)?.summary != null }
        viewModel.start()
        val first = viewModel.await { it.phase is LearningPhase.Round }.current!!
        viewModel.reveal()
        viewModel.await { it.revealed }
        viewModel.answer(true)
        viewModel.await { it.pendingUndo != null && it.current?.id != first.id }
        viewModel.reveal()
        viewModel.await { it.revealed }
        assertTrue(viewModel.commitAnswer(false))
        viewModel.undo()
        viewModel.recordAnswer()
        val restored = viewModel.await { it.pendingUndo == null && it.current?.id == first.id }
        assertEquals(2, restored.round!!.pendingIDs.size)
        assertEquals(0, services.history.all().count { !it.reverted })
    }

    @Test
    fun resumeContinuesTheCheckpointAndTheUndoWindowCloses() = runBlocking {
        services.insert(services.phrase("jeden", "один"), services.phrase("dwa", "два"))
        val firstRun = viewModel()
        firstRun.await { (it.phase as? LearningPhase.Start)?.summary != null }
        firstRun.start()
        firstRun.await { it.phase is LearningPhase.Round }
        firstRun.reveal()
        firstRun.answer(true)
        val answered = firstRun.await { it.pendingUndo != null }

        now = now.plusSeconds(5)
        val resumed = viewModel(LearningLaunch.Resume)
        val state = resumed.await { it.phase is LearningPhase.Round }
        assertEquals(answered.round, state.round)
        assertNull(state.pendingUndo)
        val sheet = viewModel().await { (it.phase as? LearningPhase.Start)?.summary != null }
        assertNotNull((sheet.phase as LearningPhase.Start).summary!!.unfinished)
    }

    /** R3-AND2-05: the round goes on without a phrase deleted meanwhile, also when it had the only answer. */
    @Test
    fun resumeGoesOnWithoutADeletedPhrase() = runBlocking {
        services.insert(services.phrase("jeden", "один"), services.phrase("dwa", "два"), services.phrase("trzy", "три"))
        val firstRun = viewModel()
        firstRun.await { (it.phase as? LearningPhase.Start)?.summary != null }
        firstRun.start()
        val answered = firstRun.await { it.phase is LearningPhase.Round }.current!!
        assertFalse(firstRun.state.value.canContinueLater)
        firstRun.reveal()
        firstRun.answer(true)
        assertTrue(firstRun.await { it.pendingUndo != null }.canContinueLater)

        services.database.dictionaryEntries().deleteById(answered.id)
        val resumed = viewModel(LearningLaunch.Resume).await { it.phase is LearningPhase.Round }
        assertEquals(2, resumed.round!!.totalSelectedCount)
        assertEquals(0, resumed.round!!.rightAttemptCount)
        assertTrue("The dictionary still offers it", resumed.canContinueLater)
        assertNotNull(services.learning.unfinishedRound("pl"))
    }

    @Test
    fun theSwipeHintShowsOnTheFirstRevealsOnly() = runBlocking {
        services.insert(services.phrase("raz", "раз"), services.phrase("dwa", "два"))
        val viewModel = viewModel()
        viewModel.await { (it.phase as? LearningPhase.Start)?.summary != null }
        viewModel.start()
        viewModel.await { it.phase is LearningPhase.Round }
        viewModel.reveal()
        assertTrue(viewModel.await { it.showsSwipeHint }.showsSwipeHint)
        assertEquals(1, services.practiceSettings.swipeHintShownCount.first())
        viewModel.toggleRevealed()
        assertFalse(viewModel.await { !it.revealed }.showsSwipeHint)
        viewModel.reveal()
        assertTrue(viewModel.await { it.showsSwipeHint }.showsSwipeHint)
        assertEquals(1, services.practiceSettings.swipeHintShownCount.first())
    }

    @Test
    fun leavingAsksFirstAndAnEmptyPoolShowsTheRecoveryMessage() = runBlocking {
        val viewModel = viewModel()
        val sheet = viewModel.await { (it.phase as? LearningPhase.Start)?.summary != null }
        assertFalse((sheet.phase as LearningPhase.Start).summary!!.hasEntries)
        viewModel.start()
        assertTrue(viewModel.await { it.phase is LearningPhase.Empty }.phase is LearningPhase.Empty)
        viewModel.requestLeave()
        assertTrue(viewModel.await { it.confirmLeave }.confirmLeave)
        viewModel.cancelLeave()
        assertFalse(viewModel.await { !it.confirmLeave }.confirmLeave)
    }

    private companion object {
        const val TIMEOUT_MILLIS = 5_000L
    }
}
