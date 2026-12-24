package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.learning.BookSentenceRanges
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import kotlin.math.roundToInt

/** A sentence of the chapter with its known translation, as the host reports them (`TranslatedBookSentence` in `data`). */
data class TranslatedSentence(val range: Utf16Range, val translation: String)

/**
 * The sizes of the page layout behind the `under` and `columns` modes, in pixels: the content width of the
 * page, the gaps between blocks, and for `columns` the two column widths.
 */
data class ParallelTextMetrics(
    val widthPx: Int,
    val blockSpacingPx: Int,
    val translationSpacingPx: Int,
    val columnGapPx: Int,
) {
    /** The left column: 55 % of the content width, rounded as `Modifier.fillMaxWidth(fraction)` rounds. */
    val leftWidthPx: Int get() = (widthPx * ParallelTextLayout.LEFT_COLUMN_FRACTION).roundToInt()
    val rightWidthPx: Int get() = maxOf(0, widthPx - leftWidthPx - columnGapPx)
}

/**
 * Measures paragraphs the way the page draws them: `heights[i]` is the laid-out height of `paragraphs[i]` at
 * `widthPx`, in the reading style or the smaller translation style. Compose wraps a `TextMeasurer`; tests fake it.
 */
fun interface ParagraphMeasurer {
    fun heights(paragraphs: List<String>, translation: Boolean, widthPx: Int): IntArray
}

/**
 * One block of a parallel-text page: a sentence of the chapter (`BookSentenceRanges`) drawn as its own text, with
 * the translation under it or beside it. [range] keeps the chapter's UTF-16 offsets, so selection, cue highlight
 * and word marks work unchanged; the whitespace between sentences is the gap between blocks.
 */
data class ParallelTextBlock(
    val range: Utf16Range,
    val translation: String?,
    /** The height reserved for [translation] (0 without one): the page keeps it while "Audio first" hides the text. */
    val translationHeightPx: Int,
    /** The height of the whole block as the page draws it: text with its translation. */
    val heightPx: Int,
)

/**
 * What a parallel-text page needs to draw and what the pagination used to break pages (`docs/PARALLEL_TEXT.md`
 * §1, rendering contract): the blocks of the chapter with the measured heights the page reserves for them.
 */
class ParallelTextPlan(
    val mode: ParallelTextMode,
    val blocks: List<ParallelTextBlock>,
    val metrics: ParallelTextMetrics,
) {
    /** The blocks that start on [page]; pages are built from whole blocks, so none straddles. */
    fun blocksIn(page: Utf16Range): List<ParallelTextBlock> =
        blocks.filter { it.range.location >= page.location && it.range.location < page.end }
}

/** Builds [ParallelTextPlan]s: the heights come from one measurement per chunk of blocks, as `BookTextPagination` lays out chunks. */
object ParallelTextLayout {
    const val LEFT_COLUMN_FRACTION = 0.55f

    /** Below this width the "Two columns" mode is not offered and draws as "Under the sentence". */
    const val COLUMNS_MIN_WIDTH_DP = 600

    /** Audio first: the translation of a sentence the narrator has not reached yet. */
    const val PLACEHOLDER = "…"

    /** The sentences of [text] as block ranges: each from its first non-blank character to the sentence end. */
    fun blockRanges(text: String): List<Utf16Range> = BookSentenceRanges.ranges(text)

    fun plan(
        mode: ParallelTextMode,
        text: String,
        translations: List<TranslatedSentence>,
        metrics: ParallelTextMetrics,
        measurer: ParagraphMeasurer,
        isCancelled: () -> Boolean = { false },
    ): ParallelTextPlan {
        val ranges = blockRanges(text)
        val valid = ranges.toHashSet()
        val byEnd = HashMap<Int, String>()
        for (translated in translations) {
            if (translated.range in valid && SwiftText.trimWhitespaceAndNewlines(translated.translation).isNotEmpty()) {
                byEnd[translated.range.end] = translated.translation
            }
        }
        val textWidth = if (mode == ParallelTextMode.COLUMNS) metrics.leftWidthPx else metrics.widthPx
        val translationWidth = if (mode == ParallelTextMode.COLUMNS) metrics.rightWidthPx else metrics.widthPx
        val textHeights = measureChunks(ranges.map { it.substring(text) }, false, textWidth, measurer, isCancelled)
        val translated = ranges.filter { byEnd.containsKey(it.end) }
        val translationHeights =
            measureChunks(translated.map { byEnd.getValue(it.end) }, true, translationWidth, measurer, isCancelled)
        val reserved = HashMap<Int, Int>()
        translated.forEachIndexed { index, range -> reserved[range.end] = translationHeights[index] }
        val blocks = ranges.mapIndexed { index, range ->
            val translation = byEnd[range.end]
            val translationHeight = reserved[range.end] ?: 0
            val height = when {
                translation == null -> textHeights[index]
                mode == ParallelTextMode.COLUMNS -> maxOf(textHeights[index], translationHeight)
                else -> textHeights[index] + metrics.translationSpacingPx + translationHeight
            }
            ParallelTextBlock(range, translation, translationHeight, height)
        }
        return ParallelTextPlan(mode, blocks, metrics)
    }

    private fun measureChunks(
        paragraphs: List<String>,
        translation: Boolean,
        widthPx: Int,
        measurer: ParagraphMeasurer,
        isCancelled: () -> Boolean,
    ): IntArray {
        val result = IntArray(paragraphs.size)
        var start = 0
        while (start < paragraphs.size) {
            if (isCancelled()) return result
            var end = start
            var length = 0
            while (end < paragraphs.size && (end == start || length + paragraphs[end].length <= BookTextPagination.CHUNK_LENGTH)) {
                length += paragraphs[end].length + 1
                end += 1
            }
            val heights = measurer.heights(paragraphs.subList(start, end), translation, widthPx)
            heights.copyInto(result, start, 0, minOf(heights.size, end - start))
            start = end
        }
        return result
    }
}

/**
 * Pages of whole blocks: a page takes blocks from the top until the next one would not fit, a block taller than
 * the page gets a page of its own (scrolled, not split), shared only with what precedes it when that fills less
 * than half a page, as in `BookTextPagination`. The ranges cover the text without gaps: each page runs
 * from its first block (the first page from the start of the text) to the start of the next page's first block.
 */
object ParallelTextPagination {
    fun ranges(
        textLength: Int,
        blocks: List<ParallelTextBlock>,
        blockSpacingPx: Int,
        pageHeightPx: Int,
        isCancelled: () -> Boolean = { false },
    ): List<Utf16Range> {
        if (textLength == 0) return emptyList()
        if (blocks.isEmpty()) return listOf(Utf16Range(0, textLength))
        val result = mutableListOf<Utf16Range>()
        var pageStart = 0
        var index = 0
        while (index < blocks.size) {
            if (isCancelled()) break
            val first = index
            var used = 0
            while (index < blocks.size) {
                val height = blocks[index].heightPx + (if (index > first) blockSpacingPx else 0)
                val leadsIn = blocks[index].heightPx > pageHeightPx && used * 2 < pageHeightPx
                if (index > first && used + height > pageHeightPx && !leadsIn) break
                used += height
                index += 1
            }
            val nextStart = if (index < blocks.size) blocks[index].range.location else textLength
            result.add(Utf16Range(pageStart, nextStart - pageStart))
            pageStart = nextStart
        }
        if (pageStart < textLength) result.add(Utf16Range(pageStart, textLength - pageStart))
        return result
    }
}
