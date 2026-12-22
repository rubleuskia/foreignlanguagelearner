package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTextIndex

/**
 * Which words the transcript marks. The index answers for a window of the text only (the visible part
 * plus half a viewport each side on iOS), so a long chapter never tests every occurrence at once.
 */
data class ReaderVocabulary(
    val index: VocabularyTextIndex? = null,
    val knownForms: Set<String> = emptySet(),
    /** Used instead of the index when there is none (tests, small transcripts). */
    val unknownRanges: List<Utf16Range> = emptyList(),
    /** The tokenizer language of the text, for word boundaries. */
    val language: String = "",
    /** Bumped by the host when the known forms change, so the marks are recomputed. */
    val revision: Int = 0,
) {
    fun unknownRanges(window: Utf16Range): List<Utf16Range> =
        index?.unknownRanges(window, knownForms) ?: unknownRanges.filter { it.intersects(window) }
}

/** The pure part of `TranscriptLayoutManager`: which new words lie inside an auto-translated sentence. */
object ReaderDecorationModel {
    /** New words contained in one of `translated` sentences (both lists in document offsets). */
    fun translatedWordRanges(unknown: List<Utf16Range>, translated: List<Utf16Range>): List<Utf16Range> {
        val sentences = translated.sortedBy { it.location }
        val marked = mutableListOf<Utf16Range>()
        var sentence = 0
        for (word in unknown.sortedBy { it.location }) {
            while (sentence < sentences.size && sentences[sentence].end <= word.location) sentence += 1
            if (sentence < sentences.size && word.location >= sentences[sentence].location &&
                word.end <= sentences[sentence].end
            ) {
                marked.add(word)
            }
        }
        return marked
    }

    private const val MARGIN_VIEWPORTS = 0.5f

    /** The decorated window of a viewport: the visible part plus half a viewport above and below. */
    fun decoratedWindow(viewportTop: Float, viewportHeight: Float): ClosedFloatingPointRange<Float> =
        (viewportTop - viewportHeight * MARGIN_VIEWPORTS)..(viewportTop + viewportHeight * (1 + MARGIN_VIEWPORTS))
}
