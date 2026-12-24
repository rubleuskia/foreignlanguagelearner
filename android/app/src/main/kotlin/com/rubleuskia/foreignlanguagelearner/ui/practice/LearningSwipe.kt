package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/** The thresholds of `LearningSwipeModifier.swift`, in dp and as the horizontal-to-vertical ratio. */
object LearningSwipeRules {
    /** The drag starts after this distance (`DragGesture(minimumDistance: 30)`). */
    val minimumDistance = 30.dp

    /** The answer commits at this horizontal distance. */
    val commitDistance = 80.dp

    /** The horizontal travel must exceed the vertical one by this factor, so reading scrolls stay vertical. */
    const val HORIZONTAL_RATIO = 1.5f

    const val COMMIT_ANIMATION_MILLIS = 240
    const val RETURN_ANIMATION_MILLIS = 180

    /** The committed card leaves at least this many widths to the side. */
    const val EXIT_WIDTH_FACTOR = 1.2f

    /** Whether a drag of this total travel counts as a horizontal answer. */
    fun isHorizontal(dx: Float, dy: Float): Boolean = abs(dx) > abs(dy) * HORIZONTAL_RATIO

    fun commits(dx: Float, dy: Float, commitPx: Float): Boolean = abs(dx) >= commitPx && isHorizontal(dx, dy)
}

/** The visual state of a swipe, for the tint and the "Right"/"Wrong" badge over the card. */
data class SwipeProgress(val translation: Float = 0f, val committing: Boolean = false) {
    val isRight: Boolean get() = translation > 0
    val isDragging: Boolean get() = translation != 0f
}

/**
 * Horizontal answers stay separate from the scroll view's vertical reading gesture: the pointer events are
 * watched in the initial pass and consumed only once the travel is clearly horizontal. Swipe right means remembered
 * (Right), swipe left means not remembered (Wrong), matching the answer buttons' sides. [onCommit] decides the answer
 * the moment the finger lifts, `false` when the card has one already; [onLeft] says that the card has flown away, also
 * when the screen is rebuilt on its way.
 */
fun Modifier.learningSwipe(
    enabled: Boolean,
    onProgress: (SwipeProgress) -> Unit,
    onCommit: (Boolean) -> Boolean,
    onLeft: () -> Unit,
): Modifier = composed {
    val density = LocalDensity.current
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val currentProgress by rememberUpdatedState(onProgress)
    val currentCommit by rememberUpdatedState(onCommit)
    val currentLeft by rememberUpdatedState(onLeft)
    val controller = remember(density) {
        SwipeController(
            scope = scope,
            offset = offset,
            minimumPx = with(density) { LearningSwipeRules.minimumDistance.toPx() },
            commitPx = with(density) { LearningSwipeRules.commitDistance.toPx() },
            onProgress = { currentProgress(it) },
            onCommit = { currentCommit(it) },
            onLeft = { currentLeft() },
        )
    }
    this
        .onSizeChanged { controller.width = it.width }
        .graphicsLayer { translationX = offset.value }
        .pointerInput(enabled, controller) {
            if (!enabled) return@pointerInput
            awaitEachGesture { with(controller) { track() } }
        }
}

/** The gesture and animation steps behind [learningSwipe], outside the composable so each one stays short. */
private class SwipeController(
    private val scope: CoroutineScope,
    private val offset: Animatable<Float, AnimationVector1D>,
    private val minimumPx: Float,
    private val commitPx: Float,
    private val onProgress: (SwipeProgress) -> Unit,
    private val onCommit: (Boolean) -> Boolean,
    private val onLeft: () -> Unit,
) {
    var width = 0
    private var committing = false

    private fun report() = onProgress(SwipeProgress(offset.value, committing))

    /** Follows one pointer from its first touch: a drag past the minimum moves the card, the release answers. */
    suspend fun AwaitPointerEventScope.track() {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var change = down
        var total = Offset.Zero
        var dragging = false
        while (!change.changedToUpIgnoreConsumed() && !committing) {
            change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
            total += change.positionChange()
            dragging = dragging || total.getDistance() >= minimumPx
            if (dragging) move(change, total)
        }
        if (!committing) finish(total, dragging)
    }

    private fun move(change: PointerInputChange, total: Offset) {
        val horizontal = LearningSwipeRules.isHorizontal(total.x, total.y)
        if (horizontal) change.consume()
        scope.launch {
            offset.snapTo(if (horizontal) total.x else 0f)
            report()
        }
    }

    private fun finish(total: Offset, dragging: Boolean) {
        val answers = dragging && LearningSwipeRules.commits(total.x, total.y, commitPx) && onCommit(total.x > 0)
        if (answers) leave(total.x > 0, total.x) else restore()
    }

    private fun leave(correct: Boolean, travel: Float) {
        committing = true
        report()
        scope.launch {
            val exit = maxOf(width * LearningSwipeRules.EXIT_WIDTH_FACTOR, abs(travel))
            try {
                offset.animateTo((if (correct) 1f else -1f) * exit, tween(LearningSwipeRules.COMMIT_ANIMATION_MILLIS))
            } finally {
                onLeft()
            }
            // Also restores the card if saving failed; a successful answer changes its identity.
            offset.snapTo(0f)
            committing = false
            report()
        }
    }

    private fun restore() {
        scope.launch {
            offset.animateTo(0f, tween(LearningSwipeRules.RETURN_ANIMATION_MILLIS))
            report()
        }
    }
}
