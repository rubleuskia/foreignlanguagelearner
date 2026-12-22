package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextLayoutResult
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range

/**
 * Paint-only decorations of one laid-out block of the chapter (`TranscriptLayoutManager` on iOS):
 * the active cue's background, dotted underlines under new words, accent dots under new words inside
 * an automatically translated sentence, and a solid line instead of dots when the reader asked to
 * differentiate without colour, so the two marks differ in shape too.
 */
@Immutable
data class TranscriptDecorations(
    val activeCue: Utf16Range? = null,
    val newWords: List<Utf16Range> = emptyList(),
    val translatedWords: List<Utf16Range> = emptyList(),
    val differentiateWithoutColor: Boolean = false,
) {
    companion object {
        val NONE = TranscriptDecorations()
    }
}

/** How far the marks sit from the glyphs, in dp. */
object TranscriptDecorationMetrics {
    const val DOTTED_WIDTH_DP = 2f
    const val SOLID_WIDTH_DP = 1.25f
    const val DOT_GAP_DP = 4f
    const val UNDERLINE_OFFSET_DP = 4f
    const val DOT_LENGTH = 0.01f
}

/** Draws `decorations`, given in chapter offsets, on `layout`, whose text starts at chapter offset `base`. */
fun DrawScope.drawTranscriptDecorations(
    layout: TextLayoutResult,
    base: Int,
    decorations: TranscriptDecorations,
    colors: ReaderColors,
) {
    val length = layout.layoutInput.text.length
    decorations.activeCue?.let { cue ->
        val local = Utf16Range(cue.location - base, cue.length).intersection(Utf16Range(0, length))
        if (local.length > 0) drawPath(layout.getPathForRange(local.location, local.end), colors.activeCue)
    }
    if (decorations.newWords.isEmpty()) return
    val translated = decorations.translatedWords.toHashSet()
    val dotted = !decorations.differentiateWithoutColor
    val dottedEffect = PathEffect.dashPathEffect(
        floatArrayOf(TranscriptDecorationMetrics.DOT_LENGTH, TranscriptDecorationMetrics.DOT_GAP_DP * density),
    )
    for (word in decorations.newWords) {
        val local = Utf16Range(word.location - base, word.length).intersection(Utf16Range(0, length))
        if (local.length <= 0) continue
        if (word in translated) {
            underline(layout, local, colors.accent, dotted = true, dottedEffect)
        } else {
            underline(layout, local, colors.newWord, dotted = dotted, dottedEffect)
        }
    }
}

/** Drawn from the glyph bounds of each line, so marks never run through the gaps between words or to the line's edge. */
private fun DrawScope.underline(
    layout: TextLayoutResult,
    range: Utf16Range,
    color: Color,
    dotted: Boolean,
    dottedEffect: PathEffect,
) {
    val width = (if (dotted) TranscriptDecorationMetrics.DOTTED_WIDTH_DP else TranscriptDecorationMetrics.SOLID_WIDTH_DP) * density
    val inset = if (dotted) width else 0f
    val firstLine = layout.getLineForOffset(range.location)
    val lastLine = layout.getLineForOffset(range.end - 1)
    for (line in firstLine..lastLine) {
        val start = maxOf(range.location, layout.getLineStart(line))
        val end = minOf(range.end, layout.getLineEnd(line, visibleEnd = true))
        if (end <= start) continue
        val first = layout.getBoundingBox(start)
        val last = layout.getBoundingBox(end - 1)
        val left = minOf(first.left, last.left)
        val right = maxOf(first.right, last.right)
        if (right - left <= inset * 2) continue
        val y = layout.getLineBaseline(line) + TranscriptDecorationMetrics.UNDERLINE_OFFSET_DP * density
        drawLine(
            color = color,
            start = Offset(left + inset, y),
            end = Offset(right - inset, y),
            strokeWidth = width,
            cap = if (dotted) StrokeCap.Round else StrokeCap.Butt,
            pathEffect = if (dotted) dottedEffect else null,
        )
    }
}

/** The selection rectangles of `range` (chapter offsets) on `layout`, as the native selection would paint them. */
fun DrawScope.drawTranscriptSelection(layout: TextLayoutResult, base: Int, range: Utf16Range?, color: Color) {
    val length = layout.layoutInput.text.length
    val local = Utf16Range((range ?: return).location - base, range.length).intersection(Utf16Range(0, length))
    if (local.length > 0) drawPath(layout.getPathForRange(local.location, local.end), color)
}
