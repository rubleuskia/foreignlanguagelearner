package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/** The gesture timings and sizes of the iOS reader. */
object ReaderGestureTiming {
    const val LONG_PRESS_MILLIS = 450L
    const val EDGE_HOLD_MILLIS = 550L
    const val EDGE_POLL_MILLIS = 100L
    const val EDGE_WIDTH_DP = 30f
    const val HANDLE_SIZE_DP = 44f
    const val HANDLE_HIT_SLACK_DP = 8f
}

/**
 * What the gesture layer needs from its host: the block under the finger, the chapter range it
 * shows and whether gestures are accepted (not during a page transition).
 */
@Stable
class TranscriptGestureHost(
    val geometry: () -> PageGeometry?,
    /** `TranscriptGeometryRegistry.moves`: read with a selection, so the handles stay at its ends as the text scrolls. */
    val moves: () -> Int,
    val visibleRange: () -> Utf16Range?,
    val enabled: () -> Boolean,
    /** Turns the page in `direction` while a handle is held at the edge; `completion` runs once the new page is in place. */
    val turnPage: ((direction: Int, completion: () -> Unit) -> Unit)? = null,
    /** Turns to the page holding `offset` after TalkBack moved a handle. */
    val revealOffset: ((offset: Int) -> Unit)? = null,
    /** `false` while a page may not be turned by a swipe (auto-translation running); `null` for no gate. */
    val allowManualTurn: (() -> Boolean)? = null,
)

/**
 * Taps, long presses and the two selection handles over a transcript (the overlay part of
 * `BookSelectionController`). A tap selects a word; a tap on a neighbouring word extends the phrase;
 * a long press of 0.45 s starts a selection; handles drag to word edges, and holding one at the left
 * or right edge for 0.55 s turns the page. Margins, line ends and blank lines select nothing. While the host's
 * dock covers the last [coveredBottom] of the layer, the text moves up just enough to keep the selected lines and
 * the end handle above it.
 */
