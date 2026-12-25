package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.learning.BookText
import com.rubleuskia.foreignlanguagelearner.core.learning.SelectionPassage
import com.rubleuskia.foreignlanguagelearner.core.learning.WordSelectionExpander
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range

/** A word-aligned selection in the displayed chapter's UTF-16 offsets (`ReaderTextSelection` on iOS). */
data class ReaderTextSelection(
    /** The selected words in one line, whatever lines the subtitles or the file wrap them into. */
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
            text = BookText.inOneLine(expanded.substring(readerText.source)),
            range = expanded,
            segment = readerText.segment(expanded),
            context = SelectionPassage.around(expanded, readerText.source, readerText.sentences),
        )
    }
}
