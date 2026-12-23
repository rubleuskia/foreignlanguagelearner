package com.rubleuskia.foreignlanguagelearner.ui.onboarding

import com.rubleuskia.foreignlanguagelearner.ui.tour.GuidedTour
import org.junit.Assert.assertEquals
import org.junit.Test

/** The tips keep the iOS order and keys, so a profile moved between platforms shows the same tips. */
class OnboardingStepTest {
    @Test
    fun stepsFollowTheIosOrderAndKeys() {
        assertEquals(
            listOf("reading", "synchronization", "dictionary", "practice"),
            OnboardingStep.entries.map { it.rawValue },
        )
        assertEquals(
            listOf(
                "onboarding.v1.reading",
                "onboarding.v1.synchronization",
                "onboarding.v1.dictionary",
                "onboarding.v1.practice",
            ),
            OnboardingStep.entries.map { it.key },
        )
    }

    @Test
    fun tourStagesUseTheIosKeys() {
        assertEquals("onboarding.tour.reader.v1", GuidedTour.Stage.READER.key)
        assertEquals("onboarding.tour.selection.v1", GuidedTour.Stage.SELECTION.key)
    }
}
