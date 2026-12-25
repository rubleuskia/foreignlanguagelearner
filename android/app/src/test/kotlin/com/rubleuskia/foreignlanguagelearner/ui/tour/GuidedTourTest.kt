package com.rubleuskia.foreignlanguagelearner.ui.tour

import com.rubleuskia.foreignlanguagelearner.data.settings.OnboardingSettings
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.FakeOnboardingController
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingStep
import com.rubleuskia.foreignlanguagelearner.ui.tour.GuidedTour.Stage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The port of `GuidedTourTests.swift`, plus the group, back and absent-control rules of `GuidedTour.swift`. */
@OptIn(ExperimentalCoroutinesApi::class)
class GuidedTourTest {
    private fun TestScope.tour(store: FakeOnboardingController = FakeOnboardingController()) =
        GuidedTour(store, backgroundScope)

    private fun TestScope.settle() = advanceTimeBy(GuidedTour.STEP_DELAY_MILLIS + 300)

    /**
     * Done on the last step must finish the stage before the learner's next tap: the selection stage starts
     * only when the reader stage is already recorded as completed.
     */
    @Test
    fun doneOnTheLastStepCompletesTheStageAtOnce() = runTest {
        val store = FakeOnboardingController()
        val tour = tour(store)
        listOf(TourStep.PLAY, TourStep.POSITION, TourStep.TEXT).forEach { tour.register(it, visible = true) }
        tour.start(Stage.READER)
        assertEquals(Stage.READER, tour.stage)
        assertNull("the first step waits for the controls to register", tour.current)
        settle()
        assertEquals(TourStep.PLAY, tour.current)
        tour.next()
        settle()
        assertEquals(TourStep.POSITION, tour.current)
        tour.next()
        settle()
        assertEquals(TourStep.TEXT, tour.current)
        assertEquals(GuidedTour.Position(3, 3), tour.position)
        tour.next()
        assertTrue("finished synchronously, without the step delay", tour.isCompleted(Stage.READER))
        assertNull(tour.stage)
        assertNull(tour.current)
        assertTrue(OnboardingStep.READING.key in store.completed)
        assertTrue(OnboardingStep.SYNCHRONIZATION.key in store.completed)
        assertTrue(Stage.READER.key in store.completed)
        tour.register(TourStep.ADD, visible = true)
        tour.start(Stage.SELECTION)
        assertEquals("the next stage can start right after Done", Stage.SELECTION, tour.stage)
        tour.cancel()
    }

    @Test
    fun skipAndCompletedStagesDoNotStartAgain() = runTest {
        val store = FakeOnboardingController()
        val tour = tour(store)
        tour.register(TourStep.PLAY, visible = true)
        tour.start(Stage.READER)
        tour.skipAll()
        assertNull(tour.stage)
        assertFalse(tour.isAllowed)
        assertTrue(store.settings.value?.skipped == true)
        tour.start(Stage.SELECTION)
        assertNull(tour.stage)

        val completed = FakeOnboardingController(OnboardingSettings(completed = setOf(Stage.READER.key)))
        val again = tour(completed)
        again.register(TourStep.PLAY, visible = true)
        again.start(Stage.READER)
        assertNull("a completed stage is not shown again", again.stage)
    }

    @Test
    fun absentControlsAreSkippedAndCountedOut() = runTest {
        val tour = tour()
        // No chapter button (one track), no "Listen" without phrase audio.
        listOf(TourStep.PLAY, TourStep.SPEED, TourStep.DISPLAY, TourStep.TEXT).forEach { tour.register(it, true) }
        tour.start(Stage.READER)
        settle()
        assertEquals(TourStep.PLAY, tour.current)
        assertEquals(GuidedTour.Position(1, 4), tour.position)
        tour.next()
        settle()
        assertEquals("position and chapters are absent", TourStep.SPEED, tour.current)
        tour.next()
        settle()
        assertEquals(TourStep.DISPLAY, tour.current)
        assertEquals(GuidedTour.Position(3, 4), tour.position)
        tour.cancel()
    }

    @Test
    fun stepsOfOneGroupChangeWithoutTheDelayAndBackReturnsToThePreviousVisibleStep() = runTest {
        val tour = tour()
        listOf(TourStep.PLAY, TourStep.DISPLAY, TourStep.COMPLETE, TourStep.RESOURCES, TourStep.TEXT)
            .forEach { tour.register(it, visible = true) }
        tour.start(Stage.READER)
        settle()
        assertEquals(TourStep.PLAY, tour.current)
        assertFalse(tour.canGoBack)
        tour.next()
        settle()
        assertEquals(TourStep.DISPLAY, tour.current)
        tour.next()
        assertEquals("same toolbar group: no delay", TourStep.COMPLETE, tour.current)
        tour.next()
        assertEquals(TourStep.RESOURCES, tour.current)
        assertTrue(tour.canGoBack)
        tour.back()
        assertEquals(TourStep.COMPLETE, tour.current)
        tour.back()
        assertEquals(TourStep.DISPLAY, tour.current)
        tour.back()
        assertNull("leaving the group closes the card first", tour.current)
        settle()
        assertEquals(TourStep.PLAY, tour.current)
        tour.cancel()
    }

    /** A slow phone lays the reader out later than the delay: the tour used to end unseen, and for good. */
    @Test
    fun aStageWaitsForControlsThatAppearLaterThanTheDelay() = runTest {
        val store = FakeOnboardingController()
        val tour = tour(store)
        tour.start(Stage.READER)
        repeat(3) { settle() }
        assertEquals(Stage.READER, tour.stage)
        assertFalse(Stage.READER.key in store.completed)
        // The text comes first; the player, which is the first step, a moment later.
        tour.register(TourStep.TEXT, visible = true)
        advanceTimeBy(GuidedTour.STEP_DELAY_MILLIS / 2)
        tour.register(TourStep.PLAY, visible = true)
        settle()
        assertEquals(TourStep.PLAY, tour.current)
        assertEquals(GuidedTour.Position(1, 2), tour.position)
        tour.cancel()
    }

    @Test
    fun anUnknownStoreRefusesToStart() = runTest {
        val unknown = tour(FakeOnboardingController(initial = null))
        unknown.register(TourStep.PLAY, visible = true)
        unknown.start(Stage.READER)
        assertNull("the stored state is not known yet", unknown.stage)
    }

    @Test
    fun tipsSwitchedOffKeepTheTourOff() = runTest {
        val tour = tour(FakeOnboardingController(OnboardingSettings(enabled = false)))
        tour.register(TourStep.PLAY, visible = true)
        tour.start(Stage.READER)
        assertNull(tour.stage)
    }
}
