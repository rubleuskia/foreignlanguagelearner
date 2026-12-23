package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range

/**
 * The sentences of a book text as UTF-16 ranges, the port of `BookSentenceRanges` in
 * `BookAutoTranslationCoordinator.swift`. Punctuation is authoritative: linguistic sentence tokenizers can merge
 * dialogue across ellipses, while subtitle and newline boundaries can split an actual sentence.
 */
object BookSentenceRanges {
    private val endings =
        setOf('\u002E', '\u0021', '\u003F', '\u2026', '\u3002', '\uFF01', '\uFF1F', '\u061F', '\u0964', '\u0965')
    private val closings =
        setOf('\u0022', '\u0027', '\u0029', '\u005D', '\u007D', '\u00BB', '\u2019', '\u201D', '\u300D', '\u300F')

    fun ranges(text: String): List<Utf16Range> {
        val result = ArrayList<Utf16Range>()
        fun append(start: Int, end: Int) {
            if (end <= start) return
            val piece = text.substring(start, end)
            val first = piece.indexOfFirst { !SwiftText.isWhitespaceOrNewline(it) }
            if (first < 0) return
            val last = piece.indexOfLast { !SwiftText.isWhitespaceOrNewline(it) }
            result.add(Utf16Range(start + first, last + 1 - first))
        }
        var start = 0
        var cursor = 0
        while (cursor < text.length) {
            if (text[cursor] !in endings) {
                cursor += 1
                continue
            }
            var end = cursor + 1
            // Keep ?!, !..., ellipses and closing quotes with the preceding sentence.
            while (end < text.length && (text[end] in endings || text[end] in closings)) end += 1
            append(start, end)
            start = end
            cursor = end
        }
        append(start, text.length)
        return result
    }
}
