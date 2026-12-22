package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioTiming
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirrors `Tests/Unit/CrossPageSelectionTests.swift`. */
class CrossPageSelectionTest {
    @Test
    fun movingEndAcrossMultiplePagesKeepsOriginalAnchorAndAudioRange() {
        val document = TranscriptDocument(
            listOf(
                TranscriptSegment(0.0, 2.0, "First phrase here."),
                TranscriptSegment(2.0, 4.0, "Second phrase continues."),
                TranscriptSegment(4.0, 6.0, "Third phrase ends."),
            ),
        )
        val text = ReaderText.of(document).text
        val selection = CrossPageSelection(Utf16Range.of(text, "phrase")!!)
        selection.beginDragging(CrossPageSelection.Endpoint.END)
        val third = Utf16Range.of(text, "ends")!!
        selection.extend(third.end, text, "en")
        assertEquals(Utf16Range.of(text, "phrase")!!.location, selection.range.location)
        assertTrue(selection.range.substring(text).contains("Second phrase continues."))
        assertEquals(0.0..6.0, PhraseAudioTiming.range(selection.range, document, 6.0))
        selection.extend(document.ranges[1].location + 6, text, "en")
        assertEquals(0.0..4.0, PhraseAudioTiming.range(selection.range, document, 6.0))
    }

    @Test
    fun movingStartBackAcrossPagesRetainsFixedEndAndUnicodeOffsets() {
        val text = "Żółw 👨‍👩‍👧‍👦 czyta. Другая фраза. Last sentence."
        val selection = CrossPageSelection(Utf16Range.of(text, "sentence")!!)
        val end = selection.range.end
        selection.beginDragging(CrossPageSelection.Endpoint.START)
        selection.extend(0, text, "en")
        assertEquals(0, selection.range.location)
        assertEquals(end, selection.range.end)
        assertTrue(selection.range.isValidIn(text))
        assertTrue(selection.range.substring(text).contains("👨‍👩‍👧‍👦"))
    }

    @Test
    fun draggingPastTheOtherHandleReversesDirectionWithoutLosingAnchor() {
        val text = "one two three four five"
        val selection = CrossPageSelection(Utf16Range.of(text, "three")!!)
        selection.beginDragging(CrossPageSelection.Endpoint.END)
        selection.extend(text.length + 100, text, "en")
        assertEquals("three four five", selection.range.substring(text))
        selection.extend(-100, text, "en")
        assertEquals("one two", SwiftText.trimWhitespace(selection.range.substring(text)))
    }
}
