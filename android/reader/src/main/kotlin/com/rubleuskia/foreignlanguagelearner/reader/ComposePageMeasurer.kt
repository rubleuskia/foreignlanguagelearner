package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints

/**
 * Lays a chunk out with Compose's `TextMeasurer` at the page width and counts the lines that end
 * above the page bottom. The page composable renders the same text with the same style and width, so
 * the greedy line breaks of the measurement are the ones the reader shows.
 */
class ComposePageMeasurer(
    private val measurer: TextMeasurer,
    private val style: TextStyle,
    private val widthPx: Int,
    private val heightPx: Int,
) : PageMeasurer {
    override fun fittingLength(text: String): Int {
        if (text.isEmpty() || widthPx <= 0 || heightPx <= 0) return 0
        val layout = measurer.measure(
            text = AnnotatedString(text),
            style = style,
            overflow = TextOverflow.Clip,
            softWrap = true,
            constraints = Constraints(maxWidth = widthPx),
        )
        var fitting = 0
        while (fitting < layout.lineCount && layout.getLineBottom(fitting) <= heightPx + TOLERANCE) fitting += 1
        return when (fitting) {
            0 -> 0
            layout.lineCount -> text.length
            else -> layout.getLineEnd(fitting - 1, visibleEnd = false)
        }
    }

    private companion object {
        const val TOLERANCE = 0.5f
    }
}

/**
 * Lays the paragraphs out as one text separated by line breaks, in the reading style or the translation style, and
 * reads each paragraph's height from its first and last line. Compose lays every paragraph out on its own, so the
 * heights equal the ones of the separate `BasicText`s the page draws.
 */
class ComposeParagraphMeasurer(
    private val measurer: TextMeasurer,
    private val style: TextStyle,
    private val translationStyle: TextStyle,
) : ParagraphMeasurer {
    override fun heights(paragraphs: List<String>, translation: Boolean, widthPx: Int): IntArray {
        if (paragraphs.isEmpty() || widthPx <= 0) return IntArray(paragraphs.size)
        val layout = measurer.measure(
            text = AnnotatedString(paragraphs.joinToString("\n")),
            style = if (translation) translationStyle else style,
            overflow = TextOverflow.Clip,
            softWrap = true,
            constraints = Constraints(maxWidth = widthPx),
        )
        val result = IntArray(paragraphs.size)
        var offset = 0
        for ((index, paragraph) in paragraphs.withIndex()) {
            val first = layout.getLineForOffset(offset)
            val last = layout.getLineForOffset(offset + maxOf(0, paragraph.length - 1))
            result[index] = kotlin.math.ceil(layout.getLineBottom(last) - layout.getLineTop(first)).toInt()
            offset += paragraph.length + 1
        }
        return result
    }
}
