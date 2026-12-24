package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * A label that may take several lines but breaks them only between words (`WholeWords` on iOS): when a word is wider
 * than the place, the text gives up as much of the enlarged font as the word needs, down to the size at font scale 1.
 */
@Composable
fun WholeWordsText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
) {
    val shown = color.takeOrElse { style.color.takeOrElse { LocalContentColor.current } }
    val smallest = style.fontSize / LocalDensity.current.fontScale.coerceAtLeast(1f)
    BasicText(
        text = text,
        modifier = modifier,
        style = style.copy(color = shown),
        autoSize = WholeWordsSize(smallest, style.fontSize),
    )
}

/** The largest size up to [largest] at which no line ends inside a word. */
private data class WholeWordsSize(private val smallest: TextUnit, private val largest: TextUnit) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        var size = largest.value
        while (size > smallest.value && performLayout(constraints, text, size.sp).breaksAWord()) size -= STEP
        return maxOf(size, smallest.value).sp
    }
}

private fun TextLayoutResult.breaksAWord(): Boolean {
    val text = layoutInput.text
    return (0 until lineCount - 1).any { line ->
        val end = getLineEnd(line)
        end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()
    }
}

private const val STEP = 0.5f
