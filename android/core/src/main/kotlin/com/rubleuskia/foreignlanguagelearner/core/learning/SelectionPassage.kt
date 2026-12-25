package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisLimits
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range

/** What the model gets with a phrase and the dictionary keeps (`SelectionContext.around` on iOS). */
object SelectionPassage {
    private const val NEIGHBOUR_WORDS = 15

    /**
     * The whole sentence of the phrase with at most fifteen words of the sentence before it and of the one after it, in
     * one line. [ContextSentenceExtractor] finds the same sentence in it, so a neighbour without a full stop (a heading)
     * is a paragraph of its own.
     */
    fun around(selection: Utf16Range, text: String, sentences: List<Utf16Range>): SelectionContext? {
        val limit = ContextAnalysisLimits.MAXIMUM_CONTEXT_UTF16
        if (selection.length > limit) return null
        val current = ContextSentenceExtractor.sentence(text, selection, sentences) ?: return null
        fun words(index: Int): List<String> {
            val sentence = sentences.getOrNull(index) ?: return emptyList()
            return SwiftText.splitOnWhitespace(sentence.substring(text))
        }
        val first = sentences.indexOfFirst { it.intersects(selection) }
        val last = sentences.indexOfLast { it.intersects(selection) }
        val before = words(first - 1).takeLast(NEIGHBOUR_WORDS).joinToString(" ")
        val after = words(last + 1).take(NEIGHBOUR_WORDS).joinToString(" ")
        val prefix = if (before.isEmpty()) "" else before + separator(before)
        val suffix = if (after.isEmpty()) "" else separator(current.text) + after
        val whole = prefix + current.text + suffix
        if (whole.length <= limit) {
            val location = prefix.length + current.selection.location
            return SelectionContext(whole, Utf16Range(location, current.selection.length))
        }
        // The sentence itself is worth more than its neighbours, and of an endless one the words around the phrase.
        val part = current.around(limit, ellipsis = false)
        return SelectionContext(part.text, part.selection)
    }

    private fun separator(before: String): String = if (BookSentenceRanges.isEnded(before)) " " else "\n\n"
}