@Composable
internal fun TranscriptGestureLayer(
    controller: TranscriptSelectionController,
    host: TranscriptGestureHost,
    colors: ReaderColors,
    modifier: Modifier = Modifier,
    coveredBottom: Dp = 0.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val slack = with(density) { ReaderTextHit.SLACK_DP.dp.toPx() }
    val handleSize = with(density) { ReaderGestureTiming.HANDLE_SIZE_DP.dp.toPx() }
    val handleSlack = with(density) { ReaderGestureTiming.HANDLE_HIT_SLACK_DP.dp.toPx() }
    var boxCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var boxSize by remember { mutableStateOf(Size.Zero) }
    val handles = remember { HandleOrigins() }

    /** The block nearest to `point` vertically (the one under it when there is one) and the point in its coordinates. */
    fun textPoint(point: Offset): Pair<BlockGeometry, Offset>? {
        val geometry = host.geometry() ?: return null
        val box = boxCoordinates ?: return null
        if (!box.isAttached) return null
        var best: Pair<BlockGeometry, Offset>? = null
        var bestDistance = Float.MAX_VALUE
        for (block in geometry.blocks) {
            if (!block.coordinates.isAttached) continue
            val local = block.coordinates.localPositionOf(box, point)
            val distance = when {
                local.y < 0f -> -local.y
                local.y > block.layout.size.height -> local.y - block.layout.size.height
                else -> 0f
            }
            if (distance < bestDistance) {
                bestDistance = distance
                best = block to local
            }
        }
        return best
    }

    fun wordAt(point: Offset): Utf16Range? {
        val (block, local) = textPoint(point) ?: return null
        val offset = ReaderTextHit.offset(local, block.layout, slack) ?: return null
        return controller.wordAt(block.base + offset)
    }

    fun closestOffset(point: Offset): Int? {
        val (block, local) = textPoint(point) ?: return null
        return block.base + ReaderTextHit.closest(local, block.layout)
    }

    fun isOnHandle(point: Offset): Boolean {
        val (start, end) = handles.value ?: return false
        fun within(
            origin: Offset,
        ) = point.x >= origin.x - handleSlack && point.x <= origin.x + handleSize + handleSlack &&
            point.y >= origin.y - handleSlack && point.y <= origin.y + handleSize + handleSlack
        return listOfNotNull(start, end).any(::within)
    }

    val drag = remember(controller, host) { HandleDragState(controller, host, ::closestOffset) }
    drag.size = boxSize
    LaunchedEffect(controller.isDragging, drag) {
        val edgeWidth = with(density) { ReaderGestureTiming.EDGE_WIDTH_DP.dp.toPx() }
        while (controller.isDragging) {
            delay(ReaderGestureTiming.EDGE_POLL_MILLIS)
            drag.checkEdge(edgeWidth, System.currentTimeMillis())
        }
    }

    val configuration = LocalViewConfiguration.current
    val readerConfiguration = remember(configuration) { ReaderViewConfiguration(configuration) }
    val gate = host.allowManualTurn
    val lift = selectionLift(controller, host, boxCoordinates, boxSize, coveredBottom)
    CompositionLocalProvider(LocalViewConfiguration provides readerConfiguration) {
        Box(
            modifier
                .fillMaxSize()
                .clipToBounds()
                .offset { IntOffset(0, -lift.value.roundToInt()) }
                .onGloballyPositioned {
                    boxCoordinates = it
                    boxSize = it.size.toSize()
                }
                .then(if (gate != null) Modifier.pageTurnGate(gate, ::isOnHandle) else Modifier)
                .pointerInput(controller, host) {
                    detectTapGestures(
                        onTap = { if (host.enabled()) controller.tap(wordAt(it)) },
                        onLongPress = { if (host.enabled()) controller.longPress(wordAt(it)) },
                    )
                },
        ) {
            content()
            val range = controller.range
            handles.value = range?.let {
                key(host.moves()) { handlePositions(host, boxCoordinates, it, boxSize, handleSize) }
            }
            handles.value?.first?.let { start ->
                SelectionHandle(CrossPageSelection.Endpoint.START, start, controller, host, drag, ::wordAt, colors)
            }
            handles.value?.second?.let { end ->
                SelectionHandle(CrossPageSelection.Endpoint.END, end, controller, host, drag, ::wordAt, colors)
            }
        }
    }
}

/** How far the text moves up so that a dock over the last [coveredBottom] leaves the selected lines visible. */
@Composable
private fun selectionLift(
    controller: TranscriptSelectionController,
    host: TranscriptGestureHost,
    box: LayoutCoordinates?,
    size: Size,
    coveredBottom: Dp,
): State<Float> {
    val density = LocalDensity.current
    val covered = with(density) { coveredBottom.toPx() }.coerceAtLeast(0f)
    val handleRoom = with(density) { HANDLE_ROOM.toPx() }
    val range = controller.range
    val geometry = host.geometry()
    var target by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(range, geometry, size, covered, controller.isDragging) {
        // The text does not move under a finger that is dragging a handle.
        if (controller.isDragging) return@LaunchedEffect
        val lines = if (range == null || covered == 0f) null else selectedLines(host, box, range)
        target = lines?.let { (top, bottom) ->
            (bottom + handleRoom - (size.height - covered)).coerceIn(0f, top.coerceIn(0f, covered))
        } ?: 0f
    }
    return animateFloatAsState(target, label = "selection lift")
}

/** The top of the first selected line and the bottom of the last one, in the layer's coordinates. */
private fun selectedLines(
    host: TranscriptGestureHost,
    box: LayoutCoordinates?,
    range: Utf16Range,
): Pair<Float, Float>? {
    val geometry = host.geometry() ?: return null
    val visible = host.visibleRange() ?: return null
    if (box == null || !box.isAttached || geometry.blocks.any { !it.coordinates.isAttached }) return null
    fun caret(value: Int): Pair<Float, Float> {
        val block = geometry.blockFor(value.coerceIn(visible.location, visible.end))
        val rect = block.layout.getCursorRect((value - block.base).coerceIn(0, block.length))
        val top = box.localPositionOf(block.coordinates, Offset(rect.left, rect.top)).y
        return top to top + rect.height
    }
    return caret(range.location).first to caret(range.end).second
}

