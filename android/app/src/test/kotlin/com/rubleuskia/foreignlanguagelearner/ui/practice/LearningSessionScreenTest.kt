package com.rubleuskia.foreignlanguagelearner.ui.practice

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.settings.OnboardingSettings
import com.rubleuskia.foreignlanguagelearner.ui.assertNoBrokenWords
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.FakeOnboardingController
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingStep
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    private fun show(
        viewModel: LearningSessionViewModel,
        close: () -> Unit = {},
        device: DeviceConfigurationOverride? = null,
        editAudio: () -> Unit = {},
    ) {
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
            val screen = @Composable {
                ForeignLanguageLearnerTheme {
                    val state by viewModel.state.collectAsState()
                    LearningSessionContent(state, actions, onboarding)
                }
            }
            if (device == null) screen() else DeviceConfigurationOverride(device, screen)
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
        advanceUntilShown("learn.finish")
        compose.onNodeWithTag("learn.finish").performTouchInput { click() }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0, closed)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("learn.finish").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(1, closed)
    }

    /** R3-AND2-01: the answers stand where "Check" was, and the second tap of a double tap must not press one. */
    @Test
    fun aDoubleTapOnCheckOpensTheCardWithoutAnswering() {
        startRound()
        awaitTag("learn.check")
        listOf("learn.right", "learn.wrong").forEachIndexed { answered, tag ->
            val center = centerOf("learn.check")
            compose.mainClock.autoAdvance = false
            compose.onRoot().performTouchInput { click(center) }
            advanceUntilShown(tag)
            compose.onNodeWithTag(tag).performTouchInput { click() }
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            awaitTag(tag)
            assertEquals(answered, savedAnswers())
            compose.onNodeWithTag(tag).performTouchInput { click() }
            awaitTag("learn.check")
            assertEquals(answered + 1, savedAnswers())
            now = now.plusSeconds(ANSWER_GAP_SECONDS)
        }
    }

    /** R3-PAR-09b: the first tap reveals the answer, the second one of a double tap must not hide it again. */
    @Test
    fun aDoubleTapOnTheTranslationLeavesTheAnswerOpen() {
        startRound()
        awaitTag("learn.check")
        val above = centerOf("learn.recall-prompt")
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { click(above) }
        advanceUntilShown("learn.original")
        compose.onNodeWithTag("learn.translation").performTouchInput { click() }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        awaitTag("learn.original")
        compose.onNodeWithTag("learn.translation").performTouchInput { click() }
        awaitGone("learn.original")
    }

    /** R3-AND2-10: a round nobody has answered yet leaves nothing to continue. */
    @Test
    fun leavingPromisesToContinueOnlyARoundWithAnswers() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nothingToContinue = context.getString(R.string.android_leave_the_round_without_answers_message)
        val viewModel = LearningSessionViewModel(services, RecordingPracticeAudio(), null, now = { now })
        show(viewModel)
        awaitTag("learn.start")
        compose.onNodeWithTag("learn.start").performClick()
        awaitTag("learn.check")
        viewModel.requestLeave()
        awaitTag("learn.stay")
        compose.onNodeWithText(nothingToContinue).assertIsDisplayed()
        compose.onNodeWithTag("learn.stay").performClick()
        compose.onNodeWithTag("learn.check").performClick()
        awaitTag("learn.right")
        compose.onNodeWithTag("learn.right").performClick()
        awaitTag("learn.answer-status")
        viewModel.requestLeave()
        awaitTag("learn.stay")
        compose.onNodeWithText(context.getString(R.string.android_leave_the_round_message)).assertIsDisplayed()
    }

    /** R3-AND2-09: the shell has already left room for the status bar, so the screen must not leave it once more. */
    @Test
    fun theScreenAddsNoSpaceForTheSystemBars() {
        val bars = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, SYSTEM_BAR, 0, SYSTEM_BAR))
            .build()
        show(
            LearningSessionViewModel(services, RecordingPracticeAudio(), null, now = { now }),
            device = DeviceConfigurationOverride.WindowInsets(bars),
        )
        awaitTag("learn.start")
        compose.onNodeWithTag("learn.start").performClick()
        awaitTag("learn.check")
        val top = compose.onNodeWithTag("learn.completed").fetchSemanticsNode().positionInRoot.y
        assertTrue("The progress is $top below the top", top < SYSTEM_BAR)
    }

    /** R3-AND2-11: "Неверно" and "Аудио" in one piece at the largest font. */
    @Test
    @Config(qualifiers = "ru-w411dp-h891dp", fontScale = 2f)
    fun noWordOfACardIsBrokenAtTheLargestFont() {
        startRound()
        awaitTag("learn.check")
        compose.onNodeWithTag("learn.check").performClick()
        awaitTag("learn.wrong")
        compose.assertNoBrokenWords()
    }

    /** R4-IOS2-03: on a phone on its side the answers lay over a new phrase, which could be marked known unseen. */
    @Test
    @Config(qualifiers = "ru-w891dp-h300dp-land")
    fun onAPhoneOnItsSideTheActionsDoNotCoverTheCard() {
        services.insert(services.phrase("ulica", "улица", level = 1))
        startRound()
        awaitTag("learn.preview-known")
        val phrase = compose.onNodeWithTag("learn.original").getUnclippedBoundsInRoot()
        assertTrue(
            "The phrase ends at ${phrase.bottom}",
            phrase.bottom <= compose.onRoot().getUnclippedBoundsInRoot().bottom,
        )
        for (tag in listOf("learn.preview-known", "learn.preview-learn")) {
            val action = compose.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$tag at $action covers $phrase", action.left >= phrase.right || action.top >= phrase.bottom)
        }
        compose.onNodeWithTag("learn.preview-learn").performClick()
        awaitTag("learn.check")
        compose.onNodeWithTag("learn.check").performClick()
        awaitTag("learn.wrong")
        val original = compose.onNodeWithTag("learn.original").getUnclippedBoundsInRoot()
        val wrong = compose.onNodeWithTag("learn.wrong").assertIsDisplayed().getUnclippedBoundsInRoot()
        val right = compose.onNodeWithTag("learn.right").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("$wrong covers $original", wrong.left >= original.right || wrong.top >= original.bottom)
        assertTrue("$right covers $original", right.left >= original.right || right.top >= original.bottom)
        compose.assertNoBrokenWords()
    }

    private fun savedAnswers(): Int = runBlocking { services.history.all().size }

    private fun centerOf(tag: String): Offset = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.center

    /** Lets the view model and the frames run by hand, so that the time for a second tap does not pass. */
    private fun advanceUntilShown(tag: String) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (compose.onAllNodesWithTagCount(tag) == 0) {
            check(System.currentTimeMillis() < deadline) { "No $tag" }
            compose.mainClock.advanceTimeByFrame()
            Thread.sleep(FRAME_SLEEP_MILLIS)
        }
    }

    private fun startRound(close: () -> Unit = {}) {
        show(LearningSessionViewModel(services, RecordingPracticeAudio(), null, now = { now }), close = close)
        awaitTag("learn.start")
        compose.onNodeWithTag("learn.start").performScrollTo().performClick()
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
        const val ANSWER_GAP_SECONDS = 4L
        const val SYSTEM_BAR = 200

        /** Inside the 240 ms the card needs to leave. */
        const val SWIPE_FLIGHT_MILLIS = 100L
    }
}
