package com.rubleuskia.foreignlanguagelearner.core.transcript

import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import kotlinx.serialization.Serializable

/** One subtitle cue or, for plain text, the whole transcript without timing. */
@Serializable
data class TranscriptSegment(
    val start: Double? = null,
    val end: Double? = null,
    val text: String,
)

/** Word times are local to the physical audio track; zero-duration words remain unavailable. */
data class TranscriptWordTiming(
    val range: Utf16Range,
    val start: Double,
    val end: Double,
    val isSpoken: Boolean,
)

/**
 * The reader's view of a transcript: the cues joined by blank lines, the UTF-16 range of each cue in
 * that text and, for filtered parts, the indices of the cues in the full transcript.
 */
class TranscriptDocument(
    val segments: List<TranscriptSegment>,
    sourceIndices: List<Int>? = null,
    val wordTimings: List<TranscriptWordTiming> = emptyList(),
) {
    val sourceIndices: List<Int> = sourceIndices ?: segments.indices.toList()
    val text: String = segments.joinToString(SEPARATOR) { it.text }
    val ranges: List<Utf16Range>

    /** Subtitle cues, unlike plain text, which is one segment without times. */
    val timed: Boolean = segments.any { it.start != null }

    init {
        var offset = 0
        ranges = segments.map { segment ->
            val length = segment.text.length
            val range = Utf16Range(offset, length)
            offset += length + SEPARATOR.length
            range
        }
    }

    /** Last-started segment wins for overlapping subtitles; gaps have no highlight. */
    fun activeSegment(time: Double): Int? {
        val index = startedSegment(time) ?: return null
        val end = segments[index].end ?: return null
        return if (time < end) index else null
    }

    /** The segment that started last by [time], also in the pause after it; `null` before the first one and for untimed text. */
    fun startedSegment(time: Double): Int? {
        var low = 0
        var high = segments.size
        while (low < high) {
            val middle = (low + high) / 2
            val start = segments[middle].start ?: return null
            if (start <= time) low = middle + 1 else high = middle
        }
        return if (low == 0) null else low - 1
    }

    private companion object {
        const val SEPARATOR = "\n\n"
    }
}
