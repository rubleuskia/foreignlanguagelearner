package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The book text: system serif at 21 sp, 6 sp between lines, at most 680 dp wide with side margins of at
 * least 24 dp (`ReadingTypography` and `LayoutAwareTextView` on iOS). Paragraph spacing comes from the
 * blank separator lines of the text; Compose paragraphs have no spacing of their own.
 */
object ReadingTypography {
    const val BASE_SIZE_SP = 21f
    const val LINE_SPACING_SP = 6f
    private const val NATURAL_LINE_HEIGHT = 1.25f
    val maxWidth: Dp = 680.dp
    val minimumSideMargin: Dp = 24.dp
    val topInset: Dp = 24.dp
    val scrollingBottomInset: Dp = 48.dp
    val pageBottomInset: Dp = 8.dp

    /** The translation under a sentence or in the right column: the same serif at 80 % of the text size. */
    const val TRANSLATION_SCALE = 0.8f
    val blockSpacing: Dp = 10.dp
    val translationSpacing: Dp = 2.dp
    val columnGap: Dp = 16.dp

    /** `max(24, (width - 680) / 2)`. */
    fun sideMargin(width: Dp): Dp = maxOf(minimumSideMargin, (width - maxWidth) / 2)

    fun textStyle(fontScale: Double, color: Color): TextStyle {
        val size = BASE_SIZE_SP * fontScale.toFloat()
        return TextStyle(
            color = color,
            fontFamily = FontFamily.Serif,
            fontSize = size.sp,
            lineHeight = (size * NATURAL_LINE_HEIGHT + LINE_SPACING_SP).sp,
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
            lineBreak = LineBreak.Simple,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        )
    }

    fun translationStyle(fontScale: Double, color: Color): TextStyle =
        textStyle(fontScale * TRANSLATION_SCALE, color)
}

/** The colours of the transcript decorations; `fromTheme` derives them from the Material colour scheme. */
@Immutable
data class ReaderColors(
    val text: Color,
    /** Behind the cue that is playing: the accent at 20 % alpha. */
    val activeCue: Color,
    /** Dots under new words: the secondary text colour, so a page full of new words still reads as text. */
    val newWord: Color,
    /** Dots under new words inside an automatically translated sentence, and the selection handles. */
    val accent: Color,
    val selection: Color,
    /** The translations drawn on the page in the `under` and `columns` modes: the secondary text colour. */
    val translation: Color = newWord,
) {
    companion object {
        private const val ACTIVE_CUE_ALPHA = 0.2f
        private const val SELECTION_ALPHA = 0.28f

        @Composable
        fun fromTheme(): ReaderColors {
            val scheme = MaterialTheme.colorScheme
            return ReaderColors(
                text = scheme.onBackground,
                activeCue = scheme.primary.copy(alpha = ACTIVE_CUE_ALPHA),
                newWord = scheme.onSurfaceVariant,
                accent = scheme.primary,
                selection = scheme.primary.copy(alpha = SELECTION_ALPHA),
            )
        }
    }
}
