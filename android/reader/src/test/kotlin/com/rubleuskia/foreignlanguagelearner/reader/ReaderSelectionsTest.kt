package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderSelectionsTest {
    @Test
    fun contextHoldsThePreviousCurrentAndNextSentence() {
        val text = "First sentence here. Second one has the word. Third follows it. Fourth is far."
        val word = Utf16Range.of(text, "word")!!
        val context = requireNotNull(ReaderSelections.context(text, word))
        // The next sentence stops before its own full stop, as on iOS.
        assertEquals("First sentence here. Second one has the word. Third follows it", context.text)
        assertEquals("word", context.selection.substring(context.text))
    }

    @Test
    fun neighbouringSentencesAreLimitedToFifteenWords() {
        val before = (1..20).joinToString(" ") { "b$it" } + "."
        val after = (1..20).joinToString(" ") { "A$it" } + "."
        val text = "$before Target sentence. $after"
        val context = requireNotNull(ReaderSelections.context(text, Utf16Range.of(text, "Target")!!))
        val expectedBefore = (6..20).joinToString(" ") { "b$it" } + "."
        val expectedAfter = (1..15).joinToString(" ") { "A$it" }
        assertEquals("$expectedBefore Target sentence. $expectedAfter", context.text)
        assertEquals("Target", context.selection.substring(context.text))
    }

    @Test
    fun contextOfTheFirstSentenceHasNoPrefixAndKeepsOffsets() {
        val text = "Only sentence without a break"
        val context = requireNotNull(ReaderSelections.context(text, Utf16Range.of(text, "without")!!))
        assertEquals(text, context.text)
        assertEquals(Utf16Range.of(text, "without"), context.selection)
        assertNull(ReaderSelections.context(text, Utf16Range(0, 0)))
        assertNull(ReaderSelections.context(text, Utf16Range(text.length, 1)))
    }

    @Test
    fun selectionExpandsToWordsAndReportsTheCue() {
        val document = TranscriptDocument(
            listOf(TranscriptSegment(0.0, 1.0, "Hello\nworld"), TranscriptSegment(1.0, 2.0, "Next phrase.")),
        )
        val readerText = ReaderText.of(document)
        val partial = Utf16Range(Utf16Range.of(readerText.text, "phrase")!!.location + 2, 2)
        val selection = requireNotNull(ReaderSelections.selection(readerText, partial, "en"))
        assertEquals("phrase", selection.text)
        assertEquals(1, selection.segment)
        assertEquals("phrase", selection.context?.selection?.substring(selection.context!!.text))
        assertNull(ReaderSelections.selection(readerText, Utf16Range.of(readerText.text, " ")!!, "en"))
        assertNull(ReaderSelections.selection(readerText, null, "en"))
    }

    @Test
    fun readingTextReplacesCueNewlinesButKeepsOffsetsAndParagraphsOfUntimedText() {
        val timed = TranscriptDocument(
            listOf(TranscriptSegment(0.0, 2.0, "Hello\nworld 🌍"), TranscriptSegment(2.0, 4.0, "Next")),
        )
        val text = ReaderText.of(timed)
        assertEquals(false, text.text.contains('\n'))
        assertEquals(timed.text.length, text.text.length)
        assertEquals(1, text.cue(timed.ranges[1].location))
        assertNull(text.cue(timed.ranges[0].end))
        val untimed = TranscriptDocument(listOf(TranscriptSegment(text = "First paragraph.\n\nSecond paragraph.")))
        assertEquals(untimed.text, ReaderText.of(untimed).text)
        assertEquals(false, ReaderText.of(untimed).timed)
    }
}
