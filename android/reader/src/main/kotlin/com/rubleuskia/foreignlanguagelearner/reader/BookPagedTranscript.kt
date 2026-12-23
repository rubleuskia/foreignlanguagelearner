package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The chapter as book pages (`BookPagedTranscriptView` + `StableBookPager`): paginated with the
 * invariants of `BookTextPagination`, a pager that keeps one page each side, the "‹ N / M ›" footer,
 * a "Follow audio" button and, while following, the page that holds the active cue. Swipes are
 * blocked while `allowManualTurn` returns `false` (auto-translation still running), and a manual
 * turn stops following. Selection is reported through `onSelectionChange`; `onPageVisible` tells
 * the host which range is on screen (for auto-translation), with `true` for a new visit.
 */
@Composable
fun BookPagedTranscript(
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
    onPageVisible: ((range: Utf16Range, newVisit: Boolean) -> Unit)? = null,
    allowManualTurn: () -> Boolean = { true },
    selectionClearGeneration: Int = 0,
    onSelectionChange: (ReaderTextSelection?) -> Unit = {},
    onSelectionBegan: () -> Unit = {},
    colors: ReaderColors = ReaderColors.fromTheme(),
) {
    val density = LocalDensity.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val layoutDirection = LocalLayoutDirection.current
    val scope = rememberCoroutineScope()
    val registry = remember(text.text) { TranscriptGeometryRegistry() }
    val controller = remember(text.text) { TranscriptSelectionController(text.text, vocabulary.language) }
    val state = remember(text.text) { PagedTranscriptState(initialReadingOffset ?: 0) }
    val latestSelectionChange by rememberUpdatedState(onSelectionChange)
    val latestSelectionBegan by rememberUpdatedState(onSelectionBegan)
    val latestFollowingChanged by rememberUpdatedState(onFollowingChanged)
    val latestReadingOffsetChanged by rememberUpdatedState(onReadingOffsetChanged)
    val latestPageVisible by rememberUpdatedState(onPageVisible)
    val latestAllowManualTurn by rememberUpdatedState(allowManualTurn)
    controller.language = vocabulary.language
    controller.onSelectionChange = { range -> latestSelectionChange(ReaderSelections.selection(text, range, vocabulary.language)) }
    controller.onSelectionBegan = { latestSelectionBegan() }
    controller.onManualStart = { latestFollowingChanged(false) }

    var pages by remember(text.text) { mutableStateOf<List<Utf16Range>?>(null) }
    val pagerState = rememberPagerState { pages?.size ?: 0 }

    /** Turns to `destination` as the reader asked (footer, edge hold, TalkBack): following stops. */
    suspend fun move(destination: Int, animate: Boolean = true): Boolean {
        val current = pages ?: return false
        if (destination !in current.indices || destination == state.visiblePage) return false
        if (!latestAllowManualTurn()) return false
        latestFollowingChanged(false)
        state.visiblePage = destination
        state.readingOffset = current[destination].location
        latestReadingOffsetChanged(state.readingOffset)
        if (animate) pagerState.animateScrollToPage(destination) else pagerState.scrollToPage(destination)
        latestPageVisible?.invoke(current[destination], true)
        return true
    }

    LaunchedEffect(selectionClearGeneration) { if (selectionClearGeneration > 0) controller.clear(report = false) }
    LaunchedEffect(following) { if (following) controller.clear() }
    LaunchedEffect(pagerState) {
        pagerState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) latestFollowingChanged(false)
        }
    }
    // A swipe (or a cancelled one) reports the page that is actually visible.
    LaunchedEffect(pagerState, state) {
        snapshotFlow { pagerState.settledPage }.collect { index ->
            val current = pages ?: return@collect
            if (index == state.visiblePage || index !in current.indices) return@collect
            state.visiblePage = index
            state.readingOffset = current[index].location
            latestReadingOffsetChanged(state.readingOffset)
            latestPageVisible?.invoke(current[index], true)
        }
    }
    LaunchedEffect(following, followGeneration, activeCue, pages) {
        val current = pages ?: return@LaunchedEffect
        if (!following) return@LaunchedEffect
        val cue = activeCue?.let(text.cues::getOrNull) ?: return@LaunchedEffect
        val destination = BookTextPagination.page(cue.location, current)
        val force = state.followKey != followGeneration
        state.followKey = followGeneration
        if (!force && destination == state.visiblePage) return@LaunchedEffect
        val changed = destination != state.visiblePage
        state.visiblePage = destination
        state.readingOffset = cue.location
        latestReadingOffsetChanged(state.readingOffset)
        if (changed) {
            pagerState.animateScrollToPage(destination)
            latestPageVisible?.invoke(current[destination], true)
        }
    }

    val host = remember(registry, controller, state) {
        TranscriptGestureHost(
            geometry = { registry.pages[pagerState.settledPage] },
            visibleRange = { pages?.getOrNull(pagerState.settledPage) },
            enabled = { !pagerState.isScrollInProgress },
            turnPage = { direction, completion ->
                scope.launch { if (move(state.visiblePage + direction)) completion() }
            },
            revealOffset = { offset ->
                val current = pages ?: return@TranscriptGestureHost
                scope.launch { move(BookTextPagination.page(minOf(text.text.length - 1, offset), current)) }
            },
            allowManualTurn = { latestAllowManualTurn() },
        )
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val showsFollow = onFollowAudio != null && text.timed
        val pageHeight = maxHeight - FOOTER_HEIGHT
        val margin = ReadingTypography.sideMargin(maxWidth)
        val style = ReadingTypography.textStyle(fontScale, colors.text)
        val key = PageLayoutKey(
            text = text.text,
            timed = text.timed,
            widthPx = with(density) { maxWidth.roundToPx() },
            heightPx = with(density) { pageHeight.roundToPx() },
            fontScale = fontScale,
            density = density.density,
        )
        LaunchedEffect(key) {
            if (key.widthPx <= 0 || key.heightPx <= 0) return@LaunchedEffect
            val availableWidth = with(density) { (maxWidth - margin * 2).roundToPx() }
            val availableHeight =
                with(
                    density,
                ) { (pageHeight - ReadingTypography.topInset - ReadingTypography.pageBottomInset).roundToPx() }
            val phrases = BookTextPagination.phrases(text, vocabulary.language)
            val result = withContext(Dispatchers.Default) {
                val measurer = TextMeasurer(fontFamilyResolver, density, layoutDirection, cacheSize = 0)
                val pageMeasurer = ComposePageMeasurer(measurer, style, availableWidth, availableHeight)
                BookTextPagination.ranges(text.text, pageMeasurer, phrases, isCancelled = { !isActive })
            }
            ensureActive()
            pages = result
            state.visiblePage = BookTextPagination.page(state.readingOffset, result)
            pagerState.scrollToPage(state.visiblePage)
            latestPageVisible?.invoke(result[state.visiblePage], false)
        }
        val current = pages
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (current == null || current.isEmpty()) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("reader.pages.loading"))
                } else {
                    TranscriptGestureLayer(controller, host, colors) {
                        // The pager reads the page count from `pages` before this lambda is recomposed with the
                        // re-paginated list, so an index past the stale list falls back to itself instead of crashing.
                        HorizontalPager(
                            state = pagerState,
                            beyondViewportPageCount = 1,
                            key = { current.getOrNull(it)?.location ?: it },
                            modifier = Modifier.fillMaxSize().testTag("reader.pages"),
                        ) { index ->
                            // The pager reads the page count at layout time, so a re-pagination (the page height
                            // changed: a tip above the text folded, an inset moved) can ask for a page this
                            // composition does not have yet; the next composition brings the new list.
                            val range = current.getOrNull(index) ?: return@HorizontalPager
                            TranscriptPage(
                                text = text,
                                range = range,
                                index = index,
                                style = style,
                                colors = colors,
                                registry = registry,
                                margin = margin,
                                vocabulary = vocabulary,
                                translatedSentences = translatedSentences,
                                activeCue = activeCue,
                                differentiateWithoutColor = differentiateWithoutColor,
                                selection = { controller.range },
                            )
                        }
                    }
                }
            }
            PageFooter(
                page = state.visiblePage,
                count = current?.size ?: 0,
                showsFollow = showsFollow,
                following = following,
                onFollowAudio = onFollowAudio,
                onPrevious = { scope.launch { move(state.visiblePage - 1) } },
                onNext = { scope.launch { move(state.visiblePage + 1) } },
            )
        }
    }
}