/** Drops the selection when the host raises its clear generation, not when the transcript is merely built again. */
@Composable
internal fun ClearSelectionEffect(controller: TranscriptSelectionController, generation: Int) {
    val opened = remember(controller) { generation }
    LaunchedEffect(controller, generation) { if (generation != opened) controller.clear(report = false) }
}

/** The knob of the end handle hangs this far below the selected line. */
private val HANDLE_ROOM = 20.dp

/** The current handle origins, read by the gate outside composition. */
private class HandleOrigins {
    var value: Pair<Offset?, Offset?>? = null
}

/** The iOS long-press duration on top of the platform's other timings. */
private class ReaderViewConfiguration(base: ViewConfiguration) : ViewConfiguration by base {
    override val longPressTimeoutMillis: Long get() = ReaderGestureTiming.LONG_PRESS_MILLIS
}

/**
 * The handle origins in the layer's coordinates: the start caret's top and the end caret's bottom, kept inside the
 * layer; `null` for an end whose line has been scrolled out of it.
 */
private fun handlePositions(
    host: TranscriptGestureHost,
    box: LayoutCoordinates?,
    range: Utf16Range,
    size: Size,
    handleSize: Float,
): Pair<Offset?, Offset?>? {
    val geometry = host.geometry() ?: return null
    val visible = host.visibleRange() ?: return null
    if (box == null || !box.isAttached || geometry.blocks.any { !it.coordinates.isAttached }) return null
    val half = handleSize / 2
    fun anchor(value: Int, isEnd: Boolean): Offset? {
        val block = geometry.blockFor(value.coerceIn(visible.location, visible.end))
        val local = (value - block.base).coerceIn(0, block.length)
        val caret = block.layout.getCursorRect(local)
        val point = box.localPositionOf(
            block.coordinates,
            Offset(caret.left, if (isEnd) caret.bottom else caret.top),
        )
        if (point.y + caret.height < 0f || point.y - caret.height > size.height) return null
        val x = point.x.coerceIn(half, maxOf(half, size.width - half))
        val y = point.y.coerceIn(half, maxOf(half, size.height - half))
        return Offset(x - half, y - half)
    }
    return anchor(range.location, isEnd = false) to anchor(range.end, isEnd = true)
}

/** The finger during a handle drag and the edge-hold timer that turns pages. */
@Stable
private class HandleDragState(
    private val controller: TranscriptSelectionController,
    private val host: TranscriptGestureHost,
    private val closestOffset: (Offset) -> Int?,
) {
    var size: Size = Size.Zero
    private var finger: Offset = Offset.Zero
    private var edgeDirection = 0
    private var edgeEntered = 0L

    fun move(point: Offset) {
        finger = point
        if (host.enabled()) closestOffset(point)?.let(controller::drag)
    }

    fun end() {
        edgeDirection = 0
        controller.endDrag()
    }

    /** Called every 100 ms while dragging: a handle held within 30 dp of an edge for 0.55 s turns the page. */
    fun checkEdge(edgeWidth: Float, now: Long) {
        if (!controller.isDragging || !host.enabled()) return
        val direction = when {
            finger.x < edgeWidth -> -1
            finger.x > size.width - edgeWidth -> 1
            else -> 0
        }
        if (direction != edgeDirection) {
            edgeDirection = direction
            edgeEntered = now
        }
        if (direction == 0 || now - edgeEntered < ReaderGestureTiming.EDGE_HOLD_MILLIS) return
        edgeEntered = now
        host.turnPage?.invoke(direction) {
            closestOffset(finger)?.let(controller::drag)
        }
    }
}

