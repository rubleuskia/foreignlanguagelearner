package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow

/**
 * A short label in a place of fixed width: a tab, a counter's caption, a button between two others. It stays on one
 * line and gives up as much of the enlarged font as the place needs, down to the size at font scale 1, where the
 * labels fit; a wrapped label would break inside a word.
 */
@Composable
fun FittingText(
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
        overflow = TextOverflow.Ellipsis,
        softWrap = false,
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = smallest, maxFontSize = style.fontSize),
    )
}
