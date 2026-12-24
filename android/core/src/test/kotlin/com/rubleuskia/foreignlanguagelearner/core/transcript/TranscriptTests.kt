package com.rubleuskia.foreignlanguagelearner.core.transcript

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioTiming
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPart
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPartPlanner
import com.rubleuskia.foreignlanguagelearner.core.library.ReadingProgress
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class TranscriptTests {
    private fun range(text: String, substring: String): Utf16Range = checkNotNull(Utf16Range.of(text, substring))

    @Test
    fun testPhraseAudioUsesOnlySelectedCuesWithoutTrailingPadding() {
        val document = TranscriptDocument(
            segments = listOf(
                TranscriptSegment(start = 1.0, end = 2.0, text = "Dzień dobry."),
                TranscriptSegment(start = 2.1, end = 3.0, text = "Co słychać?"),
                TranscriptSegment(start = 4.0, end = 5.0, text = "Do widzenia."),
            ),
            sourceIndices = listOf(8, 9, 10),
        )
        val first = range(document.text, "dobry")
        assertEquals(1.0..2.0, PhraseAudioTiming.range(first, document, duration = 5.0))
        val spanning = first.union(range(document.text, "Co"))
        assertEquals(1.0..3.0, PhraseAudioTiming.range(spanning, document, duration = 5.0))
        assertNull(PhraseAudioTiming.range(Utf16Range(Utf16Range.NOT_FOUND, 2), document, duration = 5.0))
        assertNull(PhraseAudioTiming.range(first, document, duration = 1.5))
        val untimed = TranscriptDocument(segments = listOf(TranscriptSegment(start = null, end = null, text = "Hello")))
        assertNull(PhraseAudioTiming.range(Utf16Range(0, 5), untimed, duration = 5.0))
    }

    @Test
    fun testSavedPhraseAudioRemovesOnlyRecognizableLegacyPadding() {
        val document = TranscriptDocument(
            segments = listOf(
                TranscriptSegment(start = 1.0, end = 2.0, text = "Dzień dobry."),
                TranscriptSegment(start = 2.1, end = 3.0, text = "Co słychać?"),
            ),
        )
        assertEquals(
            1.0..2.0,
            PhraseAudioTiming.removingLegacyPadding(1.0..2.75, "dobry", firstSegment = 0, document = document),
        )
        assertEquals(
            1.0..3.0,
            PhraseAudioTiming.removingLegacyPadding(1.0..3.75, "dobry. Co", firstSegment = 0, document = document),
        )
        for (text in listOf("missing", "dobry")) {
            // A custom range whose start differs from the cue must remain intact.
            assertEquals(
                1.2..2.75,
                PhraseAudioTiming.removingLegacyPadding(1.2..2.75, text, firstSegment = 0, document = document),
            )
        }
        assertEquals(
            1.0..2.75,
            PhraseAudioTiming.removingLegacyPadding(1.0..2.75, "missing", firstSegment = 0, document = document),
        )
        val repeated =
            TranscriptDocument(segments = listOf(TranscriptSegment(start = 1.0, end = 2.0, text = "tak tak")))
        assertEquals(
            1.0..2.75,
            PhraseAudioTiming.removingLegacyPadding(1.0..2.75, "tak", firstSegment = 0, document = repeated),
        )
    }

    @Test
    fun testSRTParsingSortsSegmentsAndHandlesCRLFAndUnicode() {
        val document = TranscriptParser.parse(
            "\uFEFF2\r\n00:00:03,000 --> 00:00:04,500\r\n世界 🌍\r\n\r\n1\r\n00:00:00,500 --> 00:00:02,000\r\nHello\r\nthere",
            extension = "srt",
        )
        assertEquals(listOf("Hello\nthere", "世界 🌍"), document.segments.map { it.text })
        assertNull(document.activeSegment(0.0))
        assertEquals(0, document.activeSegment(0.5))
        assertNull(document.activeSegment(2.0))
        assertEquals(1, document.activeSegment(3.2))
        assertNull(document.activeSegment(4.5))
        assertNull(document.startedSegment(0.0))
        assertEquals(0, document.startedSegment(2.5), "In a pause the place is still the last phrase")
        assertEquals(1, document.startedSegment(3.2))
        assertEquals(1, document.startedSegment(9.0))
        for ((index, range) in document.ranges.withIndex()) {
            assertEquals(document.segments[index].text, range.substring(document.text))
        }
    }

    @Test
    fun testWebVTTMetadataSettingsAndMarkup() {
        val input = "WEBVTT\n\nNOTE example\nignore this\n\nintro\n00:01.250 --> 00:03.000 align:start\n" +
            "<v Speaker><b>Hello</b> &amp; goodbye\n\n00:04.000 --> 00:05.000\nNext"
        val document = TranscriptParser.parse(input, extension = "vtt")
        assertEquals(2, document.segments.size)
        assertEquals("Hello & goodbye", document.segments[0].text)
        assertEquals(1.25, document.segments[0].start)
    }

    @TestFactory
    fun testInvalidSubtitlesAreRejected(): List<DynamicTest> {
        val name = "testInvalidSubtitlesAreRejected"
        val rejected = TestCases.of(
            name,
            listOf(
                "",
                "1\nmissing times\nHello",
                "1\n00:00:03,000 --> 00:00:01,000\nHello",
                "1\n00:00:00,000 --> 00:00:01,000",
            ),
        ) { input ->
            assertThrows(TranscriptParseException::class.java) { TranscriptParser.parse(input, extension = "srt") }
        }
        val timestamps = TestCases.of(name, listOf("00:61:00.000", "00:00:nan", "00:-1.000")) { text ->
            assertNull(TranscriptParser.timestamp(text), text)
        }
        return rejected + timestamps
    }

    @Test
    fun testWhitespaceBetweenSubtitleBlocks() {
        val document = TranscriptParser.parse(
            "1\n00:00:00,000 --> 00:00:01,000\nFirst\n \t\n2\n00:00:01,000 --> 00:00:02,000\nSecond",
            extension = "srt",
        )
        assertEquals(2, document.segments.size)
    }

    @Test
    fun testPlainTextHasNoInventedTiming() {
        val document = TranscriptParser.parse(" Hello\nworld ", extension = "txt")
        assertEquals("Hello\nworld", document.text)
        assertNull(document.activeSegment(1.0))
    }

    @Test
    fun testSeekBackwardAndOverlappingSegments() {
        val document = TranscriptDocument(
            segments = listOf(
                TranscriptSegment(start = 0.0, end = 5.0, text = "First"),
                TranscriptSegment(start = 2.0, end = 6.0, text = "Second"),
            ),
        )
        assertEquals(1, document.activeSegment(4.0))
        assertEquals(0, document.activeSegment(1.0))
    }

    @Test
    fun testTranscriptDocumentPreservesAbsoluteSourceIndicesForFilteredParts() {
        val document = TranscriptDocument(
            segments = listOf(
                TranscriptSegment(start = 10.0, end = 11.0, text = "Second"),
                TranscriptSegment(start = 11.0, end = 12.0, text = "Third"),
            ),
            sourceIndices = listOf(1, 2),
        )
        assertEquals(listOf(1, 2), document.sourceIndices)
    }

    @Test
    fun testTranscriptRangesUseUTF16Units() {
        val document = TranscriptDocument(
            segments = listOf(TranscriptSegment(text = "👩🏽‍🚀 a"), TranscriptSegment(text = "b")),
        )
        assertEquals(listOf(Utf16Range(0, 9), Utf16Range(11, 1)), document.ranges)
        assertEquals("👩🏽‍🚀 a\n\nb", document.text)
    }

    @Test
    fun testPartPlannerUsesTimedCueBoundariesAndDoesNotCreatePartsForPlainText() {
        val segments = listOf(
            TranscriptSegment(start = 0.0, end = 298.0, text = "One"),
            TranscriptSegment(start = 298.0, end = 603.0, text = "Two"),
            TranscriptSegment(start = 603.0, end = 900.0, text = "Three"),
            TranscriptSegment(start = 900.0, end = 1_201.0, text = "Four"),
        )
        val parts = LearningPartPlanner.makeParts(segments, duration = 1_201.0, targetDuration = 600.0)
        assertEquals(listOf(0.0, 603.0), parts.map { it.start })
        assertEquals(listOf(603.0, 1_201.0), parts.map { it.end })
        assertTrue(
            LearningPartPlanner.makeParts(
                listOf(TranscriptSegment(start = null, end = null, text = "Untimed")),
                duration = 1_201.0,
                targetDuration = 600.0,
            ).isEmpty(),
        )
    }

    @Test
    fun testPartProgressAndLookupArePersistentModelValues() {
        val parts = listOf(LearningPart(start = 0.0, end = 600.0), LearningPart(start = 600.0, end = 1_000.0))
        assertEquals(1, ReadingProgress.partIndex(parts, 650.0))
        assertEquals(0, ReadingProgress.partIndex(parts, 1_000.0))
        val completed = parts[0].copy(isCompleted = true)
        assertTrue(completed.isCompleted)
        assertEquals(0.0, completed.lastPosition)
    }
}
