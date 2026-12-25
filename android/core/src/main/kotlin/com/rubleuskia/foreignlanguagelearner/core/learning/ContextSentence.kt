package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import java.text.BreakIterator
import java.util.Locale

data class ContextSentence(val text: String, val selection: Utf16Range) {
    /**
     * At most [limit] UTF-16 units of whole words around the selection, as much before it as after it. [ellipsis] marks a
     * cut end. The selection itself is never cut.
     */
    fun around(limit: Int, ellipsis: Boolean): ContextSentence {
        if (text.length <= limit) return this
        val budget = maxOf(0, limit - selection.length)
        val after = minOf(text.length - selection.end, budget - minOf(selection.location, budget / 2))
        var start = selection.location - minOf(selection.location, budget - after)
        var end = selection.end + after
        while (start > 0 && start < selection.location && !SwiftText.isWhitespaceOrNewline(text[start - 1])) start += 1
        while (end < text.length && end > selection.end && !SwiftText.isWhitespaceOrNewline(text[end])) end -= 1
        while (start < selection.location && SwiftText.isWhitespaceOrNewline(text[start])) start += 1
        while (end > selection.end && SwiftText.isWhitespaceOrNewline(text[end - 1])) end -= 1
        val prefix = if (ellipsis && start > 0) ELLIPSIS else ""
        val suffix = if (ellipsis && end < text.length) ELLIPSIS else ""
        return ContextSentence(
            prefix + text.substring(start, end) + suffix,
            Utf16Range(selection.location - start + prefix.length, selection.length),
        )
    }

    private companion object {
        const val ELLIPSIS = "…"
    }
}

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

/** The whole sentence of the selection in one line; several sentences when the selection touches them. */
object ContextSentenceExtractor {
    private const val FOLDED_LENGTH = 140

    /** In a plain text, as a saved passage is: [SelectionPassage] keeps its sentences apart. */
    fun sentence(text: String, selection: Utf16Range): ContextSentence? =
        sentence(text, selection, BookSentenceRanges.ranges(text))

    fun sentence(text: String, selection: Utf16Range, sentences: List<Utf16Range>): ContextSentence? {
        if (selection.length <= 0 || !selection.isValidIn(text)) return null
        val sentence = BookSentenceRanges.union(sentences, selection)?.union(selection) ?: return null
        val range = BookText.trimmed(text, sentence)?.takeIf { it.union(selection) == it } ?: return null
        return BookText.inOneLine(text, range, selection)
    }

    /**
     * What a card shows of a long passage until it is unfolded: the sentence of the phrase, and of a long sentence the
     * words around the phrase. `null` when the passage is short enough to be shown whole.
     */
    fun folded(text: String, selection: Utf16Range): ContextSentence? =
        if (text.length <= FOLDED_LENGTH) null else sentence(text, selection)?.around(FOLDED_LENGTH, ellipsis = true)
}
