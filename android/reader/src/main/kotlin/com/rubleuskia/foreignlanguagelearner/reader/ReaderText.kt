package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.learning.BookSentenceRanges
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument

/**
 * The chapter as the reader shows it: one string with the cue ranges in its UTF-16 offsets, the unit
 * every range in the app uses (vocabulary positions, saved selections, audio timings).
 *
 * For timed text the newlines inside subtitle cues are replaced by spaces (`BookTextPagination.readingText`
 * on iOS); the replacement keeps the length, so offsets into the original transcript stay valid.
 */
data class ReaderText(
    val text: String,
    val cues: List<Utf16Range> = emptyList(),
    val timed: Boolean = false,
    /** For filtered parts, the index of each cue in the full transcript (`TranscriptDocument.sourceIndices`). */
    val sourceIndices: List<Int> = cues.indices.toList(),
    /** The text of the transcript itself, with its line breaks; every offset is the same. */
    val source: String = text,
) {
    /** The sentences of the chapter (`BookSentenceRanges`). */
    val sentences: List<Utf16Range> by lazy { BookSentenceRanges.ranges(source, cues.takeIf { timed }) }

    /** The cue that contains `offset`, or `null` between cues and for untimed text. */
    fun cue(offset: Int): Int? = cues.indexOfFirst { offset >= it.location && offset < it.end }.takeIf { it >= 0 }

    /** The first cue that overlaps `range`, as the iOS reader reports `ReaderTextSelection.segment`. */
    fun segment(range: Utf16Range): Int? = cues.indexOfFirst { it.intersects(range) }.takeIf { it >= 0 }

    companion object {
        /** `BookTextPagination.readingText`: a timed transcript reflowed for pages, keeping every offset. */
        fun of(document: TranscriptDocument): ReaderText {
            val text = if (document.timed) document.text.replace('\r', ' ').replace('\n', ' ') else document.text
            return ReaderText(
                text = text,
                cues = document.ranges,
                timed = document.timed,
                sourceIndices = document.sourceIndices,
                source = document.text,
            )
        }
    }
}
