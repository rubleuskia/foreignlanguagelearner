package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.learning.WordSelectionExpander
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range

/**
 * Selection belongs to the chapter, not to any one page's text: a word-aligned UTF-16 range with the
 * anchor that stays fixed while the other end is dragged (`CrossPageSelection` on iOS).
 */
class CrossPageSelection(range: Utf16Range) {
    enum class Endpoint { START, END }

    var range: Utf16Range = range
        private set
    private var anchor: Int = range.location

    fun beginDragging(endpoint: Endpoint) {
        anchor = if (endpoint == Endpoint.START) range.end else range.location
    }

    /** Moves the free end to the word edge nearest `offset`, keeping the anchor; crossing the anchor flips the direction. */
    fun extend(offset: Int, text: String, language: String) {
        val target = offset.coerceIn(0, text.length)
        val lower = minOf(anchor, target)
        val upper = maxOf(anchor, target)
        if (upper <= lower) return
        // Only tokenize near the moving handle, never the whole selected chapter on every drag frame.
        // The fixed anchor is already a word edge.
        val word = word(if (target > anchor) target - 1 else target, text, language)
        val edge = if (target > anchor) word.end else word.location
        range = Utf16Range(minOf(anchor, edge), kotlin.math.abs(edge - anchor))
    }

    companion object {
        private const val WINDOW = 256
        private const val ADJACENT_GAP = 12

        /** The word around `offset`: tokenized in a window of ±256 units, aligned to grapheme clusters. */
        fun word(offset: Int, text: String, language: String): Utf16Range {
            if (text.isEmpty()) return Utf16Range(0, 0)
            val point = offset.coerceIn(0, text.length - 1)
            val window = BookTextPagination.composedSequences(
                text,
                Utf16Range(maxOf(0, point - WINDOW), minOf(text.length, point + WINDOW + 1) - maxOf(0, point - WINDOW)),
            )
            val snippet = window.substring(text)
            val cluster = ReaderGraphemes.cluster(snippet, point - window.location)
            val word = WordSelectionExpander.expandedRange(snippet, cluster, language)
            return Utf16Range(word.location + window.location, word.length)
        }

        /** A word must contain a letter or digit: whitespace, line ends and bare punctuation never start a selection. */
        fun isWord(range: Utf16Range?, text: String): Boolean {
            if (range == null || range.location == Utf16Range.NOT_FOUND || range.length <= 0 || range.end > text.length) {
                return false
            }
            return SwiftText.containsAlphanumeric(range.substring(text))
        }

        /**
         * Tap rules for phrase building: the first tap selects a word; a tap on a neighbouring word
         * extends the selection; a tap on its first or last word shrinks it (tapping the only word
         * clears it); a tap on any other word starts a new selection there. `null` means "no selection".
         */
        @Suppress("ReturnCount")
        fun tapped(current: Utf16Range?, word: Utf16Range, text: String): Utf16Range? {
            if (current == null || current.length <= 0 || current.end > text.length) return word
            fun isAlphanumeric(index: Int): Boolean = SwiftText.isAlphanumeric(text[index].code)
            if (current.intersects(word)) {
                if (word.location <= current.location && word.end >= current.end) return null
                if (word.location <= current.location) {
                    var start = word.end
                    while (start < current.end && !isAlphanumeric(start)) start += 1
                    return if (start < current.end) Utf16Range(start, current.end - start) else null
                }
                if (word.end >= current.end) {
                    var end = word.location
                    while (end > current.location && !isAlphanumeric(end - 1)) end -= 1
                    return if (end > current.location) Utf16Range(current.location, end - current.location) else null
                }
                return word
            }
            val gap = if (word.location >= current.end) {
                Utf16Range(current.end, word.location - current.end)
            } else {
                Utf16Range(word.end, maxOf(0, current.location - word.end))
            }
            val between = gap.substring(text)
            val adjacent = gap.length <= ADJACENT_GAP && !SwiftText.containsAlphanumeric(between) &&
                between.none { isNewline(it) }
            return if (adjacent) current.union(word) else word
        }

        /** `CharacterSet.newlines`. */
        private fun isNewline(char: Char): Boolean =
            char in '\u000A'..'\u000D' || char == '\u0085' || char == '\u2028' || char == '\u2029'
    }
}
