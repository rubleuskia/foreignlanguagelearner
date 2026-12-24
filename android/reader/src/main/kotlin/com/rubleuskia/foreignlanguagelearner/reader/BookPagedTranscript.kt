package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.runtime.key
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The chapter as book pages (`BookPagedTranscriptView` + `StableBookPager`): paginated with the
 * invariants of `BookTextPagination`, a pager that keeps one page each side, the "‹ N / M ›" footer,
 * a "Follow audio" button (offered only away from the audio's page) and, while following, the page that holds
 * `audioOffset`, where the audio stands in the text. Every pagination gets a pager of its own that opens on the
 * right page, and the footer shows that pager's page, so the counter and the text cannot disagree. The place on
 * screen is reported through `onReadingOffsetChanged` whoever moved it, the audio or the reader. Swipes are
 * blocked while `allowManualTurn` returns `false` (auto-translation still running), and a manual
 * turn stops following. Selection is reported through `onSelectionChange`; `onPageVisible` tells
 * the host which range is on screen (for auto-translation), with `true` for a new visit and the
 * ranges of the next pages for "Translate ahead". In the `under` and `columns` parallel text modes
 * every sentence is its own block with the translation under or beside it, and the pages are built
 * from whole blocks with the measured translation heights (`ParallelTextPagination`); `layoutRevision`
 * says when the host's translations changed the page breaks, `revealedEnd` where "Audio first" still
 * hides translations.
 */
@Composable
fun BookPagedTranscript(
    text: ReaderText,
    modifier: Modifier = Modifier,
    fontScale: Double = ReaderFontScale.DEFAULT,
    differentiateWithoutColor: Boolean = false,
    vocabulary: ReaderVocabulary = ReaderVocabulary(),
    translations: List<TranslatedSentence> = emptyList(),
    parallelText: ParallelTextMode = ParallelTextMode.OFF,
    layoutRevision: Int = 0,
    /** "Audio first": sentences starting at or after this offset show "…" instead of their translation. */
    revealedEnd: Int? = null,
    activeCue: Int? = null,
    /** Where the audio stands in the text, also in a pause between cues, when no cue is active. */
    audioOffset: Int? = activeCue?.let(text.cues::getOrNull)?.location,
    following: Boolean = false,
    followGeneration: Int = 0,
    onFollowingChanged: (Boolean) -> Unit = {},
    onFollowAudio: (() -> Unit)? = null,
    initialReadingOffset: Int? = null,
    onReadingOffsetChanged: (Int) -> Unit = {},
    onPageVisible: ((range: Utf16Range, newVisit: Boolean, lookahead: List<Utf16Range>) -> Unit)? = null,
    allowManualTurn: () -> Boolean = { true },
    /** The selection the host's dock shows when the transcript is built again, as after a rotation. */
    initialSelection: Utf16Range? = null,
    selectionClearGeneration: Int = 0,
    onSelectionChange: (ReaderTextSelection?) -> Unit = {},
    onSelectionBegan: () -> Unit = {},
    /** How much of the bottom, footer included, the host's selection dock covers. */
    coveredBottom: Dp = 0.dp,
    colors: ReaderColors = ReaderColors.fromTheme(),
) {
    val density = LocalDensity.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val layoutDirection = LocalLayoutDirection.current
    val scope = rememberCoroutineScope()
    val registry = remember(text.text) { TranscriptGeometryRegistry() }
    val controller = remember(text.text) {
        TranscriptSelectionController(text.text, vocabulary.language, initialSelection?.takeIf { it.isValidIn(text.text) })
    }
    val state = remember(text.text) { PagedTranscriptState(controller.range?.location ?: initialReadingOffset ?: 0) }
    val latestSelectionChange by rememberUpdatedState(onSelectionChange)
    val latestSelectionBegan by rememberUpdatedState(onSelectionBegan)
    val latestFollowingChanged by rememberUpdatedState(onFollowingChanged)
    val latestReadingOffsetChanged by rememberUpdatedState(onReadingOffsetChanged)
    val latestPageVisible by rememberUpdatedState(onPageVisible)
    val latestAllowManualTurn by rememberUpdatedState(allowManualTurn)
    val latestAudioOffset by rememberUpdatedState(audioOffset.takeIf { following })
    controller.language = vocabulary.language
    controller.onSelectionChange = { range -> latestSelectionChange(ReaderSelections.selection(text, range, vocabulary.language)) }
    controller.onSelectionBegan = { latestSelectionBegan() }
    controller.onManualStart = { latestFollowingChanged(false) }

    var layout by remember(text.text) { mutableStateOf<PagedLayout?>(null) }
    val translatedRanges = remember(translations) { translations.map { it.range } }

    fun pageVisible(current: List<Utf16Range>, index: Int, newVisit: Boolean) {
        latestPageVisible?.invoke(current[index], newVisit, BookTextPagination.lookahead(current, index))
    }

    /** Turns to `destination` as the reader asked (footer, edge hold, TalkBack): following stops. */
    suspend fun move(destination: Int): Boolean {
        val current = layout ?: return false
        if (destination !in current.pages.indices || destination == current.pager.targetPage) return false
        if (!latestAllowManualTurn()) return false
        latestFollowingChanged(false)
        state.readingOffset = current.pages[destination].location
        latestReadingOffsetChanged(state.readingOffset)
        current.pager.animateScrollToPage(destination)
        return true
    }

    ClearSelectionEffect(controller, selectionClearGeneration)
    LaunchedEffect(following) { if (following) controller.clear() }
    LaunchedEffect(layout) {
        val current = layout ?: return@LaunchedEffect
        launch {
            current.pager.interactionSource.interactions.collect { interaction ->
                if (interaction is DragInteraction.Start) latestFollowingChanged(false)
            }
        }
        var shown = current.pager.settledPage
        pageVisible(current.pages, shown, false)
        snapshotFlow { current.pager.settledPage }.collect { index ->
            if (index == shown || index !in current.pages.indices) return@collect
            shown = index
            // A turn from the footer or by the audio has recorded its place already; any other page was swiped to.
            if (BookTextPagination.page(state.readingOffset, current.pages) != index) {
                state.readingOffset = current.pages[index].location
                latestReadingOffsetChanged(state.readingOffset)
            }
            pageVisible(current.pages, index, true)
        }
    }
    LaunchedEffect(following, followGeneration, audioOffset, layout) {
        val current = layout ?: return@LaunchedEffect
        if (!following || audioOffset == null) return@LaunchedEffect
        state.readingOffset = audioOffset
        latestReadingOffsetChanged(audioOffset)
        current.pager.animateScrollToPage(BookTextPagination.page(audioOffset, current.pages))
    }

    val host = remember(registry, controller, state) {
        TranscriptGestureHost(
            geometry = { layout?.let { registry.pages[it.pager.settledPage] } },
            visibleRange = { layout?.let { it.pages.getOrNull(it.pager.settledPage) } },
            enabled = { layout?.pager?.isScrollInProgress == false },
            turnPage = { direction, completion ->
                scope.launch { if (move((layout?.pager?.targetPage ?: 0) + direction)) completion() }
            },
            revealOffset = { offset ->
                val current = layout?.pages ?: return@TranscriptGestureHost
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
        val translationStyle = ReadingTypography.translationStyle(fontScale, colors.translation)
        // "Two columns" needs room for both: narrower readers draw it under the sentence.
        val mode = when {
            parallelText == ParallelTextMode.COLUMNS && maxWidth < ParallelTextLayout.COLUMNS_MIN_WIDTH_DP.dp ->
                ParallelTextMode.UNDER
            else -> parallelText
        }
        val key = PageLayoutKey(
            text = text.text,
            timed = text.timed,
            widthPx = with(density) { maxWidth.roundToPx() },
            heightPx = with(density) { pageHeight.roundToPx() },
            fontScale = fontScale,
            density = density.density,
            mode = if (mode.drawsOnPage) mode else ParallelTextMode.OFF,
            layoutRevision = if (mode.drawsOnPage) layoutRevision else 0,
        )
        LaunchedEffect(key) {
            if (key.widthPx <= 0 || key.heightPx <= 0) return@LaunchedEffect
            val availableWidth = with(density) { (maxWidth - margin * 2).roundToPx() }
            val availableHeight =
                with(
                    density,
                ) { (pageHeight - ReadingTypography.topInset - ReadingTypography.pageBottomInset).roundToPx() }
            val metrics = with(density) {
                ParallelTextMetrics(
                    widthPx = availableWidth,
                    blockSpacingPx = ReadingTypography.blockSpacing.roundToPx(),
                    translationSpacingPx = ReadingTypography.translationSpacing.roundToPx(),
                    columnGapPx = ReadingTypography.columnGap.roundToPx(),
                )
            }
            val phrases = BookTextPagination.phrases(text, vocabulary.language)
            val (pages, plan) = withContext(Dispatchers.Default) {
                val measurer = TextMeasurer(fontFamilyResolver, density, layoutDirection, cacheSize = 0)
                if (key.mode.drawsOnPage) {
                    val paragraphs = ComposeParagraphMeasurer(measurer, style, translationStyle)
                    val plan = ParallelTextLayout.plan(
                        key.mode,
                        text.text,
                        translations,
                        metrics,
                        paragraphs,
                    ) { !isActive }
                    val ranges = ParallelTextPagination.ranges(
                        text.text.length,
                        plan.blocks,
                        metrics.blockSpacingPx,
                        availableHeight,
                    ) { !isActive }
                    ranges to plan
                } else {
                    val pageMeasurer = ComposePageMeasurer(measurer, style, availableWidth, availableHeight)
                    BookTextPagination.ranges(text.text, pageMeasurer, phrases, isCancelled = { !isActive }) to null
                }
            }
            ensureActive()
            if (pages.isEmpty()) return@LaunchedEffect
            val place = latestAudioOffset ?: state.readingOffset
            layout = PagedLayout(pages, plan, BookTextPagination.page(place, pages))
        }
        val current = layout
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (current == null) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("reader.pages.loading"))
                } else {
                    TranscriptGestureLayer(controller, host, colors, coveredBottom = coveredBottom - FOOTER_HEIGHT) {
                        // A new pagination is a new pager: nothing of the old one's scrolling can reach it.
                        key(current) {
                            HorizontalPager(
                                state = current.pager,
                                beyondViewportPageCount = 1,
                                key = { current.pages[it].location },
                                modifier = Modifier.fillMaxSize().testTag("reader.pages"),
                            ) { index ->
                                TranscriptPage(
                                    text = text,
                                    range = current.pages[index],
                                    index = index,
                                    style = style,
                                    translationStyle = translationStyle,
                                    colors = colors,
                                    registry = registry,
                                    margin = margin,
                                    vocabulary = vocabulary,
                                    translatedSentences = translatedRanges,
                                    plan = current.plan,
                                    revealedEnd = revealedEnd,
                                    activeCue = activeCue,
                                    differentiateWithoutColor = differentiateWithoutColor,
                                    selection = { controller.range },
                                )
                            }
                        }
                    }
                }
            }
            val page = current?.pager?.targetPage ?: 0
            val audioPage = if (current == null || audioOffset == null) {
                null
            } else {
                BookTextPagination.page(audioOffset, current.pages)
            }
            PageFooter(
                page = page,
                count = current?.pages?.size ?: 0,
                showsFollow = showsFollow,
                followOffered = !following && page != audioPage,
                onFollowAudio = onFollowAudio,
                onPrevious = { scope.launch { move((layout?.pager?.targetPage ?: 0) - 1) } },
                onNext = { scope.launch { move((layout?.pager?.targetPage ?: 0) + 1) } },
            )
        }
    }
}

