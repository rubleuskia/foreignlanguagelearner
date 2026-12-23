package com.rubleuskia.foreignlanguagelearner.ui.onboarding

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.rubleuskia.foreignlanguagelearner.data.settings.OnboardingSettings
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A tip opens by itself on a fresh profile, closes for good with "Got it", and stays away once skipped. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class OnboardingTipTest {
    @get:Rule val compose = createComposeRule()

    private fun show(controller: FakeOnboardingController, allowed: Boolean = true) {
        compose.setContent {
            ForeignLanguageLearnerTheme {
                OnboardingTip(
                    OnboardingStep.READING,
                    allowed = allowed,
                    controller = controller,
                )
            }
        }
    }

    @Test
    fun firstLaunchShowsTheTipAndGotItRecordsTheStep() {
        val controller = FakeOnboardingController()
        show(controller)
        compose.onNodeWithTag("onboarding.reading").assertIsDisplayed()
        compose.onNodeWithTag("onboarding.tip").assertIsDisplayed()
        compose.onNodeWithText("Tap a word, tap neighbouring words", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("onboarding.got-it").assertIsDisplayed()
        compose.onNodeWithTag("onboarding.got-it").performClick()
        compose.waitForIdle()
        assertTrue(OnboardingStep.READING.key in controller.completed)
        compose.onNodeWithTag("onboarding.reading").assertDoesNotExist()
        compose.onNodeWithTag("onboarding.got-it").assertDoesNotExist()
    }

    @Test
    fun aCompletedOrSkippedProfileSeesNoTipAndResetBringsItBack() {
        val controller = FakeOnboardingController(
            OnboardingSettings(completed = setOf(OnboardingStep.READING.key)),
        )
        show(controller)
        compose.onNodeWithTag("onboarding.reading").assertDoesNotExist()

        controller.settings.value = OnboardingSettings(skipped = true)
        compose.waitForIdle()
        compose.onNodeWithTag("onboarding.reading").assertDoesNotExist()

        controller.reset()
        compose.waitForIdle()
        compose.onNodeWithTag("onboarding.reading").assertIsDisplayed()
        compose.onNodeWithTag("onboarding.got-it").assertIsDisplayed()
    }

    @Test
    fun skipTutorialEndsEveryTipAndAHostConditionHidesIt() {
        val controller = FakeOnboardingController()
        show(controller)
        compose.onNodeWithTag("onboarding.skip").performClick()
        compose.waitForIdle()
        assertTrue(controller.settings.value?.skipped == true)
        compose.onNodeWithTag("onboarding.reading").assertDoesNotExist()
    }

    @Test
    fun nothingShowsWhileTheHostForbidsItOrTheStoreIsUnknown() {
        show(FakeOnboardingController(), allowed = false)
        compose.onNodeWithTag("onboarding.reading").assertDoesNotExist()
    }

    @Test
    fun anUnknownStoreShowsNothing() {
        show(FakeOnboardingController(initial = null))
        compose.onNodeWithTag("onboarding.reading").assertDoesNotExist()
    }
}
