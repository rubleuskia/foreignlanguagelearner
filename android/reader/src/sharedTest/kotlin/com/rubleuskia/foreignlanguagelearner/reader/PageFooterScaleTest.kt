package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** At the largest system font size the footer must still end with a reachable "next page" arrow. */
@RunWith(AndroidJUnit4::class)
class PageFooterScaleTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theNextPageArrowStaysInsideANarrowFooterAtFontScale18() {
        val text = ReaderText.of(sampleDocument())
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = LARGE_FONT_SCALE)) {
                MaterialTheme {
                    Box(Modifier.size(NARROW_WIDTH, PAGER_HEIGHT)) {
                        BookPagedTranscript(
                            text = text,
                            vocabulary = ReaderVocabulary(language = "en"),
                            following = false,
                            onFollowAudio = {},
                        )
                    }
                }
            }
        }
        compose.waitUntil(timeoutMillis = LAYOUT_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag("reader.transcript").fetchSemanticsNodes().isNotEmpty()
        }
        val next = compose.onNodeWithTag("reader.page-next")
        val bounds = next.getBoundsInRoot()
        assertTrue("The arrow must not be pushed past the footer's edge: $bounds", bounds.right <= NARROW_WIDTH)
        assertTrue("The arrow keeps its full width: $bounds", bounds.width >= MIN_TOUCH_TARGET)
        compose.onNodeWithTag("reader.follow-audio").getBoundsInRoot().let { follow ->
            assertTrue("Follow audio ends before the arrow: $follow / $bounds", follow.right <= bounds.left)
        }
        next.performClick()
        compose.onNodeWithTag("reader.page-number").assertTextEquals("2 / ${pageCount()}")
    }

    private fun sampleDocument() = TranscriptDocument(
        (0 until SAMPLE_CUES).map {
            TranscriptSegment(it.toDouble(), it + 1.0, "Phrase $it: " + "a word in context ".repeat(WORDS_PER_CUE))
        },
    )

    private fun pageCount(): Int {
        val label = compose.onNodeWithTag("reader.page-number").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text }
        return label.substringAfter("/ ").trim().toInt()
    }
}

private const val SAMPLE_CUES = 12
private const val WORDS_PER_CUE = 4
private const val LARGE_FONT_SCALE = 1.8f
private const val LAYOUT_TIMEOUT_MILLIS = 10_000L
private val NARROW_WIDTH = 320.dp
private val PAGER_HEIGHT = 400.dp
private val MIN_TOUCH_TARGET = 40.dp
