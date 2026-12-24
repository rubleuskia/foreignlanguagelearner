package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.text.GraphemeBoundaries
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import java.text.BreakIterator
import java.util.Locale

/**
 * Measures how much of a text fits in one page box. The Compose implementation wraps a `TextMeasurer`;
 * tests use a fake with a fixed number of characters per line and lines per page.
 */
fun interface PageMeasurer {
    /**
     * The number of UTF-16 units from the start of `text` that fit in the page, at a line boundary.
     * `text.length` when all of it fits, 0 when not even the first line does.
     */
    fun fittingLength(text: String): Int
}

/**
 * Pagination of a chapter into UTF-16 ranges of its reading text (`BookTextPagination` on iOS). The
 * invariants are the ones the iOS tests check: pages cover the text without gaps, a timed cue never
 * straddles two pages, an oversized cue gets a page of its own (scrolled, not split) together with a short
 * lead-in before it, and text is laid out in bounded chunks so an imported full-length book never sits in one measurement.
 */
object BookTextPagination {
    /** Characters laid out in one measurement; a chunk grows by doubling only when it fits entirely. */
    const val CHUNK_LENGTH = 8_192

    /** "Translate ahead" asks for this many pages after the visible one. */
    const val LOOKAHEAD_PAGES = 3

    /** The ranges of the pages after [index], at most [LOOKAHEAD_PAGES]. */
    fun lookahead(pages: List<Utf16Range>, index: Int): List<Utf16Range> {
        if (index < 0 || index >= pages.size - 1) return emptyList()
        return pages.subList(index + 1, minOf(pages.size, index + 1 + LOOKAHEAD_PAGES))
    }

    /** Timed cues, or sentences from the ICU break iterator for untimed text (`NLTokenizer(unit: .sentence)`). */
    fun phrases(text: ReaderText, language: String = ""): List<Utf16Range> {
        if (text.timed) return text.cues
        val locale = language.takeIf { it.isNotEmpty() }?.let { Locale.forLanguageTag(SourceLanguage.canonical(it)) }
            ?: Locale.ROOT
        val iterator = BreakIterator.getSentenceInstance(locale)
        iterator.setText(text.text)
        val result = mutableListOf<Utf16Range>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            result.add(Utf16Range(start, end - start))
            start = end
            end = iterator.next()
        }
        return result
    }

    /**
     * The page ranges of `text`. `phrases` are the units that must not be split; `isCancelled` is polled
     * between chunks so a superseded layout (new geometry, new chapter) stops early.
     */
    fun ranges(
        text: String,
        measurer: PageMeasurer,
        phrases: List<Utf16Range> = emptyList(),
        isCancelled: () -> Boolean = { false },
    ): List<Utf16Range> {
        val result = mutableListOf<Utf16Range>()
        var offset = 0
        while (offset < text.length) {
            if (isCancelled()) return result
            var count = minOf(CHUNK_LENGTH, text.length - offset)
            var consumed: Int
            while (true) {
                val chunk = composedSequences(text, Utf16Range(offset, count))
                consumed = measurer.fittingLength(chunk.substring(text))
                if (consumed < chunk.length || chunk.end == text.length) break
                count = minOf(count * 2, text.length - offset)
            }
            if (consumed == 0) {
                // At very large text sizes even one line may exceed the viewport. Keep the next phrase
                // reachable through the page's own scrolling.
                consumed = phrases.firstOrNull { it.end > offset }?.let { it.end - offset } ?: (text.length - offset)
            }
            val proposedEnd = offset + consumed
            phrases.firstOrNull { it.location < proposedEnd && it.end > proposedEnd }?.let { phrase ->
                // Move a whole cue to the next page. An oversized cue gets its own scrollable page rather
                // than losing its audio ownership; a short lead-in (a title, a dedication) stays on that page
                // instead of being left alone on a nearly empty one.
                val prefix = text.substring(offset, maxOf(offset, phrase.location))
                val leadsIn = phrase.length > consumed && prefix.length * 2 < consumed
                consumed = if (leadsIn || SwiftText.trimWhitespaceAndNewlines(prefix).isEmpty()) {
                    phrase.end - offset
                } else {
                    phrase.location - offset
                }
            }
            result.add(Utf16Range(offset, consumed))
            offset += consumed
        }
        return result
    }

    /** The page holding `offset`; the last page for offsets past the end. */
    fun page(offset: Int, ranges: List<Utf16Range>): Int =
        ranges.indexOfFirst { offset >= it.location && offset < it.end }.takeIf { it >= 0 } ?: maxOf(0, ranges.size - 1)

    /** `rangeOfComposedCharacterSequences(for:)`: the range widened to grapheme cluster boundaries. */
    fun composedSequences(text: String, range: Utf16Range): Utf16Range {
        val start = range.location.coerceIn(0, text.length)
        val end = range.end.coerceIn(start, text.length)
        val first = ReaderGraphemes.cluster(text, start)
        val last = if (end == start) first else ReaderGraphemes.cluster(text, end - 1)
        return Utf16Range(first.location, last.end - first.location)
    }
}

/** Grapheme clusters near an offset without walking the whole chapter from its start on every drag frame. */
object ReaderGraphemes {
    /**
     * `rangeOfComposedCharacterSequence(at:)`: the cluster containing `offset`. The walk starts at the
     * nearest line break before the offset, which UAX #29 always treats as a boundary.
     */
    fun cluster(text: String, offset: Int): Utf16Range {
        if (text.isEmpty()) return Utf16Range(0, 0)
        val point = offset.coerceIn(0, text.length - 1)
        var start = text.lastIndexOf('\n', point).let { if (it < 0) 0 else it }
        if (start > 0 && text[start - 1] == '\r') start -= 1
        while (true) {
            val end = GraphemeBoundaries.clusterEnd(text, start)
            if (end > point) return Utf16Range(start, end - start)
            start = end
        }
    }
}

/**
 * Pages are laid out once per text, page box, text size and parallel text layout; the key tells the pager when to
 * start over. `layoutRevision` is the host's counter of translation arrivals that change page breaks.
 */
data class PageLayoutKey(
    val text: String,
    val timed: Boolean,
    val widthPx: Int,
    val heightPx: Int,
    val fontScale: Double,
    val density: Float,
    val mode: ParallelTextMode = ParallelTextMode.OFF,
    val layoutRevision: Int = 0,
)
