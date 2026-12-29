package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The "Under the sentence" mode end to end: a page is several sentence blocks with translations between them, a
 * tap in the second block selects the right word, and "Audio first" draws the placeholder past the narrator.
 */
@RunWith(AndroidJUnit4::class)
class ParallelTextSelectionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aTapInTheSecondBlockSelectsItsWordAndTranslationsSitUnderTheSentences() {
        val text = ReaderText.of(sampleDocument())
        val sentences = ParallelTextLayout.blockRanges(text)
        val translations = sentences.take(2).map { TranslatedSentence(it, "Перевод предложения.") }
        val model = ReaderSelectionModel()
        compose.setContent { Harness(text, model, translations, revealedEnd = sentences[1].location) }
        compose.waitUntil(timeoutMillis = LAYOUT_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag("reader.transcript").fetchSemanticsNodes().size >= 2
        }
        val blocks = compose.onAllNodesWithTag("reader.transcript")
        assertTrue("The first page holds several sentence blocks", blocks.fetchSemanticsNodes().size >= 2)
        assertEquals(sentences[0].substring(text.text), layout(blocks[0]).layoutInput.text.text)
        assertEquals(sentences[1].substring(text.text), layout(blocks[1]).layoutInput.text.text)
        // The first sentence was heard, the second not yet: its translation is the placeholder.
        val drawn = compose.onAllNodesWithTag("reader.translation")
        drawn.assertCountEquals(2)
        drawn[0].assertTextEquals("Перевод предложения.")
        drawn[1].assertTextEquals(ParallelTextLayout.PLACEHOLDER)

        val second = sentences[1].substring(text.text)
        tapWord(blocks[1], second.indexOf("drugie"))
        compose.onNodeWithTag("reader.selection.text").assertTextEquals("drugie")
        assertEquals(sentences[1].location + second.indexOf("drugie"), model.selection?.range?.location)
    }

    @Composable
    private fun Harness(
        text: ReaderText,
        model: ReaderSelectionModel,
        translations: List<TranslatedSentence>,
        revealedEnd: Int?,
    ) {
        MaterialTheme {
            Column(Modifier.size(HARNESS_WIDTH, HARNESS_HEIGHT)) {
                Box(Modifier.size(HARNESS_WIDTH, PAGER_HEIGHT)) {
                    BookPagedTranscript(
                        text = text,
                        vocabulary = ReaderVocabulary(language = "pl"),
                        translations = translations,
                        parallelText = ParallelTextMode.UNDER,
                        revealedEnd = revealedEnd,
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
                        onClose = {},
                    )
                }
            }
        }
    }

    private fun sampleDocument() = TranscriptDocument(
        (0 until SAMPLE_CUES).map {
            TranscriptSegment(it.toDouble(), it + 1.0, "To jest ${ORDINALS[it % ORDINALS.size]} zdanie numer $it.")
        },
    )

    private fun layout(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.first()
    }

    private fun tapWord(block: SemanticsNodeInteraction, offset: Int) {
        val box = layout(block).getBoundingBox(offset + 1)
        val origin = block.fetchSemanticsNode().positionInRoot
        compose.onRoot().performTouchInput { click(Offset(origin.x + box.center.x, origin.y + box.center.y)) }
        compose.waitForIdle()
    }
}

private val ORDINALS = listOf("pierwsze", "drugie", "trzecie", "czwarte")
private const val SAMPLE_CUES = 16
private const val LAYOUT_TIMEOUT_MILLIS = 10_000L
private val HARNESS_WIDTH = 360.dp
private val HARNESS_HEIGHT = 560.dp
private val PAGER_HEIGHT = 400.dp