/** A 44 dp handle: a bar with a knob, accessible to TalkBack with "next word" and "previous word" actions. */
@Composable
private fun SelectionHandle(
    endpoint: CrossPageSelection.Endpoint,
    origin: Offset,
    controller: TranscriptSelectionController,
    host: TranscriptGestureHost,
    drag: HandleDragState,
    wordAt: (Offset) -> Utf16Range?,
    colors: ReaderColors,
) {
    val isStart = endpoint == CrossPageSelection.Endpoint.START
    val label = stringResource(if (isStart) R.string.reader_selection_start else R.string.reader_selection_end)
    val nextWord = stringResource(R.string.reader_handle_next_word)
    val previousWord = stringResource(R.string.reader_handle_previous_word)
    val excerpt = controller.excerpt()
    fun adjust(delta: Int): Boolean {
        val offset = controller.adjust(endpoint, delta) ?: return false
        host.revealOffset?.invoke(offset)
        return true
    }
    Box(
        Modifier
            .offset { IntOffset(origin.x.roundToInt(), origin.y.roundToInt()) }
            .size(ReaderGestureTiming.HANDLE_SIZE_DP.dp)
            .testTag(if (isStart) "reader.selection.start" else "reader.selection.end")
            .semantics {
                contentDescription = label
                stateDescription = excerpt
                customActions = listOf(
                    CustomAccessibilityAction(nextWord) { adjust(1) },
                    CustomAccessibilityAction(previousWord) { adjust(-1) },
                )
            }
            // A handle covers part of the first or last word: a tap on it still means "this word",
            // so shrinking the phrase works there too.
            .pointerInput(controller, host) {
                detectTapGestures(onTap = { if (host.enabled()) controller.tap(wordAt(origin + it)) })
            }
            .pointerInput(controller, host) {
                detectDragGestures(
                    onDragStart = {
                        controller.beginDrag(endpoint)
                        drag.move(origin + it)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        drag.move(origin + change.position)
                    },
                    onDragEnd = { drag.end() },
                    onDragCancel = { drag.end() },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val scale = size.width / ReaderGestureTiming.HANDLE_SIZE_DP
            drawRoundRect(
                color = colors.accent,
                topLeft = Offset(BAR_X * scale, BAR_Y * scale),
                size = Size(BAR_WIDTH * scale, BAR_HEIGHT * scale),
                cornerRadius = CornerRadius(BAR_WIDTH / 2 * scale),
            )
            drawCircle(
                color = colors.accent,
                radius = KNOB_RADIUS * scale,
                center = Offset(KNOB_X * scale, KNOB_Y * scale),
            )
        }
    }
}

private const val BAR_X = 20f
private const val BAR_Y = 3f
private const val BAR_WIDTH = 3f
private const val BAR_HEIGHT = 27f
private const val KNOB_RADIUS = 6.5f
private const val KNOB_X = 21.5f
private const val KNOB_Y = 33.5f

/**
 * Blocks horizontal swipes when the host says a page may not be turned (auto-translation still
 * running): the gate watches the initial pass and consumes the drag before the pager sees it.
 * Touches that start on a handle are exempt, so a selection can still be shaped.
 */
private fun Modifier.pageTurnGate(allowManualTurn: () -> Boolean, isOnHandle: (Offset) -> Boolean): Modifier =
    pointerInput(allowManualTurn, isOnHandle) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val exempt = isOnHandle(down.position)
            val slop = viewConfiguration.touchSlop
            var blocked: Boolean? = null
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                if (blocked == null && !exempt) {
                    val delta = change.position - down.position
                    if (abs(delta.x) > slop || abs(delta.y) > slop) {
                        blocked = abs(delta.x) > abs(delta.y) && !allowManualTurn()
                    }
                }
                if (blocked == true) change.consume()
            }
        }
    }
