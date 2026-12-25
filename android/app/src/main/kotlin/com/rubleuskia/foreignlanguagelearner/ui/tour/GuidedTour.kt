package com.rubleuskia.foreignlanguagelearner.ui.tour

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rubleuskia.foreignlanguagelearner.data.settings.OnboardingSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The persisted side of the tour: the profile's onboarding settings and the two writes the tour makes. */
interface TourStore {
    /** Null until the stored state is known; the tour does not start before that. */
    val onboarding: OnboardingSettings?

    fun markCompleted(key: String)

    fun skip()
}

/**
 * The first-run tour of the reader (`GuidedTour` on iOS): two stages of highlighted controls, the reader's
 * player and toolbar first, then the selection dock after the first tapped word. It runs on the free built-in
 * book only. Controls register as they appear, so a step whose control is absent (no phrase audio, no
 * sentence) is skipped. The next step is chosen after [stepDelayMillis], as the iOS popovers need; "Done" on
 * the last step completes the stage at once so a word tapped right after already finds it finished.
 */
@Stable
class GuidedTour(
    private val store: TourStore,
    private val scope: CoroutineScope,
    private val stepDelayMillis: Long = STEP_DELAY_MILLIS,
    private val testingAllowed: () -> Boolean = { true },
) {
    enum class Stage(val rawValue: String, val steps: List<TourStep>) {
        READER(
            "reader",
            listOf(
                TourStep.PLAY,
                TourStep.POSITION,
                TourStep.CHAPTERS,
                TourStep.SPEED,
                TourStep.DISPLAY,
                TourStep.COMPLETE,
                TourStep.RESOURCES,
                TourStep.TEXT,
            ),
        ),
        SELECTION(
            "selection",
            listOf(TourStep.ADD, TourStep.EXPLAIN, TourStep.LISTEN, TourStep.SENTENCE, TourStep.COPY, TourStep.CLOSE),
        ),
        ;

        /** `onboarding.tour.<stage>.v1`, the profile key that records the stage as completed. */
        val key: String get() = "${ProfileSettings.ONBOARDING_TOUR_PREFIX}$rawValue.v1"
    }

    /** "Step i of n" over the steps whose controls are present. */
    data class Position(val index: Int, val count: Int) {
        val isLast: Boolean get() = index == count
    }

    var current: TourStep? by mutableStateOf(null)
        private set

    var stage: Stage? by mutableStateOf(null)
        private set

    private val present = mutableStateMapOf<TourStep, Boolean>()

    /** Stages finished in this session: the store answers later than "Done" needs. */
    private val finished = mutableStateMapOf<Stage, Boolean>()
    private var advancing: Job? = null

    val isRunning: Boolean get() = stage != null

    val isAllowed: Boolean
        get() {
            val onboarding = store.onboarding ?: return false
            return onboarding.allowsTips && testingAllowed()
        }

    fun isCompleted(stage: Stage): Boolean = finished[stage] == true || store.onboarding?.isCompleted(stage.key) == true

    /** Visible steps register themselves: a control that is absent is skipped. */
    fun register(step: TourStep, visible: Boolean) {
        if (!visible) {
            present.remove(step)
            return
        }
        val first = present.isEmpty()
        present[step] = true
        // The layout took longer than the delay: the delay counts again, so that the other controls join this one.
        if (first && stage != null && current == null) show(after = null)
    }

    fun start(stage: Stage) {
        if (this.stage != null || !isAllowed || isCompleted(stage)) return
        this.stage = stage
        show(after = null)
    }

    val position: Position?
        get() {
            val stage = stage ?: return null
            val current = current ?: return null
            val steps = stage.steps.filter { it in present || it == current }
            val index = steps.indexOf(current)
            return if (index < 0) null else Position(index + 1, steps.size)
        }

    val canGoBack: Boolean get() = previous != null

    fun next() = show(after = current)

    fun back() {
        val previous = previous ?: return
        transition(to = previous)
    }

    /** Ends the whole tutorial, as "Skip tutorial" does on the single tips. */
    fun skipAll() {
        store.skip()
        finish()
    }

    fun cancel() {
        advancing?.cancel()
        advancing = null
        current = null
        stage = null
    }

    private val previous: TourStep?
        get() {
            val stage = stage ?: return null
            val current = current ?: return null
            val index = stage.steps.indexOf(current)
            if (index < 0) return null
            return stage.steps.subList(0, index).lastOrNull { it in present }
        }

    /** Within one group the card stays and only its content changes. */
    private fun sameGroup(step: TourStep): Boolean = current?.group == step.group

    /**
     * The next visible step is chosen after the delay: on first appearance the controls register only after the
     * reader's own layout. A stage with nothing registered yet is not finished: the first control starts it.
     */
    private fun show(after: TourStep?) {
        advancing?.cancel()
        val stage = stage
        if (stage != null && after != null) {
            val index = stage.steps.indexOf(after)
            if (index >= 0) {
                // Done on the last visible step completes the stage at once.
                val next = stage.steps.drop(index + 1).firstOrNull { it in present }
                if (next == null) {
                    finish()
                    return
                }
                if (sameGroup(next)) {
                    current = next
                    return
                }
            }
        }
        current = null
        advancing = scope.launch {
            delay(stepDelayMillis)
            val running = this@GuidedTour.stage ?: return@launch
            val start = after?.let { running.steps.indexOf(it) + 1 } ?: 0
            val next = running.steps.drop(start).firstOrNull { it in present }
            when {
                next != null -> current = next
                present.isNotEmpty() -> finish()
            }
        }
    }

    /** One card closes before the next one opens, as iOS refuses two popovers at once. */
    private fun transition(to: TourStep) {
        advancing?.cancel()
        if (sameGroup(to)) {
            current = to
            return
        }
        current = null
        advancing = scope.launch {
            delay(stepDelayMillis)
            if (this@GuidedTour.stage != null) current = to
        }
    }

    private fun finish() {
        stage?.let { stage ->
            finished[stage] = true
            store.markCompleted(stage.key)
            // The tour already covers the reading and synchronization tips.
            if (stage == Stage.READER) {
                store.markCompleted(OnboardingStep.READING.key)
                store.markCompleted(OnboardingStep.SYNCHRONIZATION.key)
            }
        }
        cancel()
    }

    companion object {
        /** The free built-in book the empty library leads to (`GuidedTour.bookID`). The tour runs on it only. */
        const val BOOK_ID = "carroll-alicja-w-krainie-czarow"

        const val STEP_DELAY_MILLIS = 700L
    }
}
