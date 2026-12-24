package com.rubleuskia.foreignlanguagelearner.ui.tour

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.data.settings.OnboardingSettings
import com.rubleuskia.foreignlanguagelearner.ui.common.anchor
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.FakeOnboardingController
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingStep
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The tour over anchored controls: the overlay walks the registered steps in order, "Done" records the stage and
 * the reading tips, and the selection stage follows the first selection.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class ReaderTourHostTest {
    @get:Rule val compose = createComposeRule()

    private var hasSelection by mutableStateOf(false)
    private var controlsShown by mutableStateOf(true)

    private fun show(controller: FakeOnboardingController, tutorial: Boolean = true) {
        compose.setContent {
            ForeignLanguageLearnerTheme {
                ReaderTourHost(
                    isTutorialBook = tutorial,
                    hasSelection = hasSelection,
                    controller = controller,
                ) {
                    Column {
                        if (controlsShown) {
                            Box(Modifier.size(80.dp).anchor("reader.player.transport").testTag("transport"))
                            Box(Modifier.size(80.dp).anchor("reader.options"))
                            Box(Modifier.size(80.dp).anchor("reader.actions"))
                            Box(Modifier.size(200.dp).anchor("reader.text"))
                        }
                        if (hasSelection) {
                            Box(Modifier.size(40.dp).anchor("reader.selection.add"))
                            Box(Modifier.size(40.dp).anchor("reader.selection.close"))
                        }
                    }
                }
            }
        }
    }

    private fun awaitCard(step: TourStep) {
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodes(hasTestTag("tour.${step.rawValue}")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun theReaderStageWalksTheRegisteredControlsAndDoneRecordsTheStage() {
        val controller = FakeOnboardingController()
        show(controller)
        awaitCard(TourStep.PLAY)
        compose.onNodeWithTag("tour.step-count").assertTextEquals("Step 1 of 5")
        compose.onNodeWithTag("tour.back").assertDoesNotExist()
        compose.onNodeWithTag("tour.next").performClick()
        awaitCard(TourStep.DISPLAY)
        compose.onNodeWithTag("tour.step-count").assertTextEquals("Step 2 of 5")
        compose.onNodeWithTag("tour.next").performClick()
        awaitCard(TourStep.COMPLETE)
        compose.onNodeWithTag("tour.back").assertIsDisplayed()
        compose.onNodeWithTag("tour.next").performClick()
        awaitCard(TourStep.RESOURCES)
        compose.onNodeWithTag("tour.next").performClick()
        awaitCard(TourStep.TEXT)
        compose.onNodeWithTag("tour.step-count").assertTextEquals("Step 5 of 5")
        compose.onNodeWithTag("tour.next").performClick()
        compose.waitUntil(TIMEOUT) { compose.onAllNodes(hasTestTag("tour.scrim")).fetchSemanticsNodes().isEmpty() }
        assertTrue(GuidedTour.Stage.READER.key in controller.completed)
        assertTrue(OnboardingStep.READING.key in controller.completed)
        assertTrue(OnboardingStep.SYNCHRONIZATION.key in controller.completed)
        assertFalse(GuidedTour.Stage.SELECTION.key in controller.completed)

        // The selection stage follows the first tapped word and ends with the selection.
        hasSelection = true
        awaitCard(TourStep.ADD)
        compose.onNodeWithTag("tour.step-count").assertTextEquals("Step 1 of 2")
        hasSelection = false
        compose.waitUntil(TIMEOUT) { compose.onAllNodes(hasTestTag("tour.scrim")).fetchSemanticsNodes().isEmpty() }
        assertFalse(GuidedTour.Stage.SELECTION.key in controller.completed)
    }

    /** The first layout of the reader took longer than the delay before the first step. */
    @Test
    fun aReaderLaidOutLateStillShowsTheTourFromItsFirstStep() {
        compose.mainClock.autoAdvance = false
        controlsShown = false
        val controller = FakeOnboardingController()
        show(controller)
        compose.mainClock.advanceTimeBy(3 * GuidedTour.STEP_DELAY_MILLIS)
        assertFalse(GuidedTour.Stage.READER.key in controller.completed)
        controlsShown = true
        compose.mainClock.autoAdvance = true
        awaitCard(TourStep.PLAY)
        compose.onNodeWithTag("tour.step-count").assertTextEquals("Step 1 of 5")
    }

    @Test
    fun skipTutorialEndsTheTourAndNothingRunsOnAnOrdinaryBook() {
        val controller = FakeOnboardingController()
        show(controller)
        awaitCard(TourStep.PLAY)
        compose.onNodeWithTag("tour.skip").performClick()
        compose.waitUntil(TIMEOUT) { compose.onAllNodes(hasTestTag("tour.scrim")).fetchSemanticsNodes().isEmpty() }
        assertTrue(controller.settings.value?.skipped == true)
    }

    @Test
    fun anOrdinaryBookAndACompletedStageShowNoTour() {
        show(FakeOnboardingController(), tutorial = false)
        compose.waitForIdle()
        compose.onNodeWithTag("tour.scrim").assertDoesNotExist()
    }

    @Test
    fun aCompletedReaderStageIsNotShownAgain() {
        show(FakeOnboardingController(OnboardingSettings(completed = setOf(GuidedTour.Stage.READER.key))))
        compose.waitForIdle()
        compose.onNodeWithTag("tour.scrim").assertDoesNotExist()
    }

    private companion object {
        const val TIMEOUT = 5_000L
    }
}
