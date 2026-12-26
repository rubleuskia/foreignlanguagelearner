package com.rubleuskia.foreignlanguagelearner.core.audio

import com.rubleuskia.foreignlanguagelearner.core.learning.BookSentenceRanges
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptWordTiming
import java.util.regex.Pattern
import kotlin.math.abs

/** Prefers aligned word boundaries, falling back to subtitle cues without estimating speech speed. */
object PhraseAudioTiming {
    private const val TIME_TOLERANCE = 0.001
    private const val LEGACY_PADDING_TOLERANCE = 0.751

    /** How far, in seconds, a manual boundary may leave the automatic clip. */
    const val MANUAL_REACH = 10.0

    /** The longest automatic clip, in seconds, before padding: far longer than a sentence, far shorter than a chapter. */
    const val LONGEST_CLIP = 120.0

    /**
     * Where manual boundaries may be: the automatic clip and [MANUAL_REACH] on each side, inside the track.
     * The editor corrects an alignment; it does not cut another part of the track.
     */
    fun manualWindow(automatic: ClosedFloatingPointRange<Double>, duration: Double): ClosedFloatingPointRange<Double> {
        val start = maxOf(0.0, automatic.start - MANUAL_REACH)
        return start..maxOf(start, minOf(duration, automatic.endInclusive + MANUAL_REACH))
    }

    fun sentenceRange(selection: Utf16Range, document: TranscriptDocument, duration: Double): ClosedFloatingPointRange<Double>? {
        if (selection.length <= 0 || !selection.isValidIn(document.text)) return null
        val sentence = BookSentenceRanges.union(BookSentenceRanges.ranges(document), selection) ?: return null
        return range(sentence, document, duration)
    }

    fun range(selection: Utf16Range, document: TranscriptDocument, duration: Double): ClosedFloatingPointRange<Double>? {
        if (selection.location == Utf16Range.NOT_FOUND || selection.length <= 0 || !selection.isValidIn(document.text) ||
            !duration.isFinite() || duration <= 0
        ) {
            return null
        }
        wordRange(selection, document, duration)?.let { return it }
        val indices = document.ranges.indices.filter { document.ranges[it].intersects(selection) }
        if (indices.isEmpty()) return null
        val starts = mutableListOf<Double>()
        val ends = mutableListOf<Double>()
        for (index in indices) {
            val segment = document.segments[index]
            val start = segment.start ?: return null
            val end = DecodedDuration.clamped(segment.end ?: return null, duration) ?: return null
            if (!start.isFinite() || !end.isFinite() || start < 0 || end <= start) return null
            starts.add(start)
            ends.add(end)
        }
        return starts.min()..ends.max()
    }

    fun wordRange(selection: Utf16Range, document: TranscriptDocument, duration: Double): ClosedFloatingPointRange<Double>? {
        if (selection.location == Utf16Range.NOT_FOUND || selection.length <= 0 || !selection.isValidIn(document.text) ||
            !duration.isFinite() || duration <= 0
        ) {
            return null
        }
        val timings = document.wordTimings
        var low = 0
        var high = timings.size
        while (low < high) {
            val middle = (low + high) / 2
            if (timings[middle].range.end <= selection.location) low = middle + 1 else high = middle
        }
        val selected = mutableListOf<TranscriptWordTiming>()
        while (low < timings.size && timings[low].range.location < selection.end) {
            if (timings[low].isSpoken) selected.add(timings[low])
            low += 1
        }
        val first = selected.firstOrNull() ?: return null
        val last = selected.last()
        val valid = selected.all {
            it.start.isFinite() && it.end.isFinite() && it.start >= 0 && it.end > it.start && it.end <= duration
        }
        if (!valid || last.end <= first.start) return null
        return first.start..last.end
    }

    /** Old dictionary ranges describe cues. Resolve only an unambiguous occurrence in the saved cue. */
    fun savedSelection(
        selectedText: String,
        firstSegment: Int,
        document: TranscriptDocument,
        storedRange: ClosedFloatingPointRange<Double>,
    ): Utf16Range? {
        if (firstSegment !in document.ranges.indices) return null
        val words = SwiftText.splitOnWhitespace(selectedText)
        if (words.isEmpty()) return null
        val pattern = words.joinToString("[\\p{IsWhite_Space}]+") { Pattern.quote(it) }
        val expression = Pattern.compile("(?<![\\p{L}\\p{N}])$pattern(?![\\p{L}\\p{N}])")
        val firstRange = document.ranges[firstSegment]
        val search = selectionSearchRange(firstSegment, words.size, document)
        val matches = matches(expression, document.text, search).filter { it.intersects(firstRange) }
        if (matches.size == 1) return matches[0]
        val matchingStored = matches.filter { match ->
            val range = wordRange(match, document, storedRange.endInclusive) ?: return@filter false
            abs(range.start - storedRange.start) < TIME_TOLERANCE && abs(range.endInclusive - storedRange.endInclusive) < TIME_TOLERANCE
        }
        return if (matchingStored.size == 1) matchingStored[0] else null
    }

    /**
     * A match must begin in the saved cue. At most wordCount - 1 further words can belong to it.
     * Bound the regex before searching rather than scanning every remaining cue and filtering later.
     */
    fun selectionSearchRange(firstSegment: Int, wordCount: Int, document: TranscriptDocument): Utf16Range {
        val first = document.ranges[firstSegment]
        var end = first.end
        var remaining = maxOf(0, wordCount - 1)
        var index = firstSegment + 1
        while (remaining > 0 && index < document.segments.size) {
            end = document.ranges[index].end
            remaining -= SwiftText.splitOnWhitespace(document.segments[index].text, maxSplits = remaining).size
            index += 1
        }
        return Utf16Range(first.location, end - first.location)
    }

    fun removingLegacyPadding(
        stored: ClosedFloatingPointRange<Double>,
        selectedText: String,
        firstSegment: Int,
        document: TranscriptDocument,
    ): ClosedFloatingPointRange<Double> {
        if (firstSegment !in document.ranges.indices) return stored
        val words = SwiftText.splitOnWhitespace(selectedText)
        if (words.isEmpty()) return stored
        val expression = Pattern.compile(words.joinToString("[\\p{IsWhite_Space}]+") { Pattern.quote(it) })
        val firstRange = document.ranges[firstSegment]
        val searchRange = selectionSearchRange(firstSegment, words.size, document)
        val matches = matches(expression, document.text, searchRange).filter { it.intersects(firstRange) }
        // Repeated text within the same cue is ambiguous; preserve the saved range.
        if (matches.size != 1) return stored
        val exact = range(matches[0], TranscriptDocument(segments = document.segments), stored.endInclusive) ?: return stored
        if (abs(exact.start - stored.start) >= TIME_TOLERANCE || stored.endInclusive < exact.endInclusive ||
            stored.endInclusive - exact.endInclusive > LEGACY_PADDING_TOLERANCE
        ) {
            return stored
        }
        return exact
    }

    /** `NSRegularExpression.matches(in:range:)`: opaque bounds, like Java's default region. */
    private fun matches(expression: Pattern, text: String, range: Utf16Range): List<Utf16Range> {
        val matcher = expression.matcher(text)
        matcher.region(range.location, range.end)
        val result = mutableListOf<Utf16Range>()
        while (matcher.find()) result.add(Utf16Range(matcher.start(), matcher.end() - matcher.start()))
        return result
    }
}