/** One row: previous, "N / M", "Follow audio" for timed text, next; 44 dp so the buttons stay touchable. */
private val FOOTER_HEIGHT = 44.dp

/** Mutable bookkeeping of the pager that must not trigger recomposition. */
private class PagedTranscriptState(initialReadingOffset: Int) {
    var readingOffset = initialReadingOffset
    var visiblePage by mutableStateOf(0)
    var followKey: Int? = null
}

/** One page: the range's text at the page insets, scrollable only when an oversized cue overflows the page. */
@Composable
private fun TranscriptPage(
    text: ReaderText,
    range: Utf16Range,
    index: Int,
    style: androidx.compose.ui.text.TextStyle,
    colors: ReaderColors,
    registry: TranscriptGeometryRegistry,
    margin: androidx.compose.ui.unit.Dp,
    vocabulary: ReaderVocabulary,
    translatedSentences: List<Utf16Range>,
    activeCue: Int?,
    differentiateWithoutColor: Boolean,
    selection: () -> Utf16Range?,
) {
    val decorations = remember(range, vocabulary, translatedSentences, activeCue, differentiateWithoutColor, text) {
        val unknown = vocabulary.unknownRanges(range)
        TranscriptDecorations(
            activeCue = activeCue?.let(text.cues::getOrNull),
            newWords = unknown,
            translatedWords = ReaderDecorationModel.translatedWordRanges(unknown, translatedSentences),
            differentiateWithoutColor = differentiateWithoutColor,
        )
    }
    val decorationsState = remember { mutableStateOf(TranscriptDecorations.NONE) }
    decorationsState.value = decorations
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = margin,
                end = margin,
                top = ReadingTypography.topInset,
                bottom = ReadingTypography.pageBottomInset,
            ),
    ) {
        TranscriptTextBlock(
            text = range.substring(text.text),
            base = range.location,
            style = style,
            colors = colors,
            registry = registry,
            pageIndex = index,
            decorations = { decorationsState.value },
            selection = selection,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PageFooter(
    page: Int,
    count: Int,
    showsFollow: Boolean,
    following: Boolean,
    onFollowAudio: (() -> Unit)?,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(FOOTER_HEIGHT).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrevious, enabled = page > 0, modifier = Modifier.testTag("reader.page-previous")) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.reader_previous_page),
            )
        }
        Spacer(Modifier.weight(1f))
        Text(
            text = stringResource(R.string.reader_page_of, page + 1, count),
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("reader.page-number"),
        )
        if (showsFollow) {
            Spacer(Modifier.weight(1f))
            FollowAudioButton(visible = !following, onClick = onFollowAudio ?: {})
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onNext, enabled = page < count - 1, modifier = Modifier.testTag("reader.page-next")) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.reader_next_page),
            )
        }
    }
}

/** "Follow audio": hidden, not removed, while following, so the layout does not jump. */
@Composable
internal fun FollowAudioButton(visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(
        onClick = onClick,
        enabled = visible,
        modifier = modifier
            .alpha(if (visible) 1f else 0f)
            .then(if (visible) Modifier else Modifier.semantics { hideFromAccessibility() })
            .testTag("reader.follow-audio"),
    ) {
        Icon(Icons.Filled.VerticalAlignBottom, contentDescription = null)
        Spacer(Modifier.padding(horizontal = 4.dp))
        Text(stringResource(R.string.reader_follow_audio))
    }
}
