package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import java.text.BreakIterator
import java.util.Locale

data class ContextSentence(val text: String, val selection: Utf16Range)

/** Grows a partial selection to the word boundaries it touches. */
object WordSelectionExpander {
    fun expandedRange(text: String, selection: Utf16Range, language: String? = null): Utf16Range {
        if (selection.location == Utf16Range.NOT_FOUND || selection.length <= 0 || selection.end > text.length ||
            !selection.isValidIn(text)
        ) {
            return selection
        }
        val locale = language?.takeIf {
            it.isNotEmpty()
        }?.let { Locale.forLanguageTag(SourceLanguage.canonical(it)) } ?: Locale.ROOT
        val iterator = BreakIterator.getWordInstance(locale)
        iterator.setText(text)
        var expanded = selection
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val token = Utf16Range(start, end - start)
            if (SwiftText.containsAlphanumeric(text.substring(start, end)) && token.intersects(selection)) {
                expanded = expanded.union(token)
            }
            start = end
            end = iterator.next()
        }
        return expanded
    }
}

/** The sentence around a selection, trimmed, with the selection re-based on it. */
object ContextSentenceExtractor {
    private const val NEWLINE = '\n'
    private const val CARRIAGE_RETURN = '\r'

    fun sentence(text: String, selection: Utf16Range): ContextSentence? {
        if (selection.location == Utf16Range.NOT_FOUND || selection.length <= 0 || selection.end > text.length) return null
        var start = selection.location
        while (start > 0 && !isBoundary(text[start - 1])) start -= 1
        var end = selection.end
        while (end < text.length && !isBoundary(text[end])) end += 1
        if (end < text.length && isSentencePunctuation(text[end])) end += 1

        val raw = text.substring(start, end)
        val leading = raw.indexOfFirst { !SwiftText.isWhitespaceOrNewline(it) }.let { if (it < 0) raw.length else it }
        val trimmed = SwiftText.trimWhitespaceAndNewlines(raw)
        if (trimmed.isEmpty()) return null
        val adjusted = Utf16Range(selection.location - start - leading, selection.length)
        if (adjusted.location < 0 || adjusted.end > trimmed.length) return null
        return ContextSentence(trimmed, adjusted)
    }

    private fun isBoundary(character: Char): Boolean =
        character == NEWLINE || character == CARRIAGE_RETURN || isSentencePunctuation(character)

    private fun isSentencePunctuation(character: Char): Boolean = character == '.' || character == '!' || character == '?'
}
