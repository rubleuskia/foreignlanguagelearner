package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The place a transcript opens at, keeps and reports, in both layouts of a chapter with audio. Every check reads
 * the text on the screen: the page counter was right all the time the wrong page was shown (AND2-03, R2-AND2-01).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TranscriptPlaceTest {
    /** The pages are computed off the main thread; with this dispatcher they come back on the test's, as in the app. */
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())

    private val text = ReaderText.of(sampleDocument())
    private var vertical by mutableStateOf(false)
    private var fontScale by mutableDoubleStateOf(1.0)
    private var screen by mutableIntStateOf(0)
    private var following by mutableStateOf(true)
    private var audioCue by mutableIntStateOf(MIDDLE)
    private var selected by mutableStateOf<ReaderTextSelection?>(null)
    private var covered by mutableStateOf(0.dp)
    private var place: Int? = null

    @Test
    fun aRotationOrANewTextSizeKeepsTheAudiosPageOnTheScreen() {
        open()
        assertPhraseDisplayed(MIDDLE)
        screen += 1
        awaitText()
        assertPhraseDisplayed(MIDDLE)
        fontScale = LARGER_FONT
        settle()
        awaitText()
        assertPhraseDisplayed(MIDDLE)
    }

    @Test
    fun goingFromTheVerticalLayoutToPagesShowsTheAudiosPage() {
        vertical = true
        open()
        assertPhraseVisibleInTheScroller(MIDDLE)
        vertical = false
        awaitText()
        assertPhraseDisplayed(MIDDLE)
    }

    @Test
    fun thePageTheReaderTurnedToComesBackWhileTheAudioStandsElsewhere() {
        open()
        repeat(2) {
            compose.onNodeWithTag("reader.page-next").performClick()
            settle()
        }
        val left = checkNotNull(place)
        assertTrue("The reader's page is after the audio's", left > text.cues[MIDDLE].location)
        screen += 1
        awaitText()
        assertPhraseDisplayed(phraseAt(left))
    }

    /** R2-PAR-07: on the audio's own page there is nothing to go back to. */
    @Test
    fun followAudioIsOfferedOnlyAwayFromTheAudiosPage() {
        following = false
        place = text.cues[MIDDLE].location
        open()
        assertPhraseDisplayed(MIDDLE)
        compose.onNodeWithTag("reader.follow-audio").assertIsNotEnabled()
        compose.onNodeWithTag("reader.page-next").performClick()
        settle()
        compose.onNodeWithTag("reader.follow-audio").assertIsEnabled()
        compose.onNodeWithTag("reader.follow-audio").performClick()
        settle()
        assertPhraseDisplayed(MIDDLE)
    }

    /** R3-AND2-06: the same in the scrolling text, where a cleared selection leaves the audio's phrase on the screen. */
    @Test
    fun followAudioIsOfferedInTheScrollingTextOnlyWhenTheAudiosPhraseIsOffTheScreen() {
        vertical = true
        open()
        following = false
        settle()
        assertPhraseVisibleInTheScroller(MIDDLE)
        compose.onNodeWithTag("reader.follow-audio").assertIsNotEnabled()
        audioCue = LAST
        settle()
        compose.onNodeWithTag("reader.follow-audio").assertIsEnabled()
        audioCue = MIDDLE
        settle()
        compose.onNodeWithTag("reader.follow-audio").assertIsNotEnabled()
        compose.onNodeWithTag("reader.scroll").performTouchInput { repeat(2) { swipe(topCenter, bottomCenter) } }
        settle()
        compose.onNodeWithTag("reader.follow-audio").assertIsEnabled()
        compose.onNodeWithTag("reader.follow-audio").performClick()
        settle()
        assertPhraseVisibleInTheScroller(MIDDLE)
    }

    @Test
    fun theVerticalLayoutOpensAtThePlaceTheReaderLeftUnlessItFollowsTheAudio() {
        vertical = true
        following = false
        place = text.cues[LAST - 2].location
        open()
        assertPhraseVisibleInTheScroller(LAST - 2)
        following = true
        settle()
        assertPhraseVisibleInTheScroller(MIDDLE)
        assertTrue("The scroll by the audio is reported too", checkNotNull(place) <= text.cues[MIDDLE].location)
        following = false
        place = 0
        screen += 1
        awaitText()
        assertPhraseVisibleInTheScroller(0)
    }

    /** R2-AND2-05: after a rotation the dock's selection is still selected in the text and grows by a neighbour. */
    @Test
    fun aSelectionSurvivesARotation() {
        following = false
        open()
        tapWord("alpha0")
        assertEquals("alpha0", selected?.text)
        screen += 1
        awaitText()
        compose.onNodeWithTag("reader.selection.start").assertIsDisplayed()
        assertEquals("alpha0", selected?.text)
        tapWord("beta0")
        assertEquals("alpha0 beta0", selected?.text)
    }

    /** R2-AND2-05: the handles stand at the selected word wherever the scrolling text puts it, not where it was. */
    @Test
    fun theHandlesStayAtTheWordOfAScrolledText() {
        vertical = true
        following = false
        place = text.cues[MIDDLE].location
        open()
        val word = "alpha$MIDDLE"
        tapWord(word)
        assertHandlesAt(word)
        screen += 1
        awaitText()
        assertPhraseVisibleInTheScroller(MIDDLE)
        assertHandlesAt(word)
        val before = lineBottom(word)
        compose.onNodeWithTag("reader.scroll").performTouchInput { swipe(center, center + Offset(0f, center.y / 2)) }
        settle()
        assertTrue("The text has moved", lineBottom(word) > before + 1)
        assertHandlesAt(word)
    }

    /** The other orientation shows less text from the same place: the selected word must be in it all the same. */
    @Test
    fun aRotationBringsTheSelectedWordOntoTheScreen() {
        vertical = true
        following = false
        place = text.cues[MIDDLE].location
        open()
        tapWord("alpha$MIDDLE")
        place = 0
        screen += 1
        awaitText()
        assertHandlesAt("alpha$MIDDLE")
        assertTrue(lineBottom("alpha$MIDDLE") <= with(compose.density) { HEIGHT.toPx() })
        assertEquals("The place itself stays", 0, place)
        compose.onNodeWithTag("reader.scroll").performTouchInput { swipe(topCenter, bottomCenter) }
        settle()
        compose.onNodeWithTag("reader.selection.end").assertDoesNotExist()
    }

    /** AND2-02 after a rotation: the place is restored first, then the selected line moves above the dock. */
    @Test
    fun aSelectedLineOfAScrolledTextIsAboveTheDockAfterARotation() {
        vertical = true
        following = false
        place = text.cues[MIDDLE].location
        open()
        val top = lineBottom("Phrase $MIDDLE:")
        val word = (0..LAST).map { "alpha$it" }
            .last { lineBottom(it) - top < with(compose.density) { (HEIGHT - FOLLOW_ROOM).toPx() } }
        tapWord(word)
        covered = COVERED
        settle()
        val limit = with(compose.density) { (HEIGHT - COVERED).toPx() }
        assertTrue("$word: ${lineBottom(word)} / $limit", lineBottom(word) <= limit)
        screen += 1
        awaitText()
        assertTrue("$word after the rotation: ${lineBottom(word)} / $limit", lineBottom(word) <= limit)
        assertHandlesAt(word)
    }

    /** AND2-02: the dock grows over the last lines, so the text moves up until the selected line is above it. */
    @Test
    fun aSelectedLastLineMovesAboveTheDock() {
        following = false
        open()
        val page = visiblePage()
        val pageText = layout(page).layoutInput.text.text
        val word = Regex("gamma\\d+").findAll(pageText).last().value
        val before = lineBottom(word)
        tapWord(word)
        covered = COVERED
        settle()
        val limit = with(compose.density) { (HEIGHT - COVERED).toPx() }
        assertTrue("The line was under the dock: $before / $limit", before > limit)
        assertTrue("The line is above the dock: ${lineBottom(word)} / $limit", lineBottom(word) <= limit)
        assertTrue(compose.onNodeWithTag("reader.selection.end").getBoundsInRoot().top < HEIGHT - COVERED)
        covered = 0.dp
        settle()
        assertEquals(before, lineBottom(word), 1f)
    }

    private fun open() {
        compose.setContent {
            MaterialTheme { Box(Modifier.size(WIDTH, HEIGHT)) { key(screen) { Transcript() } } }
        }
        awaitText()
    }

    /** While following, the host has no place to give: where the audio stands is enough to open at. */
    @Composable
    private fun Transcript() {
        val audioOffset = text.cues[audioCue].location
        val initial = place.takeUnless { following }
        // As after a rotation, when the dock was closed several times in this visit.
        val generation = 2
        if (vertical) {
            VerticalTranscript(
                text = text,
                fontScale = fontScale,
                vocabulary = ReaderVocabulary(language = "en"),
                audioOffset = audioOffset,
                following = following,
                onFollowingChanged = { following = it },
                onFollowAudio = { following = true },
                initialReadingOffset = initial,
                onReadingOffsetChanged = { place = it },
                initialSelection = selected?.range,
                selectionClearGeneration = generation,
                onSelectionChange = { selected = it },
                coveredBottom = covered,
            )
        } else {
            BookPagedTranscript(
                text = text,
                fontScale = fontScale,
                vocabulary = ReaderVocabulary(language = "en"),
                audioOffset = audioOffset,
                following = following,
                onFollowingChanged = { following = it },
                onFollowAudio = { following = true },
                initialReadingOffset = initial,
                onReadingOffsetChanged = { place = it },
                initialSelection = selected?.range,
                selectionClearGeneration = generation,
                onSelectionChange = { selected = it },
                coveredBottom = covered,
            )
        }
    }

    /** Runs the effects queued on the test dispatcher, and the animations they start, to their end. */
    private fun settle() {
        compose.mainClock.advanceTimeBy(SETTLE_MILLIS)
        compose.waitForIdle()
    }

    private fun awaitText() {
        compose.waitUntil(LAYOUT_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag("reader.transcript").fetchSemanticsNodes().isNotEmpty()
        }
        settle()
    }

    private fun assertPhraseDisplayed(index: Int) {
        compose.onAllNodesWithTag("reader.transcript")
            .filterToOne(hasText("Phrase $index:", substring = true))
            .assertIsDisplayed()
    }

    private fun assertPhraseVisibleInTheScroller(index: Int) {
        val node = compose.onNodeWithTag("reader.transcript")
        val line = layout(node).run { getLineForOffset(text.cues[index].location) }
        val top = layout(node).getLineTop(line) + node.fetchSemanticsNode().positionInRoot.y
        val height = with(compose.density) { HEIGHT.toPx() }
        assertTrue("Phrase $index is at $top of $height", top > -1f && top < height)
    }

    private fun phraseAt(offset: Int): Int = text.cues.indexOfFirst { offset < it.end }

    /** The page on the screen; the pager keeps its neighbours composed. */
    private fun visiblePage(): SemanticsNodeInteraction {
        val nodes = compose.onAllNodesWithTag("reader.transcript")
        val index = nodes.fetchSemanticsNodes().indexOfFirst { it.positionInRoot.x in 0f..it.size.width.toFloat() }
        return nodes[index]
    }

    private fun layout(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.first()
    }

    private fun lineBottom(word: String): Float {
        val page = visiblePage()
        val layout = layout(page)
        val line = layout.getLineForOffset(layout.layoutInput.text.text.indexOf(word))
        return page.fetchSemanticsNode().positionInRoot.y + layout.getLineBottom(line)
    }

    /** The end handle is centred on the bottom of the caret after the word. */
    private fun assertHandlesAt(word: String) {
        val handle = compose.onNodeWithTag("reader.selection.end").getBoundsInRoot()
        val middle = with(compose.density) { ((handle.top + handle.bottom) / 2).toPx() }
        assertEquals("The end handle of $word", lineBottom(word), middle, HANDLE_TOLERANCE)
    }

    private fun tapWord(word: String) {
        val page = visiblePage()
        val layout = layout(page)
        val box = layout.getBoundingBox(layout.layoutInput.text.text.indexOf(word) + 1)
        val target = page.fetchSemanticsNode().positionInRoot + box.center
        compose.onRoot().performTouchInput { click(target) }
        settle()
    }
}

private fun sampleDocument() = TranscriptDocument(
    (0..LAST).map {
        val words = "a word in context ".repeat(WORDS_PER_CUE)
        TranscriptSegment(it.toDouble(), it + 1.0, "Phrase $it: alpha$it beta$it ${words}gamma$it")
    },
)

private const val LAST = 17
private const val MIDDLE = 8
private const val WORDS_PER_CUE = 4
private const val LARGER_FONT = 1.5
private const val HANDLE_TOLERANCE = 4f
private const val SETTLE_MILLIS = 1_000L
private const val LAYOUT_TIMEOUT_MILLIS = 10_000L
private val WIDTH = 360.dp
private val HEIGHT = 440.dp
private val COVERED = 160.dp
private val FOLLOW_ROOM = 90.dp
