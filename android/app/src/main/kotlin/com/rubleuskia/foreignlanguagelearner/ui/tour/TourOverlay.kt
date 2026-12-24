package com.rubleuskia.foreignlanguagelearner.ui.tour

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.common.AnchorRegistry
import kotlin.math.roundToInt

/**
 * The tour on screen: a scrim with a cut-out around the current step's control and the step card under it
 * (above it when there is no room below). It is the last child of the reader's root box, so the anchors it
 * reads and its own position are in the same window; nothing underneath receives taps while a stage runs.
 */
@Composable
fun TourOverlay(tour: GuidedTour, registry: AnchorRegistry, modifier: Modifier = Modifier) {
    if (!tour.isRunning) return
    val step = tour.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val highlight = step?.let { registry[it.anchorKey] }?.let { bounds ->
        val local = bounds.translate(-origin)
        Rect(local.left, local.top, local.right, local.top + local.height * step.anchorFraction)
    }
    Layout(
        content = {
            Scrim(highlight, Modifier.fillMaxSize())
            if (step != null) StepCard(tour, step)
        },
        modifier = modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val margin = CARD_MARGIN.roundToPx()
        val scrim = measurables[0].measure(constraints)
        val card = measurables.getOrNull(1)?.measure(
            Constraints(
                maxWidth = minOf(width - 2 * margin, CARD_MAX_WIDTH.roundToPx()).coerceAtLeast(0),
                maxHeight = (height - 2 * margin).coerceAtLeast(0),
            ),
        )
        layout(width, height) {
            scrim.place(0, 0)
            if (card != null) {
                val anchor = highlight ?: Rect(Offset(width / 2f, height / 2f), Size.Zero)
                val x = (anchor.left.roundToInt()).coerceIn(margin, (width - card.width - margin).coerceAtLeast(margin))
                val below = anchor.bottom.roundToInt() + margin / 2
                val y = if (below + card.height <= height - margin) {
                    below
                } else {
                    (anchor.top.roundToInt() - margin / 2 - card.height).coerceAtLeast(margin)
                }
                card.place(x, y)
            }
        }
    }
}

@Composable
private fun Scrim(highlight: Rect?, modifier: Modifier) {
    val density = LocalDensity.current
    val radius = with(density) { HIGHLIGHT_RADIUS.toPx() }
    val inset = with(density) { HIGHLIGHT_INSET.toPx() }
    Canvas(
        modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .pointerInput(Unit) { detectTapGestures { } }
            .testTag("tour.scrim"),
    ) {
        drawRect(Color.Black.copy(alpha = SCRIM_ALPHA))
        if (highlight != null) {
            val cutout = highlight.inflate(inset)
            drawRoundRect(
                color = Color.Transparent,
                topLeft = cutout.topLeft,
                size = cutout.size,
                cornerRadius = CornerRadius(radius),
                blendMode = BlendMode.Clear,
            )
        }
    }
}

/** The step card (`TourStepModifier` on iOS): "Step i of n", the copy, Back, Next or Done, Skip tutorial. */
@Composable
private fun StepCard(tour: GuidedTour, step: TourStep) {
    val position = tour.position
    Surface(
        modifier = Modifier
            .semantics { isTraversalGroup = true }
            .testTag("tour.${step.rawValue}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 12.dp,
    ) {
        Column(Modifier.heightIn(max = CARD_MAX_HEIGHT).padding(20.dp)) {
            if (position != null) {
                Text(
                    stringResource(R.string.step_d_of_d, position.index, position.count),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("tour.step-count"),
                )
            }
            Text(
                stringResource(step.title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                stringResource(step.message),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 8.dp),
            )
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (tour.canGoBack) {
                    TextButton(onClick = tour::back, modifier = Modifier.testTag("tour.back")) {
                        Text(stringResource(R.string.back))
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(onClick = tour::next, modifier = Modifier.testTag("tour.next")) {
                    Text(stringResource(if (position?.isLast == true) R.string.done else R.string.next))
                }
            }
            TextButton(onClick = tour::skipAll, modifier = Modifier.fillMaxWidth().testTag("tour.skip")) {
                Text(stringResource(R.string.skip_tutorial), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private const val SCRIM_ALPHA = 0.55f
private val CARD_MARGIN = 16.dp
private val CARD_MAX_WIDTH = 380.dp
private val CARD_MAX_HEIGHT = 500.dp
private val HIGHLIGHT_RADIUS = 12.dp
private val HIGHLIGHT_INSET = 6.dp
