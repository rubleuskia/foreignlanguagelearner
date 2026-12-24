package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mirrors `Tests/Unit/BookPaginationTests.swift` with a measurer that wraps at a fixed number of
 * characters per line and fits a fixed number of lines per page; the Compose measurer is covered by
 * `PagedTranscriptSelectionTest`.
 */
class BookTextPaginationTest {
    /** Greedy word wrap: a line holds `width` characters, a page `lines` lines. */
    private class FakeMeasurer(private val width: Int, private val lines: Int) : PageMeasurer {
        override fun fittingLength(text: String): Int {
            var offset = 0
            var line = 0
            while (offset < text.length && line < lines) {
                var end = minOf(text.length, offset + width)
                val newline = text.indexOf('\n', offset)
                if (newline in offset until end) {
                    end = newline + 1
                } else if (end < text.length && text[end] != ' ') {
                    val space = text.lastIndexOf(' ', end - 1)
                    if (space > offset) end = space + 1
                }
                offset = end
                line += 1
            }
            return offset
        }
    }

    private fun timed(texts: List<String>): TranscriptDocument =
        TranscriptDocument(texts.mapIndexed { index, text -> TranscriptSegment(index.toDouble(), index + 1.0, text) })

    @Test
    fun phraseRemainsAccessibleWhenFontIsTallerThanViewport() {
        val source = timed(listOf("A complete phrase."))
        val text = ReaderText.of(source)
        val pages = BookTextPagination.ranges(text.text, FakeMeasurer(width = 40, lines = 0), source.ranges)
        assertEquals(source.ranges, pages)
    }

    @Test
    fun timedPhrasesNeverStraddlePagesAndFollowHasOneOwner() {
        val source = timed((0 until 24).map { "Phrase $it: " + "a word in context ".repeat(5) })
        val text = ReaderText.of(source).text
        val pages = BookTextPagination.ranges(text, FakeMeasurer(width = 36, lines = 9), source.ranges)
        assertTrue(pages.size > 1)
        assertEquals(text, pages.joinToString("") { it.substring(text) })
        for (cue in source.ranges) {
            val owner = BookTextPagination.page(cue.location, ranges = pages)
            assertEquals(cue, cue.intersection(pages[owner]))
            assertEquals(1, pages.count { it.intersects(cue) })
        }
    }

    @Test
    fun oversizedCueStaysWholeWithoutWhitespaceOnlyPages() {
        val source = timed(
            listOf("Long phrase with words. ".repeat(80), "Another long phrase. ".repeat(80), "Last phrase."),
        )
        val text = ReaderText.of(source).text
        val pages = BookTextPagination.ranges(text, FakeMeasurer(width = 36, lines = 7), source.ranges)
        assertEquals(3, pages.size)
        assertEquals(text, pages.joinToString("") { it.substring(text) })
        source.ranges.forEachIndexed { index, cue ->
            assertEquals(cue, cue.intersection(pages[index]))
            assertFalse(SwiftText.trimWhitespaceAndNewlines(pages[index].substring(text)).isEmpty())
        }
    }

    /** R2-PAR-09: "Wstęp." before a sentence longer than the page is not left alone on a nearly empty page. */
    @Test
    fun aShortLeadInStaysOnThePageOfTheOversizedPhraseAfterIt() {
        val source = timed(listOf("Introduction.", "Long phrase with words. ".repeat(80), "Last phrase."))
        val text = ReaderText.of(source).text
        val pages = BookTextPagination.ranges(text, FakeMeasurer(width = 36, lines = 7), source.ranges)
        assertEquals(2, pages.size)
        assertEquals(text, pages.joinToString("") { it.substring(text) })
        assertTrue(pages[0].substring(text).startsWith("Introduction."))
        assertEquals(source.ranges[1], source.ranges[1].intersection(pages[0]))
    }

    /** A page more than half full is a page: the oversized phrase after it still starts on the next one. */
    @Test
    fun anOversizedPhraseStartsItsOwnPageAfterAPageMoreThanHalfFull() {
        val source = timed(listOf("Words of a page. ".repeat(10), "Long phrase with words. ".repeat(80)))
        val text = ReaderText.of(source).text
        val pages = BookTextPagination.ranges(text, FakeMeasurer(width = 36, lines = 7), source.ranges)
        assertEquals(2, pages.size)
        assertEquals(source.ranges[1].location, pages[1].location)
    }

    @Test
    fun pagesCoverUnicodeTextWithoutGapsAndNeverSplitClusters() {
        val text = "A story about żółw, café and a family 👨‍👩‍👧‍👦. ".repeat(180)
        for (width in listOf(30, 70)) {
            val ranges = BookTextPagination.ranges(text, FakeMeasurer(width = width, lines = 12))
            assertTrue(ranges.size > 1)
            assertEquals(text, ranges.joinToString("") { it.substring(text) })
            ranges.forEachIndexed { index, range ->
                assertTrue(range.isValidIn(text))
                assertEquals(index, BookTextPagination.page(range.location, ranges = ranges))
            }
        }
    }

    @Test
    fun largerFontRepaginatesAroundTheSameReadingOffset() {
        val text = "Words in a book continue across page boundaries. ".repeat(100)
        val small = BookTextPagination.ranges(text, FakeMeasurer(width = 60, lines = 20))
        val large = BookTextPagination.ranges(text, FakeMeasurer(width = 24, lines = 12))
        assertTrue(large.size > small.size)
        val offset = small[2].location
        val page = large[BookTextPagination.page(offset, ranges = large)]
        assertTrue(offset >= page.location && offset < page.end)
    }

    @Test
    fun untimedTextIsPaginatedBySentencesAndChunksKeepGraphemes() {
        val sentence = "Pierwsze zdanie ma słowa. "
        val text = sentence.repeat(2_000)
        val readerText = ReaderText(text)
        val phrases = BookTextPagination.phrases(readerText, "pl")
        assertTrue(phrases.size >= 2_000)
        assertEquals(text, phrases.joinToString("") { it.substring(text) })
        val pages = BookTextPagination.ranges(text, FakeMeasurer(width = 36, lines = 9), phrases)
        assertEquals(text, pages.joinToString("") { it.substring(text) })
        assertTrue(pages.all { it.length <= BookTextPagination.CHUNK_LENGTH * 2 })
        val family = "👨‍👩‍👧‍👦"
        val emoji = "ab$family" + "cd"
        assertEquals(Utf16Range(1, 1 + family.length), BookTextPagination.composedSequences(emoji, Utf16Range(1, 4)))
        assertEquals(Utf16Range(2, family.length), ReaderGraphemes.cluster(emoji, 5))
    }

    @Test
    fun cancelledLayoutStopsAfterTheCurrentChunk() {
        val text = "word ".repeat(10_000)
        var calls = 0
        val pages = BookTextPagination.ranges(text, FakeMeasurer(width = 50, lines = 10), isCancelled = { calls++ > 0 })
        assertEquals(1, pages.size)
    }
}
