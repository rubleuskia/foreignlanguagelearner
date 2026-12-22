package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

/**
 * The chapter as one scrolling text (`TranscriptTextView` in its scrolling form): the active cue is
 * highlighted, new words underlined in the visible window plus half a viewport each side, and while
 * `following` is on the active cue's line is kept between 35 % and 60 % of the viewport. A drag by
 * the reader stops following (`onFollowingChanged(false)`); the host resumes it through
 * `followGeneration` and `onFollowAudio`. The first visible character is reported through
 * `onReadingOffsetChanged` while the reader scrolls and restored from `initialReadingOffset`.
 */
@Composable
fun VerticalTranscript(
    text: ReaderText,
    modifier: Modifier = Modifier,
    fontScale: Double = ReaderFontScale.DEFAULT,
    differentiateWithoutColor: Boolean = false,
    vocabulary: ReaderVocabulary = ReaderVocabulary(),
    translatedSentences: List<Utf16Range> = emptyList(),
    activeCue: Int? = null,
    following: Boolean = false,
    followGeneration: Int = 0,
    onFollowingChanged: (Boolean) -> Unit = {},
    onFollowAudio: (() -> Unit)? = null,
    initialReadingOffset: Int? = null,
    onReadingOffsetChanged: (Int) -> Unit = {},
    selectionClearGeneration: Int = 0,
    onSelectionChange: (ReaderTextSelection?) -> Unit = {},
    onSelectionBegan: () -> Unit = {},
    colors: ReaderColors = ReaderColors.fromTheme(),
) {
    val density = LocalDensity.current
    val scrollState = rememberScrollState()
    val registry = remember(text.text) { TranscriptGeometryRegistry() }
    val controller = remember(text.text) { TranscriptSelectionController(text.text, vocabulary.language) }
    val latestSelectionChange by rememberUpdatedState(onSelectionChange)
    val latestSelectionBegan by rememberUpdatedState(onSelectionBegan)
    val latestFollowingChanged by rememberUpdatedState(onFollowingChanged)
    val latestReadingOffsetChanged by rememberUpdatedState(onReadingOffsetChanged)
    controller.language = vocabulary.language
    controller.onSelectionChange = { range -> latestSelectionChange(ReaderSelections.selection(text, range, vocabulary.language)) }
    controller.onSelectionBegan = { latestSelectionBegan() }
    controller.onManualStart = { latestFollowingChanged(false) }

    val textTop = with(density) { ReadingTypography.topInset.toPx() }
    val layout by remember(registry) { derivedStateOf { registry.pages[0]?.layout } }
    val state = remember(text.text) { VerticalTranscriptState(initialReadingOffset) }
    state.textTop = textTop

    // Decorations for the visible window ±50 %: the index answers for those lines only.
    val lineWindow by remember(registry, scrollState) {
        derivedStateOf {
            val current = layout ?: return@derivedStateOf null
            val height = scrollState.viewportSize.toFloat()
            val window = ReaderDecorationModel.decoratedWindow(scrollState.value.toFloat(), height)
            val first = current.getLineForVerticalPosition(window.start - textTop)
            val last = current.getLineForVerticalPosition(window.endInclusive - textTop)
            first..last
        }
    }
    val window = lineWindow?.let { lines ->
        val current = layout ?: return@let null
        val start = current.getLineStart(lines.first)
        Utf16Range(start, current.getLineEnd(lines.last, visibleEnd = false) - start)
    }
    val decorations = remember(window, vocabulary, translatedSentences, activeCue, differentiateWithoutColor, text) {
        val unknown = window?.let(vocabulary::unknownRanges).orEmpty()
        TranscriptDecorations(
            activeCue = activeCue?.let(text.cues::getOrNull),
            newWords = unknown,
            translatedWords = ReaderDecorationModel.translatedWordRanges(unknown, translatedSentences),
            differentiateWithoutColor = differentiateWithoutColor,
        )
    }
    val decorationsState = remember { mutableStateOf(TranscriptDecorations.NONE) }
    decorationsState.value = decorations

    // A font change keeps the passage: the first visible character before the change is restored after it.
    if (state.appliedFontScale != fontScale) {
        if (state.appliedFontScale != null && !following) {
            layout?.let { state.pendingOffset = firstVisibleOffset(it, scrollState.value.toFloat(), textTop) }
        }
        state.appliedFontScale = fontScale
    }

    LaunchedEffect(selectionClearGeneration) { if (selectionClearGeneration > 0) controller.clear(report = false) }
    LaunchedEffect(following) { if (following) controller.clear() }
    LaunchedEffect(scrollState) {
        scrollState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) {
                latestFollowingChanged(
                    false,
                )
            }
        }
    }
    LaunchedEffect(scrollState, registry) {
        snapshotFlow { scrollState.value }.collect {
            val current = layout ?: return@collect
            if (scrollState.isScrollInProgress && !state.programmatic && state.pendingOffset == null) {
                latestReadingOffsetChanged(firstVisibleOffset(current, it.toFloat(), textTop))
            }
        }
    }
    // Restore the reading position once the text is laid out (first show, font change).
    LaunchedEffect(state, layout) {
        val offset = state.pendingOffset ?: return@LaunchedEffect
        val current = layout ?: return@LaunchedEffect
        state.pendingOffset = null
        if (offset <= 0 || offset >= text.text.length) return@LaunchedEffect
        val line = current.getLineForOffset(offset)
        state.programmatic = true
        scrollState.scrollTo((current.getLineTop(line) + textTop).roundToInt().coerceAtLeast(0))
        state.programmatic = false
    }
    LaunchedEffect(following, followGeneration, activeCue, layout, scrollState) {
        if (!following) return@LaunchedEffect
        val cue = activeCue?.let(text.cues::getOrNull) ?: return@LaunchedEffect
        val current = snapshotFlow { layout }.filterNotNull().first()
        if (controller.range != null) return@LaunchedEffect
        val key = FollowKey(followGeneration, current)
        val force = state.followKey != key
        state.followKey = key
        val line = current.getLineForOffset(cue.location)
        val viewport = scrollState.viewportSize.toFloat()
        val y = TranscriptFollowLayout.followOffsetY(
            lineTop = current.getLineTop(line) + textTop,
            lineBottom = current.getLineBottom(line) + textTop,
            currentOffset = scrollState.value.toFloat(),
            viewportHeight = viewport,
            contentHeight = scrollState.maxValue + viewport,
            force = force,
        ) ?: return@LaunchedEffect
        if (scrollState.isScrollInProgress && !state.programmatic) return@LaunchedEffect
        state.programmatic = true
        try {
            scrollState.animateScrollTo(y.roundToInt())
        } finally {
            state.programmatic = false
        }
    }

    val host = remember(registry, controller) {
        TranscriptGestureHost(
            geometry = { registry.pages[0] },
            visibleRange = { Utf16Range(0, text.text.length) },
            enabled = { true },
        )
    }
    Column(modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val margin = ReadingTypography.sideMargin(maxWidth)
            val style = ReadingTypography.textStyle(fontScale, colors.text)
            TranscriptGestureLayer(controller, host, colors) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState)
                        .testTag("reader.scroll"),
                ) {
                    TranscriptTextBlock(
                        text = text.text,
                        base = 0,
                        style = style,
                        colors = colors,
                        registry = registry,
                        pageIndex = 0,
                        decorations = { decorationsState.value },
                        selection = { controller.range },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = margin,
                                end = margin,
                                top = ReadingTypography.topInset,
                                bottom = ReadingTypography.scrollingBottomInset,
                            ),
                    )
                }
            }
        }
        if (onFollowAudio != null && text.timed) {
            FollowAudioButton(
                visible = !following,
                onClick = onFollowAudio,
                modifier = Modifier.align(Alignment.CenterHorizontally).height(44.dp),
            )
        }
    }
}

private class FollowKey(val generation: Int, val layout: TextLayoutResult)

private class VerticalTranscriptState(initialReadingOffset: Int?) {
    var pendingOffset: Int? = initialReadingOffset
    var appliedFontScale: Double? = null
    var programmatic = false
    var followKey: FollowKey? = null
    var textTop = 0f
}

/** The character at the start of the first visible line, as the saved reading position. */
private fun firstVisibleOffset(layout: TextLayoutResult, scroll: Float, textTop: Float): Int {
    val line = layout.getLineForVerticalPosition(scroll - textTop + 1)
    return layout.getLineStart(line)
}