/** One row: previous, "N / M", "Follow audio" for timed text, next; 44 dp so the buttons stay touchable. */
private val FOOTER_HEIGHT = 44.dp

/**
 * One pagination: the page ranges, in the `under` and `columns` modes the plan they were built from, and the pager
 * that shows them, already on [firstPage].
 */
private class PagedLayout(val pages: List<Utf16Range>, val plan: ParallelTextPlan?, firstPage: Int) {
    val pager = PagerState(currentPage = firstPage) { pages.size }
}

/** The place on screen, kept across paginations; it must not trigger recomposition. */
private class PagedTranscriptState(var readingOffset: Int)

/**
 * One page: the range's text at the page insets, scrollable only when an oversized cue (or sentence block)
 * overflows the page. With a [plan] the page is the blocks that start in the range, each its own
 * `TranscriptTextBlock` with the translation under it (`under`) or in the right column (`columns`).
 */
@Composable
private fun TranscriptPage(
    text: ReaderText,
    range: Utf16Range,
    index: Int,
    style: TextStyle,
    translationStyle: TextStyle,
    colors: ReaderColors,
    registry: TranscriptGeometryRegistry,
    margin: Dp,
    vocabulary: ReaderVocabulary,
    translatedSentences: List<Utf16Range>,
    plan: ParallelTextPlan?,
    revealedEnd: Int?,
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
        val blocks = plan?.blocksIn(range).orEmpty()
        if (plan == null || blocks.isEmpty()) {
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
            return@Column
        }
        blocks.forEachIndexed { blockIndex, block ->
            if (blockIndex > 0) Spacer(Modifier.height(ReadingTypography.blockSpacing))
            val sentence: @Composable (Modifier) -> Unit = { blockModifier ->
                TranscriptTextBlock(
                    text = block.range.substring(text.text),
                    base = block.range.location,
                    style = style,
                    colors = colors,
                    registry = registry,
                    pageIndex = index,
                    decorations = { decorationsState.value },
                    selection = selection,
                    modifier = blockModifier,
                    blockIndex = blockIndex,
                )
            }
            val translation = block.translation?.let { text ->
                if (revealedEnd != null && block.range.location >= revealedEnd) ParallelTextLayout.PLACEHOLDER else text
            }
            if (plan.mode == ParallelTextMode.COLUMNS) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    sentence(Modifier.fillMaxWidth(ParallelTextLayout.LEFT_COLUMN_FRACTION))
                    Spacer(Modifier.width(ReadingTypography.columnGap))
                    if (translation != null) {
                        SentenceTranslation(
                            translation,
                            translationStyle,
                            block.translationHeightPx,
                            Modifier.weight(1f),
                        )
                    }
                }
            } else {
                sentence(Modifier.fillMaxWidth())
                if (translation != null) {
                    Spacer(Modifier.height(ReadingTypography.translationSpacing))
                    SentenceTranslation(
                        translation,
                        translationStyle,
                        block.translationHeightPx,
                        Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** The translation of one sentence; the reserved height stays when "Audio first" shows the placeholder. */
@Composable
private fun SentenceTranslation(text: String, style: TextStyle, reservedHeightPx: Int, modifier: Modifier) {
    val density = LocalDensity.current
    BasicText(
        text = text,
        style = style,
        modifier = modifier
            .heightIn(min = with(density) { reservedHeightPx.toDp() })
            .testTag("reader.translation"),
    )
}

/**
 * The arrows keep their place at both edges whatever the font scale: the counter and "Follow audio" share the
 * middle, and the button's label ellipsizes when the two do not fit between the arrows.
 */
@Composable
private fun PageFooter(
    page: Int,
    count: Int,
    showsFollow: Boolean,
    followOffered: Boolean,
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
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.reader_page_of, page + 1, count),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.testTag("reader.page-number"),
            )
            if (showsFollow) {
                FollowAudioButton(
                    visible = followOffered,
                    onClick = onFollowAudio ?: {},
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
        IconButton(onClick = onNext, enabled = page < count - 1, modifier = Modifier.testTag("reader.page-next")) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.reader_next_page),
            )
        }
    }
}

/** "Follow audio": hidden, not removed, while there is nothing to offer, so the layout does not jump. */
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
        Text(stringResource(R.string.reader_follow_audio), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
