package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisLimits
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument

/**
 * The sentences of a book text as UTF-16 ranges (`BookSentences.swift`): the one rule for the breakdown, the questions,
 * the dictionary, the phrase audio and the parallel text.
 *
 * Punctuation is authoritative: linguistic sentence tokenizers can merge dialogue across ellipses. In a timed text the
 * blank line between two cues and the line break inside one say nothing about the sentence; in a plain text a blank line
 * is the end of a paragraph, and a paragraph (a heading, for one) ends its sentence without a full stop too.
 */
object BookSentenceRanges {
    private val endings =
        setOf('\u002E', '\u0021', '\u003F', '\u2026', '\u3002', '\uFF01', '\uFF1F', '\u061F', '\u0964', '\u0965')
    private val closings =
        setOf('\u0022', '\u0027', '\u0029', '\u005D', '\u007D', '\u00BB', '\u2019', '\u201D', '\u300D', '\u300F')

    fun ranges(document: TranscriptDocument): List<Utf16Range> =
        ranges(document.text, document.ranges.takeIf { document.timed })

    /** [cues] are the ranges of the subtitles in a timed [text], and `null` for a plain one. */
    fun ranges(text: String, cues: List<Utf16Range>? = null): List<Utf16Range> {
        val result = ArrayList<Utf16Range>()
        fun append(start: Int, end: Int) {
            val sentence = BookText.trimmed(text, Utf16Range(start, end - start)) ?: return
            // Subtitles without punctuation are one endless "sentence", which no request takes: there each cue is one.
            if (cues != null && sentence.length > ContextAnalysisLimits.MAXIMUM_SENTENCE_UTF16) {
                cues.filter { it.intersects(sentence) }
                    .mapNotNullTo(result) { BookText.trimmed(text, it.intersection(sentence)) }
            } else {
                result.add(sentence)
            }
        }
        var start = 0
        var cursor = 0
        while (cursor < text.length) {
            if (text[cursor] in endings) {
                var end = cursor + 1
                // Keep ?!, !..., ellipses and closing quotes with the preceding sentence.
                while (end < text.length && (text[end] in endings || text[end] in closings)) end += 1
                append(start, end)
                start = end
                cursor = end
                continue
            }
            val paragraphEnd = if (cues == null) BookText.paragraphBreakEnd(text, cursor) else null
            if (paragraphEnd != null) {
                append(start, cursor)
                start = paragraphEnd
            }
            cursor = paragraphEnd ?: (cursor + 1)
        }
        append(start, text.length)
        return result
    }

    /** The sentence [selection] is in; from the first to the last one when it touches several. */
    fun union(sentences: List<Utf16Range>, selection: Utf16Range): Utf16Range? =
        sentences.filter { it.intersects(selection) }.reduceOrNull(Utf16Range::union)

    /** [text] ends as a sentence does, so what follows it after a space is another sentence. */
    fun isEnded(text: String): Boolean = text.lastOrNull { it !in closings }?.let { it in endings } ?: false
}
