package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import com.rubleuskia.foreignlanguagelearner.data.settings.OnboardingSettings
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.FakeOnboardingController
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingStep
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/** A two-card round on the screen: swipe right, undo, swipe left, finish (`LearningUXTests.swift`). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class LearningSessionScreenTest {
    @get:Rule val compose = createComposeRule()

    private var now = Instant.parse("2026-10-28T12:00:00Z")
    private lateinit var services: PracticeTestServices

    /** The practice tip is already dismissed; the first test resets it to see the tip once. */
    private val onboarding =
        FakeOnboardingController(OnboardingSettings(completed = setOf(OnboardingStep.PRACTICE.key)))

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        services = PracticeTestServices(createTempFolder(), now = { now })
        services.insert(
            services.phrase("dzień dobry", "добрый день"),
            services.phrase("do widzenia", "до свидания", level = 3),
        )
    }

    @After
    fun tearDown() {
        services.close()
        Dispatchers.resetMain()
    }

    private fun createTempFolder() = kotlin.io.path.createTempDirectory("practice").toFile()

    private fun show(viewModel: LearningSessionViewModel, close: () -> Unit = {}, editAudio: () -> Unit = {}) {
        val actions = LearningSessionActions(
            setSelection = viewModel::setSelection,
            setIncludeResting = viewModel::setIncludeResting,
            start = viewModel::start,
            resume = viewModel::resume,
            reveal = viewModel::reveal,
            toggleRevealed = viewModel::toggleRevealed,
            answer = viewModel::answer,
            commitAnswer = viewModel::commitAnswer,
            recordAnswer = viewModel::recordAnswer,
            undo = viewModel::undo,
            previewAction = viewModel::previewAction,
            startMore = viewModel::startMore,
            requestLeave = viewModel::requestLeave,
            cancelLeave = viewModel::cancelLeave,
            clearError = viewModel::clearError,
            toggleAudio = viewModel::toggleAudio,
            editAudio = editAudio,
            close = close,
        )
        compose.setContent {
            ForeignLanguageLearnerTheme {
                val state by viewModel.state.collectAsState()
                LearningSessionContent(state, actions, onboarding)
            }
        }
    }

    private fun awaitTag(tag: String) {
        compose.waitUntil(TIMEOUT_MILLIS) { compose.onAllNodesWithTagCount(tag) > 0 }
        compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun awaitGone(tag: String) = compose.waitUntil(TIMEOUT_MILLIS) { compose.onAllNodesWithTagCount(tag) == 0 }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(tag: String): Int =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size

    @Test
    fun swipesAnswerTheCardsAndUndoTakesTheLastOneBack() {
        val viewModel = LearningSessionViewModel(services, RecordingPracticeAudio(), null, now = { now })
        onboarding.reset()
        show(viewModel)

        // "Practise your phrases" sits under the heading once the language has phrases (`RoundStartSheet.swift`).
        awaitTag("onboarding.practice")
        compose.onNodeWithTag("onboarding.got-it").performClick()
        awaitGone("onboarding.practice")
        awaitTag("learn.start")
        compose.onNodeWithTag("practice.ready-count").assertTextContains("2 ready", substring = true)
        compose.onNodeWithTag("learn.start").performClick()

        awaitTag("learn.check")
        compose.onNodeWithTag("learn.completed").assertTextEquals("0 of 2")
        compose.onNodeWithTag("learn.check").performClick()
        awaitTag("learn.right")
        awaitTag("learn.swipe-hint")
        compose.onNodeWithTag("learn.original").assertIsDisplayed()

        compose.onNodeWithTag("learn.card").performTouchInput { swipeRight() }
        awaitTag("learn.answer-status")
        compose.onNodeWithTag("learn.answer-status").assertTextContains("Right", substring = true)
        compose.onNodeWithTag("learn.completed").assertTextEquals("1 of 2")

        compose.onNodeWithTag("learn.undo").performClick()
        awaitGone("learn.answer-status")
        compose.onNodeWithTag("learn.completed").assertTextEquals("0 of 2")
        // Undo brings the same card back already revealed, as the answer left it.
        awaitTag("learn.wrong")
        compose.onNodeWithTag("learn.card").performTouchInput { swipeLeft() }
        awaitTag("learn.answer-status")
        compose.onNodeWithTag("learn.answer-status").assertTextContains("Wrong", substring = true)
        compose.onNodeWithTag("learn.completed").assertTextEquals("0 of 2")

        now = now.plusSeconds(4)
        repeat(2) {
            awaitTag("learn.check")
            compose.onNodeWithTag("learn.check").performClick()
            awaitTag("learn.right")
            compose.onNodeWithTag("learn.right").performClick()
            compose.waitForIdle()
        }
        awaitTag("learn.completion.summary")
        compose.onNodeWithTag("learn.completion.summary").assertTextEquals("1 of 2 remembered on the first try")
        compose.onNodeWithTag("learn.finish").assertIsDisplayed()
    }

    /** R2-AND2-02: "Wrong" pressed while the card swiped to the right flies away changes nothing. */
    @Test
    fun aButtonPressedWhileTheSwipedCardLeavesDoesNotChangeTheAnswer() {
        startRound()
        awaitTag("learn.check")
        compose.onNodeWithTag("learn.check").performClick()
        awaitTag("learn.wrong")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("learn.card").performTouchInput { swipeRight() }
        compose.mainClock.advanceTimeBy(SWIPE_FLIGHT_MILLIS)
        compose.onNodeWithTag("learn.wrong").performTouchInput { click() }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.autoAdvance = true
        awaitTag("learn.answer-status")
        compose.onNodeWithTag("learn.answer-status").assertTextContains("Right", substring = true)
        compose.onNodeWithTag("learn.completed").assertTextEquals("1 of 2")
        awaitTag("learn.check")
    }

    /** R2-AND2-06: "Done" stands where "Right" was, and the second tap of a double tap must not press it. */
    @Test
    fun aDoubleTapOnTheLastCardDoesNotCloseTheSummary() {
        var closed = 0
        startRound(close = { closed += 1 })
        repeat(2) { index ->
            awaitTag("learn.check")
            compose.onNodeWithTag("learn.check").performClick()
            awaitTag("learn.right")
            if (index == 1) compose.mainClock.autoAdvance = false
            compose.onNodeWithTag("learn.right").performTouchInput { click() }
        }
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (compose.onAllNodesWithTagCount("learn.finish") == 0) {
            check(System.currentTimeMillis() < deadline) { "No summary" }
            compose.mainClock.advanceTimeByFrame()
            Thread.sleep(FRAME_SLEEP_MILLIS)
        }
        compose.onNodeWithTag("learn.finish").performTouchInput { click() }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0, closed)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("learn.finish").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(1, closed)
    }

    private fun startRound(close: () -> Unit = {}) {
        show(LearningSessionViewModel(services, RecordingPracticeAudio(), null, now = { now }), close = close)
        awaitTag("learn.start")
        compose.onNodeWithTag("learn.start").performClick()
    }

    /** `learn.edit-audio` on a revealed card opens the boundary editor after the card's clip stops (PAR-17). */
    @Test
    fun theRevealedCardOffersTheAudioBoundaryEditor() {
        val audio = RecordingPracticeAudio()
        val viewModel = LearningSessionViewModel(services, audio, null, now = { now })
        var edits = 0
        show(viewModel) {
            viewModel.stopAudio()
            edits += 1
        }
        awaitTag("learn.start")
        compose.onNodeWithTag("learn.start").performClick()
        awaitTag("learn.check")
        compose.onAllNodesWithTagCount("learn.edit-audio").let { assertEquals(0, it) }
        compose.onNodeWithTag("learn.check").performClick()
        awaitTag("learn.play-audio")
        compose.onNodeWithTag("learn.play-audio").performClick()
        compose.waitUntil(TIMEOUT_MILLIS) { audio.played.size == 1 }
        awaitTag("learn.edit-audio")
        val closedBefore = audio.closed
        compose.onNodeWithTag("learn.edit-audio").performClick()
        compose.waitForIdle()
        assertEquals(1, edits)
        assertEquals(closedBefore + 1, audio.closed)
    }

    @Test
    fun theSystemBackAsksBeforeLeavingARound() {
        val viewModel = LearningSessionViewModel(services, RecordingPracticeAudio(), null, now = { now })
        show(viewModel)
        awaitTag("learn.start")
        compose.onNodeWithTag("learn.start").performClick()
        awaitTag("learn.check")
        viewModel.requestLeave()
        awaitTag("learn.stay")
        compose.onNodeWithTag("learn.stay").performClick()
        awaitGone("learn.stay")
        compose.onNodeWithTag("learn.check").assertIsDisplayed()
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
        const val FRAME_SLEEP_MILLIS = 5L

        /** Inside the 240 ms the card needs to leave. */
        const val SWIPE_FLIGHT_MILLIS = 100L
    }
}
