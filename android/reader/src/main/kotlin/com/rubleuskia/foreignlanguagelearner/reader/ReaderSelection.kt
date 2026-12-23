package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.learning.WordSelectionExpander
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range

/** A word-aligned selection in the displayed chapter's UTF-16 offsets (`ReaderTextSelection` on iOS). */
data class ReaderTextSelection(
    val text: String,
    val range: Utf16Range,
    /** The first cue the selection touches, for audio actions; `null` for untimed text. */
    val segment: Int?,
    val context: SelectionContext?,
    /** The sentence around the selection (`BookSentenceRanges`), with its saved translation when one exists. */
    val sentence: ReaderSentenceTranslation? = null,
)

/** The sentence around a selection: the dock's "Ask" needs it, "Sentence" its [translation]. */
data class ReaderSentenceTranslation(
    val text: String,
    val range: Utf16Range,
    val segment: Int?,
    val context: SelectionContext?,
    val translation: String?,
) {
    val selection: ReaderTextSelection get() = ReaderTextSelection(text, range, segment, context)
}

/** Builds the reported selection from a raw range: word expansion, validation and the sentence context. */
object ReaderSelections {
    private const val CONTEXT_WORDS = 15
    private val sentenceSeparator = Regex("""\.(?:\s+)(?=\p{Lu})""")

    /** The selection grown to word boundaries, or `null` when it is empty, out of bounds or splits a surrogate pair. */
    fun validatedExpanded(text: String, selection: Utf16Range, language: String = ""): Pair<Utf16Range, String>? {
        if (selection.location == Utf16Range.NOT_FOUND || selection.length <= 0 || !selection.isValidIn(text)) return null
        val expanded = WordSelectionExpander.expandedRange(text, selection, language)
        if (expanded.location == Utf16Range.NOT_FOUND || expanded.length <= 0 || !expanded.isValidIn(text)) return null
        return expanded to expanded.substring(text)
    }

    /** The reported selection for `range` in `readerText`, or `null` when the range holds no word. */
    fun selection(readerText: ReaderText, range: Utf16Range?, language: String = ""): ReaderTextSelection? {
        val (expanded, selected) = validatedExpanded(readerText.text, range ?: return null, language) ?: return null
        if (!CrossPageSelection.isWord(expanded, readerText.text)) return null
        return ReaderTextSelection(
            text = selected,
            range = expanded,
            segment = readerText.segment(expanded),
            context = context(readerText.text, expanded),
        )
    }

    /**
     * The previous, current and next sentence around the selection, at most 15 words of the
     * neighbours, with the selection re-based on the excerpt (`TranscriptTextView.Coordinator.context`).
     */
    @Suppress("ReturnCount")
    fun context(text: String, selection: Utf16Range): SelectionContext? {
        if (selection.location == Utf16Range.NOT_FOUND || selection.length <= 0 || selection.end > text.length) return null
        val separators = sentenceSeparator.findAll(text).map { Utf16Range(it.range.first, it.value.length) }.toList()
        val previousBoundary = separators.lastOrNull { it.location < selection.location }
        val nextBoundary = separators.firstOrNull { it.location >= selection.end }
        val currentStart = previousBoundary?.end ?: 0
        val currentEnd = nextBoundary?.let { it.location + 1 } ?: text.length
        val earlierBoundary = previousBoundary?.let { boundary -> separators.lastOrNull { it.location < boundary.location } }
        val laterBoundary = nextBoundary?.let { boundary -> separators.firstOrNull { it.location > boundary.location } }
        val beforeStart = earlierBoundary?.end ?: 0
        val before = limitedSentence(text.substring(beforeStart, maxOf(beforeStart, currentStart)), fromEnd = true)
        val currentRaw = text.substring(currentStart, currentEnd)
        val leading = currentRaw.indexOfFirst { !SwiftText.isWhitespaceOrNewline(it) }.let { if (it < 0) 0 else it }
        val current = SwiftText.trimWhitespaceAndNewlines(currentRaw)
        val afterStart = nextBoundary?.end ?: text.length
        val afterEnd = laterBoundary?.location ?: text.length
        val after = limitedSentence(text.substring(afterStart, maxOf(afterStart, afterEnd)), fromEnd = false)
        val excerpt = listOf(before, current, after).filter { it.isNotEmpty() }.joinToString(" ")
        val prefixLength = if (before.isEmpty()) 0 else before.length + 1
        val relative = Utf16Range(prefixLength + selection.location - currentStart - leading, selection.length)
        if (relative.location < 0 || relative.end > excerpt.length) return null
        return SelectionContext(excerpt, relative)
    }

    private fun limitedSentence(sentence: String, fromEnd: Boolean): String {
        val words = SwiftText.splitOnWhitespace(sentence)
        if (words.size <= CONTEXT_WORDS) return SwiftText.trimWhitespaceAndNewlines(sentence)
        val limited = if (fromEnd) words.takeLast(CONTEXT_WORDS) else words.take(CONTEXT_WORDS)
        return SwiftText.trimWhitespaceAndNewlines(limited.joinToString(" "))
    }
}
