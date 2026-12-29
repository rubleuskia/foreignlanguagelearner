package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The paged reader end to end: pagination with the Compose measurer, a tap selects a word, a
 * neighbouring tap builds the phrase. Shared by the JVM run (Robolectric, native graphics from
 * `robolectric.properties`) and the instrumented run on a device.
 */
@RunWith(AndroidJUnit4::class)
class PagedTranscriptSelectionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun tappingTwoNeighbouringWordsShowsThePhraseInTheDock() {
        val text = ReaderText.of(sampleDocument())
        val model = ReaderSelectionModel()
        var visited = 0
        compose.setContent { Harness(text, model) { visited += 1 } }
        compose.waitUntil(timeoutMillis = LAYOUT_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag("reader.transcript").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("reader.page-number").assertTextEquals("1 / ${pageCount()}")
        assertTrue("The chapter is paginated into several pages", pageCount() > 1)
        assertTrue(visited >= 1)

        val page = compose.onAllNodesWithTag("reader.transcript").filterToOne(hasText("Phrase 0", substring = true))
        val pageText = text.text.substring(0, pageTextLength(page))
        tapWord(page, pageText.indexOf("word"))
        compose.onNodeWithTag("reader.selection.text").assertTextEquals("word")
        tapWord(page, pageText.indexOf("in", pageText.indexOf("word")))
        compose.onNodeWithTag("reader.selection.text").assertTextEquals("word in")

        compose.onNodeWithTag("reader.selection.close").performTouchInput { click() }
        compose.onAllNodesWithTag("reader.selection.dock").assertCountEquals(0)
    }

    /** A 360 × 400 dp pager with the dock below it, wired as the reader screen will wire them. */
    @Composable
    private fun Harness(text: ReaderText, model: ReaderSelectionModel, onPageVisible: () -> Unit) {
        MaterialTheme {
            var clearGeneration by remember { mutableStateOf(0) }
            Column(Modifier.size(HARNESS_WIDTH, HARNESS_HEIGHT)) {
                Box(Modifier.size(HARNESS_WIDTH, PAGER_HEIGHT)) {
                    BookPagedTranscript(
                        text = text,
                        vocabulary = ReaderVocabulary(language = "en"),
                        onPageVisible = { _, _, _ -> onPageVisible() },
                        selectionClearGeneration = clearGeneration,
                        onSelectionChange = model::update,
                    )
                }
                model.selection?.let { selection ->
                    ReaderSelectionDock(
                        selection = selection,
                        quickTranslation = QuickTranslation(),
                        inDictionary = false,
                        canAdd = true,
                        audio = null,
                        onAdd = {},
                        onExplain = {},
                        onListen = {},
                        onSentence = {},
                        onCopy = {},
                        onDownloadLanguages = {},
                        onClose = {
                            model.clear()
                            clearGeneration = model.clearGeneration
                        },
                    )
                }
            }
        }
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

    private fun pageTextLength(node: SemanticsNodeInteraction): Int = layout(node).layoutInput.text.length

    private fun layout(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.first()
    }

    private fun tapWord(page: SemanticsNodeInteraction, offset: Int) {
        val layout = layout(page)
        val box = layout.getBoundingBox(offset + 1)
        val origin = page.fetchSemanticsNode().positionInRoot
        val target = Offset(origin.x + box.center.x, origin.y + box.center.y)
        compose.onRoot().performTouchInput { click(target) }
        compose.waitForIdle()
    }
}

private const val SAMPLE_CUES = 12
private const val WORDS_PER_CUE = 4
private const val LAYOUT_TIMEOUT_MILLIS = 10_000L
private val HARNESS_WIDTH = 360.dp
private val HARNESS_HEIGHT = 560.dp
private val PAGER_HEIGHT = 400.dp
