package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Following the audio turns to the cue's page even when the first turn is cancelled before its scroll starts:
 * a reopened book restores its position in a burst of cue and layout changes on consecutive frames, and the
 * cue's page must still end up on screen (not only in the page counter).
 */
@RunWith(AndroidJUnit4::class)
class PagedTranscriptFollowTest {
    @get:Rule
    val compose = createComposeRule()

    private val text = ReaderText.of(sampleDocument())
    private var cue by mutableStateOf<Int?>(null)
    private var generation by mutableIntStateOf(0)

    @Test
    fun aCueChangeOnTheFrameAfterPaginationStillTurnsToTheCuesPage() {
        cue = text.cues.lastIndex
        setContent()
        compose.mainClock.autoAdvance = false
        awaitPagesByFrames()
        compose.runOnUiThread { cue = text.cues.lastIndex - 1 }
        compose.mainClock.advanceTimeByFrame()
        finishAndAssertLastPage()
    }

    /** A reopened chapter: the audio stands in its middle and nothing changes after the first pagination. */
    @Test
    fun aChapterOpenedAwayFromItsStartShowsTheTextOfTheAudiosPage() {
        cue = text.cues.size / 2
        setContent()
        compose.waitUntil(LAYOUT_TIMEOUT_MILLIS) { pagesExist() }
        compose.waitForIdle()
        compose.onAllNodesWithTag("reader.transcript")
            .filterToOne(hasText("Phrase ${text.cues.size / 2}:", substring = true))
            .assertIsDisplayed()
    }

    private fun setContent() {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(HARNESS_WIDTH, PAGER_HEIGHT)) {
                    BookPagedTranscript(
                        text = text,
                        vocabulary = ReaderVocabulary(language = "en"),
                        activeCue = cue,
                        following = true,
                        followGeneration = generation,
                        onFollowAudio = {},
                    )
                }
            }
        }
    }

    private fun pagesExist(): Boolean =
        compose.onAllNodesWithTag("reader.transcript").fetchSemanticsNodes().isNotEmpty()

    /** Frame by frame, so the test can act on the very next frame after the pages appeared. */
    private fun awaitPagesByFrames() {
        val deadline = System.currentTimeMillis() + LAYOUT_TIMEOUT_MILLIS
        while (!pagesExist()) {
            check(System.currentTimeMillis() < deadline) { "Pages did not appear" }
            compose.mainClock.advanceTimeByFrame()
            Thread.sleep(FRAME_SLEEP_MILLIS)
        }
    }

    private fun finishAndAssertLastPage() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val pages = pageCount()
        assertTrue("The chapter is paginated into several pages", pages > 1)
        compose.onNodeWithTag("reader.page-number").assertTextEquals("$pages / $pages")
        compose.onAllNodesWithTag("reader.transcript")
            .filterToOne(hasText("Phrase ${text.cues.lastIndex}", substring = true))
            .assertIsDisplayed()
    }

    private fun sampleDocument() = TranscriptDocument(
        (0 until SAMPLE_CUES).map {
            TranscriptSegment(it.toDouble(), it + 1.0, "Phrase $it: " + "a word in context ".repeat(WORDS_PER_CUE))
        },
    )

    private fun pageCount(): Int {
        val label = compose.onNodeWithTag("reader.page-number").fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString { it.text }
        return label.substringAfter("/ ").trim().toInt()
    }
}

private const val SAMPLE_CUES = 12
private const val WORDS_PER_CUE = 4
private const val LAYOUT_TIMEOUT_MILLIS = 10_000L
private const val FRAME_SLEEP_MILLIS = 5L
private val HARNESS_WIDTH = 360.dp
private val PAGER_HEIGHT = 400.dp
