package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range

/**
 * White space of a book text (`BookText` on iOS). The lines of a subtitle and the blank line between two cues are the
 * layout of a file, so everywhere outside the reader's page they are one space.
 */
object BookText {
    private const val PARAGRAPH_BREAKS = 2

    /** [text] with every run of white space that has a line break in it replaced by one space. */
    fun inOneLine(text: String): String = inOneLine(text, Utf16Range(0, text.length), Utf16Range(0, 0)).text

    /** The same for [range] of [text], with the place of [selection] (in [text]) in the result. */
    fun inOneLine(text: String, range: Utf16Range, selection: Utf16Range): ContextSentence {
        val result = StringBuilder(range.length)
        var start: Int? = null
        var end: Int? = null
        var cursor = range.location
        while (cursor < range.end) {
            if (start == null && cursor >= selection.location) start = result.length
            if (end == null && cursor >= selection.end) end = result.length
            val next = minOf(range.end, endOfWhitespace(text, cursor))
            if ((cursor until next).any { isLineBreak(text[it]) }) {
                result.append(' ')
                cursor = next
            } else {
                result.append(text[cursor])
                cursor += 1
            }
        }
        val location = start ?: result.length
        return ContextSentence(result.toString(), Utf16Range(location, maxOf(0, (end ?: result.length) - location)))
    }

    /** The end of the white space at [start] when there is a blank line in it, the end of a paragraph; `null` otherwise. */
    fun paragraphBreakEnd(text: String, start: Int): Int? {
        if (!isLineBreak(text[start])) return null
        val end = endOfWhitespace(text, start)
        // "\r\n" is one break.
        val breaks = (start until end).count {
            isLineBreak(text[it]) && !(text[it] == '\n' && it > start && text[it - 1] == '\r')
        }
        return end.takeIf { breaks >= PARAGRAPH_BREAKS || text.indexOf('\u2029', start) in start until end }
    }

    /** [range] of [text] without the white space around it; `null` when there is nothing else. */
    fun trimmed(text: String, range: Utf16Range): Utf16Range? {
        val own = range.location until range.end
        val first = own.firstOrNull { !SwiftText.isWhitespaceOrNewline(text[it]) } ?: return null
        return Utf16Range(first, own.last { !SwiftText.isWhitespaceOrNewline(text[it]) } + 1 - first)
    }

    private fun endOfWhitespace(text: String, start: Int): Int {
        var end = start
        while (end < text.length && SwiftText.isWhitespaceOrNewline(text[end])) end += 1
        return end
    }

    private fun isLineBreak(char: Char): Boolean =
        char == '\n' || char == '\r' || char == '\u0085' || char == '\u2028' || char == '\u2029'
}
