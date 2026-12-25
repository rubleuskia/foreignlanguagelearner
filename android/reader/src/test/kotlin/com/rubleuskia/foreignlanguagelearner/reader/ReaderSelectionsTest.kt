package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.learning.SelectionPassage
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderSelectionsTest {
    private fun context(text: String, selection: Utf16Range): SelectionContext? =
        SelectionPassage.around(selection, text, ReaderText(text).sentences)

    @Test
    fun contextHoldsThePreviousCurrentAndNextSentence() {
        val text = "First sentence here. Second one has the word. Third follows it. Fourth is far."
        val word = Utf16Range.of(text, "word")!!
        val context = requireNotNull(context(text, word))
        assertEquals("First sentence here. Second one has the word. Third follows it.", context.text)
        assertEquals("word", context.selection.substring(context.text))
    }

    @Test
    fun neighbouringSentencesAreLimitedToFifteenWords() {
        val before = (1..20).joinToString(" ") { "b$it" } + "."
        val after = (1..20).joinToString(" ") { "A$it" } + "."
        val text = "$before Target sentence. $after"
        val context = requireNotNull(context(text, Utf16Range.of(text, "Target")!!))
        val expectedBefore = (6..20).joinToString(" ") { "b$it" } + "."
        val expectedAfter = (1..15).joinToString(" ") { "A$it" }
        assertEquals("$expectedBefore Target sentence. $expectedAfter", context.text)
        assertEquals("Target", context.selection.substring(context.text))
    }

    @Test
    fun contextOfTheFirstSentenceHasNoPrefixAndKeepsOffsets() {
        val text = "Only sentence without a break"
        val context = requireNotNull(context(text, Utf16Range.of(text, "without")!!))
        assertEquals(text, context.text)
        assertEquals(Utf16Range.of(text, "without"), context.selection)
        assertNull(context(text, Utf16Range(0, 0)))
        assertNull(context(text, Utf16Range(text.length, 1)))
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

    /** LIVE-01: what a request, the dictionary and the sheets get has no trace of the lines of the subtitles. */
    @Test
    fun aPhraseAcrossCuesAndItsContextHaveNoLineBreaks() {
        val document = TranscriptDocument(
            listOf(
                TranscriptSegment(
                    0.0,
                    2.0,
                    "Mam niebagatelne usprawiedliwienie: ten\ndorosły to mój najlepszy przyjaciel na",
                ),
                TranscriptSegment(2.0, 4.0, "świecie. Mam też drugie."),
            ),
        )
        val phrase = Utf16Range.of(document.text, "na\n\nświecie")!!
        val selection = requireNotNull(ReaderSelections.selection(ReaderText.of(document), phrase, "pl"))
        assertEquals("na świecie", selection.text)
        assertEquals(phrase, selection.range)
        val context = requireNotNull(selection.context)
        assertEquals(
            "Mam niebagatelne usprawiedliwienie: ten dorosły to mój najlepszy przyjaciel na świecie. Mam też drugie.",
            context.text,
        )
        assertEquals("na świecie", context.selection.substring(context.text))
    }
}
